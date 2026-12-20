//! Commands of the Konto page (stage 5): skin preview and lookup, skin and cape changes with the signed-in
//! account's fresh token (never sent to the web view or a log), the local skin library, the sessions table of the
//! Sicherheit tab and the connection history of the Verlauf tab.

use base64::Engine;
use serde::Serialize;
use tauri::{AppHandle, State};
use tauri_plugin_dialog::DialogExt;

use crate::history::{self, History};
use crate::skin::{self, Changer, Library, PlayerSkin, Profile, Saved, SkinError};
use crate::{fresh_session, AppState, UiError};

type CmdResult<T> = Result<T, UiError>;

impl From<SkinError> for UiError {
    fn from(e: SkinError) -> Self {
        Self { key: "error.plain".into(), args: vec![e.0] }
    }
}

fn data_root(state: &AppState) -> std::path::PathBuf {
    state.game.config().1.root().to_path_buf()
}

/// The connection history, None when recording is switched off.
pub(crate) fn recording(state: &AppState) -> Option<History> {
    let (config, paths) = state.game.config();
    config.bool_or("connectionHistory", true).then(|| History::new(paths.root()))
}

/// The active account's fresh token; an error when signed out or when only a new sign-in would help.
async fn token(state: &AppState, change: bool) -> CmdResult<String> {
    match fresh_session(state).await {
        Ok(Some(s)) => {
            // the change makes the cached preview of this account outdated
            let cache = data_root(state).join("cache").join("skins");
            let id = s.uuid.replace('-', "").to_lowercase();
            if change && id.len() == 32 && id.bytes().all(|b| b.is_ascii_hexdigit()) {
                let _ = std::fs::remove_file(cache.join(format!("{id}.png")));
            }
            s.access_token.clone().filter(|t| !t.is_empty()).ok_or_else(|| UiError { key: "account.skin.sign_in_again".into(), args: vec![] })
        }
        Ok(None) => Err(UiError { key: "account.skin.sign_in".into(), args: vec![] }),
        Err(e) => {
            log::warn!("Skin change: session renewal failed: {e}");
            Err(UiError { key: "account.skin.sign_in_again".into(), args: vec![] })
        }
    }
}

fn decode_png(data: &str) -> CmdResult<Vec<u8>> {
    let b64 = data.strip_prefix("data:image/png;base64,").unwrap_or(data);
    let png = base64::engine::general_purpose::STANDARD.decode(b64).map_err(|_| UiError::from(SkinError(crate::i18n::t("skin.error.not_png", &[]))))?;
    skin::check_skin(&png)?;
    Ok(png)
}

/// Skin of a profile UUID for the 3D preview (public profile, cached for a day).
#[tauri::command]
pub async fn skin_of(state: State<'_, AppState>, uuid: String) -> CmdResult<PlayerSkin> {
    Ok(skin::by_uuid(&state.http, &data_root(&state).join("cache").join("skins"), &uuid).await?)
}

/// "Skin eines Spielers ansehen": a player name.
#[tauri::command]
pub async fn skin_lookup(state: State<'_, AppState>, name: String) -> CmdResult<PlayerSkin> {
    Ok(skin::by_name(&state.http, &data_root(&state).join("cache").join("skins"), &name).await?)
}

/// Steve / Alex from the newest installed Minecraft version (None when no version is installed yet).
#[tauri::command]
pub fn skin_default(state: State<'_, AppState>, slim: bool) -> Option<String> {
    let versions = state.game.config().1.versions();
    let mut candidates: Vec<String> = state.game.catalog().profiles.iter().map(|p| p.minecraft_version.clone()).collect();
    if let Ok(dir) = std::fs::read_dir(&versions) {
        candidates.extend(dir.flatten().filter_map(|e| e.file_name().to_str().map(str::to_string)));
    }
    candidates
        .iter()
        .filter(|v| !v.is_empty() && !v.contains(['/', '\\']) && *v != "..")
        .find_map(|v| skin::default_skin(&versions.join(v).join(format!("{v}.jar")), slim))
        .map(|png| skin::png_url(&png))
}

/// The signed-in profile's skins and capes (api.minecraftservices.com).
#[tauri::command]
pub async fn skin_profile(state: State<'_, AppState>) -> CmdResult<Profile> {
    let token = token(&state, false).await?;
    Ok(Changer::default().profile(&token).await?)
}

/// A PNG chosen in the file dialog, checked as a skin; None when cancelled.
#[derive(Serialize)]
pub struct PickedSkin {
    name: String,
    png: String,
}

