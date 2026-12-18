//! Lumora Launcher (Tauri). The web view only gets non-secret data through the commands below;
//! tokens stay in Rust. URLs are only opened by Rust (sign-in pages it created or received from Microsoft),
//! never from an address the web view passes in.

mod accounts;
mod auth;
mod fsutil;
mod i18n;
mod net;
mod paths;
mod secret;

use std::sync::Mutex;

use accounts::{AccountList, AccountStore};
use auth::{AuthError, Authenticator, DevicePrompt};
use paths::LauncherPaths;
use serde::Serialize;
use tauri::{AppHandle, Emitter, State};
use tokio_util::sync::CancellationToken;

pub struct AppState {
    paths: LauncherPaths,
    accounts: AccountStore,
    auth: Authenticator,
    login: Mutex<Option<Login>>,
}

/// The sign-in in progress (at most one).
struct Login {
    id: u64,
    cancel: CancellationToken,
    browser_url: Option<String>,
    verification_uri: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AppInfo {
    version: &'static str,
    data_dir: String,
}

/// Error for the UI: a language key plus its arguments (never a token).
#[derive(Serialize, Debug)]
struct UiError {
    key: String,
    args: Vec<String>,
}

impl UiError {
    fn io(key: &str, e: std::io::Error) -> Self {
        log::warn!("{key}: {e}");
        Self { key: key.into(), args: vec![e.to_string()] }
    }
}

impl From<AuthError> for UiError {
    fn from(e: AuthError) -> Self {
        if e.reason == auth::Reason::Cancelled {
            log::info!("Sign-in cancelled");
        } else {
            log::warn!("Sign-in failed: {e}");
        }
        Self { key: e.key.into(), args: e.args }
    }
}

fn open_external(url: &str) -> Result<(), String> {
    tauri_plugin_opener::open_url(url, None::<&str>).map_err(|e| e.to_string())
}

#[tauri::command]
fn app_info(state: State<'_, AppState>) -> AppInfo {
    AppInfo { version: env!("CARGO_PKG_VERSION"), data_dir: state.paths.root().display().to_string() }
}

#[tauri::command]
fn accounts_list(state: State<'_, AppState>) -> AccountList {
    state.accounts.list()
}

#[tauri::command]
fn accounts_set_active(state: State<'_, AppState>, uuid: String) -> Result<AccountList, UiError> {
    state.accounts.set_active(&uuid).map_err(|e| UiError::io("account.switch.failed", e))?;
    Ok(state.accounts.list())
}

#[tauri::command]
fn accounts_remove(state: State<'_, AppState>, uuid: String) -> Result<AccountList, UiError> {
    state.accounts.remove(&uuid).map_err(|e| UiError::io("account.sign_out.failed", e))?;
    Ok(state.accounts.list())
}

/// Whether the active account's stored session can be decrypted by this Windows user.
#[tauri::command]
fn accounts_session_readable(state: State<'_, AppState>) -> bool {
    state.accounts.active_session().is_some()
}

/// Starts a sign-in; cancels one that may still be running.
fn begin_login(state: &AppState) -> (u64, CancellationToken) {
    static NEXT: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);
    let id = NEXT.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let cancel = CancellationToken::new();
    let mut slot = state.login.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(old) = slot.replace(Login { id, cancel: cancel.clone(), browser_url: None, verification_uri: None }) {
        old.cancel.cancel();
    }
    (id, cancel)
}

fn end_login(state: &AppState, id: u64) {
    let mut slot = state.login.lock().unwrap_or_else(|e| e.into_inner());
    if slot.as_ref().is_some_and(|l| l.id == id) {
        *slot = None;
    }
}

fn finish(state: &AppState, result: Result<accounts::Session, AuthError>) -> Result<AccountList, UiError> {
    let session = result?;
    state.accounts.save(&session).map_err(|e| UiError::io("account.sign_in.failed", e))?;
    Ok(state.accounts.list())
}

