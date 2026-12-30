//! "Mein Social-Konto": overview, export and deletion of the own account over the REST API of the Lumora server. Works
//! without the connection of Lumora Social, as a banned account keeps these rights. Nothing here runs before the player
//! opens the section.

use lumora_builds::{Error, Own};
use serde_json::Value;
use tauri::{AppHandle, State};
use tauri_plugin_dialog::DialogExt;

use super::client::{code_text, Client, Status};
use super::model::{num, Deletion, Failure, Overview};
use super::notes::Said;
use crate::{AppState, UiError};

type Result<T> = std::result::Result<T, Failure>;

fn plain(key: &str) -> Failure {
    UiError { key: key.into(), args: Vec::new() }.into()
}

/// The text for the player; the arguments of a refusal may be private and stay out of the log.
pub(super) fn explain(e: Error) -> Failure {
    log::warn!("Lumora Social: own account: {e}");
    match e {
        Error::Refused { code, args, retry_after } => {
            let text = code_text(&code, args.iter().map(String::as_str));
            let wait = retry_after.and_then(|s| i64::try_from(s).ok()).and_then(|s| s.checked_mul(1000)).unwrap_or(0);
            Failure::new(text.unwrap_or(UiError { key: "social.account.error.refused".into(), args: vec![code] }), wait)
        }
        // an older server without these functions
        Error::NotFound => plain("social.account.error.unsupported"),
        Error::NotAllowed | Error::NotSignedIn => plain("social.account.error.session"),
        _ => plain("social.error.unreachable"),
    }
}

pub(super) async fn ask(app: &AppHandle, client: &Client, what: Own<'_>) -> Result<Option<String>> {
    crate::builds::own_account(app, client.uuid(), what).await?.map_err(explain)
}

fn overview(data: Option<&str>, uuid: &str) -> Result<Overview> {
    let read = data.and_then(|d| serde_json::from_str::<Value>(d).ok()).and_then(|o| Overview::read(&o));
    read.filter(|o| o.profile.uuid == uuid).ok_or_else(|| plain("social.account.error.unreadable"))
}

/// Since when the server knows the account; None without an answer.
pub(super) async fn first_seen(app: &AppHandle, uuid: &str) -> Option<i64> {
    let data = crate::builds::own_account(app, uuid, Own::Overview).await.ok()?.ok()?;
    overview(data.as_deref(), uuid).ok().map(|me| me.first_seen)
}

#[tauri::command]
pub async fn social_account(app: AppHandle, state: State<'_, AppState>) -> Result<Overview> {
    let client = state.social.online()?;
    let me = overview(ask(&app, &client, Own::Overview).await?.as_deref(), client.uuid())?;
    // the connection tells it itself, and maybe something newer
    if client.status() != Status::Online {
        client.set_deletion(me.deletion);
    }
    Ok(me)
}

/// Asks where to save, then loads the data; an existing file is only replaced by a complete one. Returns the file, None
/// when cancelled.
#[tauri::command]
pub async fn social_account_export(app: AppHandle, state: State<'_, AppState>) -> Result<Option<String>> {
    let client = state.social.online()?;
    let name = format!("lumora-social-{}.json", client.name());
    let dialog = app.dialog().file().add_filter("JSON", &["json"]).set_file_name(name);
    let Some(file) = dialog.blocking_save_file().and_then(|p| p.into_path().ok()) else { return Ok(None) };
    let data = ask(&app, &client, Own::Export).await?.ok_or_else(|| plain("social.account.error.unreadable"))?;
    let to = file.clone();
    let saved = tauri::async_runtime::spawn_blocking(move || crate::fsutil::write_atomically(&to, &readable(&data))).await;
    saved.map_err(std::io::Error::other).and_then(|r| r).map_err(|e| UiError::io("social.account.export.failed", e))?;
    Ok(Some(file.display().to_string()))
}

/// Valid JSON with a line for each entry, so that a person can read it. Works on the text: the export may be large, and
/// the order the server chose stays.
pub(super) fn readable(json: &str) -> Vec<u8> {
    let mut out = Vec::with_capacity(json.len() + json.len() / 4);
    let (mut depth, mut text, mut escaped) = (0usize, false, false);
    let line = |out: &mut Vec<u8>, depth: usize| {
        out.push(b'\n');
        out.resize(out.len() + 2 * depth.min(20), b' ');
    };
    let mut bytes = json.bytes().peekable();
    while let Some(b) = bytes.next() {
        if text {
            out.push(b);
            match b {
                _ if escaped => escaped = false,
                b'\\' => escaped = true,
                b'"' => text = false,
                _ => {}
            }
            continue;
        }
        match b {
            b' ' | b'\n' | b'\r' | b'\t' => {}
            b'{' | b'[' => {
                out.push(b);
                while bytes.next_if(u8::is_ascii_whitespace).is_some() {}
                if let Some(end) = bytes.next_if(|n| matches!(n, b'}' | b']')) {
                    out.push(end); // empty
                } else {
                    depth += 1;
                    line(&mut out, depth);
                }
            }
            b'}' | b']' => {
                depth = depth.saturating_sub(1);
                line(&mut out, depth);
                out.push(b);
            }
            b',' => {
                out.push(b);
                line(&mut out, depth);
            }
            b':' => out.extend_from_slice(b": "),
            _ => {
                text = b == b'"';
                out.push(b);
            }
        }
    }
    out.push(b'\n');
    out
}

/// `name`: what the player typed to confirm. It has to be the name of the account the request is for, so a change of the
/// account in between deletes nothing.
#[tauri::command]
pub async fn social_account_delete(app: AppHandle, state: State<'_, AppState>, name: String) -> Result<()> {
    let client = state.social.online()?;
    if !client.name().eq_ignore_ascii_case(name.trim()) {
        return Err(plain("social.account.delete.wrong_name"));
    }
    let data = ask(&app, &client, Own::Delete).await?;
    log::info!("Lumora Social: deletion of the account requested");
    let due = data.and_then(|d| serde_json::from_str::<Value>(&d).ok()).map_or(0, |o| num(&o, "due"));
    let deletion = if due > 0 {
        Some(Deletion { requested: crate::game::stats::now_millis() as i64, due })
    } else {
        // it is asked for, only the answer did not say until when
        overview(ask(&app, &client, Own::Overview).await.unwrap_or(None).as_deref(), client.uuid()).ok().and_then(|me| me.deletion)
    };
    if let Some(d) = deletion {
        client.set_deletion(deletion);
        // a banned account has no connection that would tell
        super::follow_deletion(&app, client.uuid(), Said::Due(d));
    }
    Ok(())
}

#[tauri::command]
pub async fn social_account_keep(app: AppHandle, state: State<'_, AppState>, me: String) -> Result<()> {
    let client = state.social.of(&me)?;
    // the server also says whether there was a deletion at all: there is none now in both cases
    ask(&app, &client, Own::Keep).await?;
    log::info!("Lumora Social: the account stays");
    client.set_deletion(None);
    super::follow_deletion(&app, client.uuid(), Said::Stays);
    Ok(())
}