#[tauri::command]
pub async fn skin_pick_file(app: AppHandle) -> CmdResult<Option<PickedSkin>> {
    let (tx, rx) = tokio::sync::oneshot::channel();
    app.dialog()
        .file()
        .add_filter(crate::i18n::t("account.skin.file_type", &[]), &["png"])
        .set_title(crate::i18n::t("account.skin.choose", &[]))
        .pick_file(move |f| {
            let _ = tx.send(f);
        });
    let Some(path) = rx.await.ok().flatten().and_then(|f| f.into_path().ok()) else { return Ok(None) };
    let len = std::fs::metadata(&path).map(|m| m.len()).unwrap_or(u64::MAX);
    if len > skin::MAX_UPLOAD as u64 {
        return Err(SkinError(crate::i18n::t("skin.error.size", &[])).into());
    }
    let png = std::fs::read(&path).map_err(|e| UiError::from(SkinError(e.to_string())))?;
    skin::check_skin(&png)?;
    let name = path.file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    Ok(Some(PickedSkin { name, png: skin::png_url(&png) }))
}

/// Uploads a skin (data URL of a checked PNG); optionally keeps it in the library.
#[tauri::command]
pub async fn skin_upload(state: State<'_, AppState>, png: String, slim: bool, keep: Option<String>) -> CmdResult<Profile> {
    let png = decode_png(&png)?;
    let token = token(&state, true).await?;
    let profile = Changer::default().upload(&token, png.clone(), slim).await?;
    if let Some(name) = keep {
        if let Err(e) = Library::new(&data_root(&state)).save(&name, &png, slim) {
            log::warn!("Could not keep the skin in the library: {}", e.0);
        }
    }
    Ok(profile)
}

#[tauri::command]
pub async fn skin_reset(state: State<'_, AppState>) -> CmdResult<Profile> {
    let token = token(&state, true).await?;
    Ok(Changer::default().reset_skin(&token).await?)
}

/// Shows an owned cape, or hides it (`cape: null`).
#[tauri::command]
pub async fn skin_cape(state: State<'_, AppState>, cape: Option<String>) -> CmdResult<Profile> {
    let token = token(&state, true).await?;
    Ok(Changer::default().set_cape(&token, cape.as_deref()).await?)
}

#[tauri::command]
pub fn skin_library(state: State<'_, AppState>) -> Vec<Saved> {
    Library::new(&data_root(&state)).list()
}

/// Uploads a skin of the library.
#[tauri::command]
pub async fn skin_library_apply(state: State<'_, AppState>, id: String) -> CmdResult<Profile> {
    let (png, slim) = Library::new(&data_root(&state)).get(&id).ok_or_else(|| UiError::from(SkinError(crate::i18n::t("skin.error.size", &[]))))?;
    let token = token(&state, true).await?;
    Ok(Changer::default().upload(&token, png, slim).await?)
}

#[tauri::command]
pub fn skin_library_delete(state: State<'_, AppState>, id: String) -> CmdResult<Vec<Saved>> {
    let lib = Library::new(&data_root(&state));
    lib.delete(&id)?;
    Ok(lib.list())
}

// ------------------------------------------------------------------------------------------------ Sicherheit, Verlauf

/// One row of the sessions table: first and last activity from the account and its history.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionRow {
    uuid: String,
    username: String,
    active: bool,
    first: i64,
    last: i64,
}

#[tauri::command]
pub fn security_sessions(state: State<'_, AppState>) -> Vec<SessionRow> {
    let list = state.accounts.list();
    let spans = History::new(&data_root(&state)).spans();
    list.accounts
        .into_iter()
        .map(|a| {
            let (mut first, mut last) = (a.added, a.last_used);
            if let Some((f, l)) = spans.get(&a.uuid) {
                first = if first <= 0 { *f } else { first.min(*f) };
                last = last.max(*l);
            }
            SessionRow { active: list.active.as_deref() == Some(a.uuid.as_str()), uuid: a.uuid, username: a.username, first, last }
        })
        .collect()
}

#[derive(Serialize)]
pub struct HistoryView {
    enabled: bool,
    events: Vec<history::Event>,
    servers: Vec<history::Server>,
}

fn history_view(state: &AppState) -> HistoryView {
    let h = History::new(&data_root(state));
    HistoryView { enabled: recording(state).is_some(), events: h.events(), servers: h.servers() }
}

#[tauri::command]
pub fn history_get(state: State<'_, AppState>) -> HistoryView {
    history_view(&state)
}

/// "Verlauf aufzeichnen" on or off (what is there stays until it is cleared).
#[tauri::command]
pub fn history_set_enabled(state: State<'_, AppState>, on: bool) -> CmdResult<HistoryView> {
    let (mut config, _) = state.game.config();
    config.set("connectionHistory", on);
    config.save().map_err(|e| UiError::from(crate::game::error::GameError::from(e)))?;
    Ok(history_view(&state))
}

/// Clears `events` or `servers`.
#[tauri::command]
pub fn history_clear(state: State<'_, AppState>, which: String) -> HistoryView {
    let h = History::new(&data_root(&state));
    match which.as_str() {
        "events" => h.clear_events(),
        "servers" => h.clear_servers(),
        _ => {}
    }
    history_view(&state)
}

#[tauri::command]
pub fn history_remove_server(state: State<'_, AppState>, address: String) -> HistoryView {
    History::new(&data_root(&state)).remove_server(&address);
    history_view(&state)
}
