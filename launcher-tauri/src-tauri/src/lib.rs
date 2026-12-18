//! Lumora Launcher (Tauri). The web view only gets non-secret data through the commands below;
//! tokens stay in Rust.

mod accounts;
mod fsutil;
mod paths;
mod secret;

use accounts::{AccountList, AccountStore};
use paths::LauncherPaths;
use serde::Serialize;
use tauri::State;

pub struct AppState {
    paths: LauncherPaths,
    accounts: AccountStore,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AppInfo {
    version: &'static str,
    data_dir: String,
}

/// Error text for the UI: a language key plus an optional detail (never a token).
#[derive(Serialize, Debug)]
#[serde(rename_all = "camelCase")]
struct UiError {
    key: &'static str,
    detail: Option<String>,
}

impl UiError {
    fn io(key: &'static str, e: std::io::Error) -> Self {
        log::warn!("{key}: {e}");
        Self { key, detail: Some(e.to_string()) }
    }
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

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let paths = LauncherPaths::new(LauncherPaths::default_root());
    let state = AppState { accounts: AccountStore::new(&paths.auth_dir()), paths: paths.clone() };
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
            accounts_session_readable
        ])
        .run(tauri::generate_context!())
        .expect("error while running the Lumora launcher");
}