/// Sign-in in the system browser; resolves with the new account list.
#[tauri::command]
async fn login_browser(state: State<'_, AppState>) -> Result<AccountList, UiError> {
    let (id, cancel) = begin_login(&state);
    let result = state
        .auth
        .sign_in_browser(
            |url| {
                if let Some(l) = state.login.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
                    l.browser_url = Some(url.to_owned());
                }
                open_external(url)
            },
            &cancel,
        )
        .await;
    end_login(&state, id);
    finish(&state, result)
}

/// Sign-in with a code; the code is sent to the UI as the `login-device` event.
#[tauri::command]
async fn login_device(app: AppHandle, state: State<'_, AppState>) -> Result<AccountList, UiError> {
    let (id, cancel) = begin_login(&state);
    let result = state
        .auth
        .sign_in_device(
            |p: DevicePrompt| {
                if let Some(l) = state.login.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
                    l.verification_uri = Some(p.verification_uri.clone());
                }
                let _ = app.emit("login-device", p);
            },
            &cancel,
        )
        .await;
    end_login(&state, id);
    finish(&state, result)
}

#[tauri::command]
fn login_cancel(state: State<'_, AppState>) {
    if let Some(l) = state.login.lock().unwrap_or_else(|e| e.into_inner()).take() {
        l.cancel.cancel();
    }
}

/// Opens the sign-in page of the running browser sign-in again.
#[tauri::command]
fn login_reopen_browser(state: State<'_, AppState>) -> Result<(), UiError> {
    let url = state.login.lock().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|l| l.browser_url.clone());
    match url {
        Some(u) => open_external(&u).map_err(|e| UiError { key: "auth.browser_failed".into(), args: vec![e] }),
        None => Ok(()),
    }
}

/// Opens Microsoft's code page of the running code sign-in (only an https address received from Microsoft).
#[tauri::command]
fn login_open_verification(state: State<'_, AppState>) -> Result<(), UiError> {
    let uri = state.login.lock().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|l| l.verification_uri.clone());
    match uri {
        Some(u) if u.starts_with("https://") => {
            open_external(&u).map_err(|e| UiError { key: "auth.browser_failed".into(), args: vec![e] })
        }
        _ => Ok(()),
    }
}

/// Renews the active account's Minecraft token with the stored refresh token when it expires within
/// five minutes. `Ok(false)` if there is no active account; an error means the user has to sign in again.
#[tauri::command]
async fn accounts_ensure_session(state: State<'_, AppState>) -> Result<bool, UiError> {
    let Some(session) = state.accounts.active_session() else {
        return Ok(false);
    };
    let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0);
    if session.access_token.is_some() && session.access_token_expires_at > now + 300 {
        return Ok(true);
    }
    let fresh = state.auth.refresh(&session).await?;
    state.accounts.save(&fresh).map_err(|e| UiError::io("account.sign_in.failed", e))?;
    Ok(true)
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let paths = LauncherPaths::new(LauncherPaths::default_root());
    let state = AppState {
        accounts: AccountStore::new(&paths.auth_dir()),
        auth: Authenticator::new(net::client()),
        login: Mutex::new(None),
        paths: paths.clone(),
    };
    tauri::Builder::default()
        .plugin(
            tauri_plugin_log::Builder::new()
                .clear_targets()
                .target(tauri_plugin_log::Target::new(tauri_plugin_log::TargetKind::Folder {
                    path: paths.logs(),
                    file_name: Some("launcher-tauri".into()),
                }))
                .target(tauri_plugin_log::Target::new(tauri_plugin_log::TargetKind::Stdout))
                .level(log::LevelFilter::Info)
                .build(),
        )
        .manage(state)
        .invoke_handler(tauri::generate_handler![
            app_info,
            accounts_list,
            accounts_set_active,
            accounts_remove,
            accounts_session_readable,
            accounts_ensure_session,
            login_browser,
            login_device,
            login_cancel,
            login_reopen_browser,
            login_open_verification
        ])
        .run(tauri::generate_context!())
        .expect("error while running the Lumora launcher");
}
