//! Lumora Launcher (Tauri). The web view only gets non-secret data through the commands below;
//! tokens stay in Rust. URLs are only opened by Rust (sign-in pages it created or received from Microsoft),
//! never from an address the web view passes in.

#[cfg(all(not(feature = "cipher"), not(debug_assertions)))]
compile_error!("A release needs the feature `cipher`: without it nobody could use the encryption (docs/BUILD.md)");

mod account_commands;
mod accounts;
mod auth;
mod builds;
mod child;
mod cli;
mod clipboard;
mod content;
mod content_commands;
mod crash;
mod diagnostics;
mod discord;
mod e2ee;
mod fsutil;
mod game;
mod history;
mod i18n;
mod instance_lock;
mod legacy;
mod library;
mod livelog;
mod nbt;
mod pack;
mod pack_commands;
mod net;
mod paths;
mod news;
mod perf;
mod secret;
mod servers;
mod settings;
mod shell;
mod skin;
mod social;
mod storage;
mod toast;
mod updater;

use std::sync::{Arc, Mutex};

use accounts::{AccountList, AccountStore};
use auth::{AuthError, Authenticator, DevicePrompt};
use paths::LauncherPaths;
use serde::Serialize;
use tauri::{AppHandle, Emitter, Manager, State};
use tokio_util::sync::CancellationToken;

/// `lumora.version` of gradle.properties (build.rs), the same number as the client and the releases.
pub(crate) const VERSION: &str = env!("LUMORA_VERSION");

pub struct AppState {
    paths: LauncherPaths,
    accounts: AccountStore,
    auth: Authenticator,
    login: Mutex<Option<Login>>,
    game: game::Game,
    content: content::Content,
    packs: pack_commands::PackState,
    http: reqwest::Client,
    social: social::Social,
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
    /// The sign-in is stored encrypted; on Linux only with a keyring.
    encrypted: bool,
}

/// Error for the UI: a language key plus its arguments (never a token).
#[derive(Clone, Debug, PartialEq, Serialize)]
pub(crate) struct UiError {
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

pub(crate) fn open_external(url: &str) -> Result<(), String> {
    child::open_url(url)
}

/// Async: the keyring may take a moment.
#[tauri::command(async)]
fn app_info(state: State<'_, AppState>) -> AppInfo {
    AppInfo { version: crate::VERSION, data_dir: state.paths.root().display().to_string(), encrypted: secret::encrypts() }
}

#[tauri::command]
fn accounts_list(state: State<'_, AppState>) -> AccountList {
    state.accounts.list()
}

#[tauri::command]
fn accounts_set_active(app: AppHandle, state: State<'_, AppState>, uuid: String) -> Result<AccountList, UiError> {
    state.accounts.set_active(&uuid).map_err(|e| UiError::io("account.switch.failed", e))?;
    account_changed(&app);
    Ok(state.accounts.list())
}

#[tauri::command]
fn accounts_remove(app: AppHandle, state: State<'_, AppState>, uuid: String) -> Result<AccountList, UiError> {
    let name = state.accounts.list().accounts.into_iter().find(|a| a.uuid == uuid).map(|a| a.username);
    state.accounts.remove(&uuid).map_err(|e| UiError::io("account.sign_out.failed", e))?;
    if let (Some(h), Some(name)) = (account_commands::recording(&state), name) {
        h.record("REMOVED", &uuid, &name, "");
    }
    account_changed(&app);
    Ok(state.accounts.list())
}

/// Whether the active account's stored session can be decrypted by this user.
#[tauri::command]
fn accounts_session_readable(state: State<'_, AppState>) -> bool {
    state.accounts.active_session().is_some()
}

/// Another account is active, or it signed in again: the chat connection and the head in Discord follow.
fn account_changed(app: &AppHandle) {
    social::apply(app);
    app.state::<discord::Presence>().poke();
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

fn finish(app: &AppHandle, state: &AppState, result: Result<accounts::Session, AuthError>) -> Result<AccountList, UiError> {
    let session = result?;
    state.accounts.save(&session).map_err(|e| UiError::io("account.sign_in.failed", e))?;
    if let Some(h) = account_commands::recording(state) {
        h.record("SIGN_IN", &session.uuid, &session.username, "");
    }
    account_changed(app);
    Ok(state.accounts.list())
}

/// Sign-in in the system browser; resolves with the new account list.
#[tauri::command]
async fn login_browser(app: AppHandle, state: State<'_, AppState>) -> Result<AccountList, UiError> {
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
    finish(&app, &state, result)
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
    finish(&app, &state, result)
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
    Ok(fresh_session(&state).await?.is_some())
}

impl From<game::error::GameError> for UiError {
    fn from(e: game::error::GameError) -> Self {
        Self { key: e.key.into(), args: e.args }
    }
}

/// The launcher's `bundled` folder (Lumora Client, Loader): `LUMORA_BUNDLED_DIR` for development,
/// else where the installer puts it. Only read: in the macOS app every written file would break the signature.
fn bundled_dir() -> std::path::PathBuf {
    if let Some(v) = std::env::var_os("LUMORA_BUNDLED_DIR").filter(|v| !v.is_empty()) {
        return v.into();
    }
    std::env::current_exe()
        .ok()
        .and_then(|e| Some(shipped_dir(e.parent()?).join("bundled")))
        .unwrap_or_else(|| "bundled".into())
}

/// Where the launcher's files are: next to the executable, in a macOS app in `Contents/Resources`, in a Linux package
/// (also inside the AppImage) in `/usr/lib/<product name>` beside `/usr/bin`.
fn shipped_dir(exe_dir: &std::path::Path) -> std::path::PathBuf {
    if exe_dir.ends_with("Contents/MacOS") {
        exe_dir.with_file_name("Resources")
    } else if exe_dir.ends_with("usr/bin") {
        exe_dir.with_file_name("lib").join("Lumora Launcher")
    } else {
        exe_dir.to_path_buf()
    }
}

/// The active account's session with a token valid for at least five more minutes (renewed if needed).
pub(crate) async fn fresh_session(state: &AppState) -> Result<Option<accounts::Session>, AuthError> {
    let Some(session) = state.accounts.active_session() else {
        return Ok(None);
    };
    let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0);
    if session.access_token.is_some() && session.access_token_expires_at > now + 300 {
        return Ok(Some(session));
    }
    let fresh = state.auth.refresh(&session).await?;
    if let Err(e) = state.accounts.save(&fresh) {
        log::warn!("Could not store the renewed session: {e}");
    }
    if let Some(h) = account_commands::recording(state) {
        h.record("REFRESH", &fresh.uuid, &fresh.username, "");
    }
    Ok(Some(fresh))
}

#[tauri::command]
fn appearance(state: State<'_, AppState>) -> game::config::Appearance {
    state.game.appearance()
}

/// Skin of a player (public profile UUID) for the account head; None offline or without skin.
#[tauri::command]
async fn player_skin(state: State<'_, AppState>, uuid: String) -> Result<Option<String>, ()> {
    // a friends list asks for many heads at once: a few at a time, Mojang limits the rate
    static LOADING: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(3);
    let _turn = LOADING.acquire().await;
    Ok(skin::skin_data_url(&state.http, &uuid).await)
}

#[tauri::command]
fn play_selection(state: State<'_, AppState>) -> game::Selection {
    state.game.selection()
}

#[tauri::command]
fn play_select(state: State<'_, AppState>, key: String) -> Result<(), UiError> {
    Ok(state.game.select(&key)?)
}

/// All instances on the list (built-in ones first, then own ones by name).
#[tauri::command]
fn instances_list(state: State<'_, AppState>) -> Vec<game::instances::InstanceInfo> {
    state.game.instance_list()
}

#[tauri::command]
fn instances_addable(state: State<'_, AppState>) -> Vec<game::instances::InstanceInfo> {
    state.game.instances_addable()
}

#[tauri::command]
fn instances_add_built_in(state: State<'_, AppState>, profile: String, lumora: bool) -> Result<game::instances::InstanceInfo, UiError> {
    Ok(state.game.instance_add_built_in(&profile, lumora)?)
}

#[tauri::command]
fn instances_remove_built_in(state: State<'_, AppState>, key: String) -> Result<(), UiError> {
    Ok(state.game.instance_remove_built_in(&key)?)
}

#[tauri::command]
fn instances_create(state: State<'_, AppState>, spec: game::instances::Instance) -> Result<game::instances::InstanceInfo, UiError> {
    Ok(state.game.instance_create(&spec)?)
}

#[tauri::command]
fn instances_rename(state: State<'_, AppState>, key: String, name: String) -> Result<game::instances::InstanceInfo, UiError> {
    Ok(state.game.instance_rename(&key, &name)?)
}

#[tauri::command]
fn instances_update(state: State<'_, AppState>, key: String, changes: game::instances::Instance) -> Result<game::instances::InstanceInfo, UiError> {
    Ok(state.game.instance_update(&key, &changes)?)
}

#[tauri::command]
fn instances_duplicate(state: State<'_, AppState>, key: String, name: String) -> Result<game::instances::InstanceInfo, UiError> {
    Ok(state.game.instance_duplicate(&key, &name)?)
}

/// Deletes an own instance with its worlds; the UI has asked the player first.
#[tauri::command]
fn instances_delete(state: State<'_, AppState>, key: String) -> Result<(), UiError> {
    Ok(state.game.instance_delete(&key)?)
}

/// Opens the game folder of an instance (saves, mods, options) in the file explorer.
#[tauri::command]
fn instances_open_folder(state: State<'_, AppState>, key: String) -> Result<(), UiError> {
    let dir = state.game.instance_game_dir(&key)?;
    child::open_path(&dir).map_err(|e| {
        log::warn!("Open folder failed: {e}");
        UiError { key: "error.open_folder".into(), args: Vec::new() }
    })
}

/// Lets the player choose a PNG/JPEG for an own instance (native file dialog); None when cancelled.
#[tauri::command]
async fn instances_choose_icon(app: tauri::AppHandle, state: State<'_, AppState>, key: String) -> Result<Option<game::instances::InstanceInfo>, UiError> {
    use tauri_plugin_dialog::DialogExt;
    let picked = app.dialog().file().add_filter("PNG / JPEG", &["png", "jpg", "jpeg"]).blocking_pick_file();
    let Some(path) = picked.and_then(|p| p.into_path().ok()) else { return Ok(None) };
    Ok(Some(state.game.instance_set_icon(&key, &path)?))
}

/// Lets the player choose a Java executable for an instance (native file dialog); None when cancelled.
#[tauri::command]
async fn pick_java(app: tauri::AppHandle) -> Option<String> {
    use tauri_plugin_dialog::DialogExt;
    let mut dialog = app.dialog().file();
    // elsewhere the program has no extension: with the filter it could not be chosen
    if cfg!(windows) {
        dialog = dialog.add_filter("Java", &["exe"]);
    }
    let picked = dialog.blocking_pick_file();
    picked.and_then(|p| p.into_path().ok()).map(|p| game::java::executable_in(p).display().to_string())
}

#[tauri::command]
fn instances_folder_choice(state: State<'_, AppState>, key: String) -> Result<game::FolderChoice, UiError> {
    Ok(state.game.folder_choice(&key)?)
}

#[tauri::command]
fn instances_set_folder_choice(state: State<'_, AppState>, key: String, own: bool, shared: bool) -> Result<game::FolderChoice, UiError> {
    Ok(state.game.set_folder_choice(&key, own, shared)?)
}

/// Sort and view of the instances page, and the launcher-wide memory an instance without its own setting uses.
#[derive(serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct InstancesView {
    sort: String,
    view: String,
    default_max_memory_mb: u32,
    default_min_memory_mb: u32,
}

#[tauri::command]
fn instances_view(state: State<'_, AppState>) -> InstancesView {
    let (sort, view, (max, min)) = state.game.instances_view();
    InstancesView { sort, view, default_max_memory_mb: max, default_min_memory_mb: min }
}

#[tauri::command]
fn instances_set_view(state: State<'_, AppState>, sort: String, view: String) -> Result<(), UiError> {
    Ok(state.game.set_instances_view(&sort, &view)?)
}

#[tauri::command]
async fn game_versions(state: State<'_, AppState>, snapshots: bool, loader: Option<String>) -> Result<Vec<game::mojang::GameVersion>, UiError> {
    Ok(state.game.game_versions(snapshots, loader.as_deref()).await?)
}

#[tauri::command]
async fn loader_versions(state: State<'_, AppState>, loader: String, minecraft: String) -> Result<Vec<game::loader::LoaderVersion>, UiError> {
    Ok(state.game.loader_versions(&loader, &minecraft).await?)
}

#[tauri::command]
fn lumora_versions(state: State<'_, AppState>) -> Vec<game::LumoraVersion> {
    state.game.lumora_versions()
}

#[tauri::command]
fn lumora_on_loader(state: State<'_, AppState>, loader: String, minecraft: String) -> bool {
    state.game.lumora_on_loader(&loader, &minecraft)
}

#[tauri::command]
fn play_running(state: State<'_, AppState>) -> Vec<game::RunningGame> {
    state.game.running()
}

/// Installs or repairs an instance (None = the selected one) and starts Minecraft; progress and the end of the game arrive as `play` events.
#[tauri::command]
#[allow(clippy::too_many_arguments)]
async fn play_start(
    app: AppHandle,
    state: State<'_, AppState>,
    instance: Option<String>,
    repair: bool,
    quick_play: Option<game::launch::QuickPlay>,
) -> Result<u32, UiError> {
    if quick_play.as_ref().is_some_and(|q| !q.valid()) {
        return Err(UiError { key: "play.failed".into(), args: vec![] });
    }
    // the first "running" of this start applies "Aktion nach dem Start" (Einstellungen › Spiel)
    let launched = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let emit: game::Emit = Arc::new(move |e: game::PlayEvent| {
        let running = e.state == "running";
        if running || e.state == "exited" {
            app.state::<discord::Presence>().poke();
        }
        let _ = app.emit("play", e);
        if running && !launched.swap(true, std::sync::atomic::Ordering::Relaxed) {
            shell::after_launch(&app);
        }
    });
    let st: &AppState = &state;
    let session = || async move {
        let s = fresh_session(st)
            .await
            .map_err(|e| game::error::GameError { key: e.key, args: e.args })?
            .ok_or_else(|| game::error::GameError::new("play.error.signed_out", &[]))?;
        Ok(game::launch::Identity {
            username: s.username.clone(),
            uuid: s.uuid.replace('-', ""),
            access_token: s.access_token.clone().unwrap_or_default(),
            xuid: s.xuid.clone(),
            demo: false,
        })
    };
    let key = instance.unwrap_or_else(|| state.game.selection().selected.key);
    Ok(state.game.play(&key, repair, quick_play, emit, session).await?)
}

/// The first five servers of the selected version's server list for the start page (Quick Play); empty when
/// switched off in the settings.
#[tauri::command]
fn quick_play_servers(state: State<'_, AppState>) -> Vec<game::QuickPlayServer> {
    state.game.quick_play_servers()
}

#[tauri::command]
fn play_cancel(state: State<'_, AppState>) {
    state.game.cancel();
}

#[tauri::command]
fn play_stop(state: State<'_, AppState>, pid: u32) {
    state.game.stop(pid);
}

/// "Beenden" (also after the question while a game runs): the launcher ends, a running game keeps going.
#[tauri::command]
fn app_quit(app: AppHandle) {
    app.exit(0);
}

pub use child::prepare_window_system;

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let paths = LauncherPaths::new(LauncherPaths::default_root());
    i18n::init(shell::language(&game::config::Config::load(&paths.config_file())));
    let args: Vec<String> = std::env::args().skip(1).collect();
    if let Some(code) = cli::run(&args, &paths, &bundled_dir()) {
        std::process::exit(code);
    }
    let tray = args.iter().any(|a| a == "--tray");
    // one launcher per Lumora folder, the Java launcher included
    let Ok(lock) = instance_lock::start(paths.root(), tray) else { return };
    let taken_over = if lock.is_some() { legacy::take_over(&paths, &game::catalog::profile_ids()) } else { Vec::new() };
    let start_config = game::config::Config::load(&paths.config_file());
    let launcher_dir = paths.root().to_path_buf();
    let state = AppState {
        accounts: AccountStore::new(&paths.auth_dir()),
        auth: Authenticator::new(net::client()),
        login: Mutex::new(None),
        game: game::Game::new(paths.clone(), net::download_client(), bundled_dir()),
        content: content::Content::new(net::client(), net::download_client(), paths.auth_dir()),
        packs: Default::default(),
        paths: paths.clone(),
        http: net::client(),
        social: Default::default(),
    };
    settings::housekeeping(&state);
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(
            tauri_plugin_log::Builder::new()
                .clear_targets()
                .target(tauri_plugin_log::Target::new(tauri_plugin_log::TargetKind::Folder {
                    path: paths.logs(),
                    file_name: Some("launcher-tauri".into()),
                }))
                .target(tauri_plugin_log::Target::new(tauri_plugin_log::TargetKind::Stdout))
                .target(livelog::log_target())
                .timezone_strategy(tauri_plugin_log::TimezoneStrategy::UseLocal)
                .level(log::LevelFilter::Info)
                .build(),
        )
        .manage(state)
        .setup(move |app| {
            shell::create_window(app.handle(), &start_config, tray)?;
            if let Some(lock) = lock {
                let handle = app.handle().clone();
                lock.serve(move || shell::show(&handle));
            }
            taken_over.iter().for_each(|n| log::info!("From the old launcher: {n}"));
            legacy::remove_program(&launcher_dir);
            discord::start(app.handle());
            // the keyring may ask the player for its password first, and the window does not wait for that
            #[cfg(target_os = "linux")]
            {
                let handle = app.handle().clone();
                std::thread::spawn(move || {
                    handle.state::<AppState>().accounts.protect();
                    log::info!("Sign-in and keys: {}", if secret::encrypts() { "in the keyring" } else { "no keyring, no encrypted chat" });
                    social::apply(&handle);
                });
            }
            #[cfg(not(target_os = "linux"))]
            social::apply(app.handle());
            builds::stay_signed_in(app.handle());
            Ok(())
        })
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::CloseRequested { api, .. } = event {
                shell::on_close_requested(window.app_handle(), api);
            }
        })
        .invoke_handler(tauri::generate_handler![
            app_info,
            appearance,
            player_skin,
            accounts_list,
            accounts_set_active,
            accounts_remove,
            accounts_session_readable,
            accounts_ensure_session,
            login_browser,
            login_device,
            login_cancel,
            login_reopen_browser,
            login_open_verification,
            play_selection,
            play_select,
            instances_list,
            instances_addable,
            instances_add_built_in,
            instances_remove_built_in,
            instances_create,
            instances_rename,
            instances_update,
            instances_duplicate,
            instances_delete,
            instances_open_folder,
            instances_choose_icon,
            instances_view,
            instances_set_view,
            instances_folder_choice,
            instances_set_folder_choice,
            pick_java,
            game_versions,
            loader_versions,
            lumora_versions,
            lumora_on_loader,
            builds::builds_state,
            builds::builds_refresh,
            builds::builds_auto,
            builds::builds_install,
            builds::builds_cancel,
            builds::builds_use,
            builds::builds_use_shipped,
            builds::builds_automatic,
            builds::builds_remove,
            builds::builds_set_channel,
            builds::builds_data_choice,
            play_running,
            play_start,
            play_cancel,
            quick_play_servers,
            play_stop,
            content_commands::discover_settings,
            content_commands::discover_set_view,
            content_commands::discover_toggle_favorite,
            content_commands::discover_remember_search,
            content_commands::content_instances,
            content_commands::content_search,
            content_commands::content_categories,
            content_commands::content_image,
            content_commands::content_project,
            content_commands::content_projects,
            content_commands::content_versions,
            content_commands::content_changelog,
            content_commands::content_open_page,
            content_commands::content_open_link,
            content_commands::content_plan,
            content_commands::content_install,
            content_commands::content_cancel,
            content_commands::content_counts,
            content_commands::content_list,
            content_commands::content_set_enabled,
            content_commands::content_remove,
            content_commands::content_set_pinned,
            content_commands::content_reveal,
            content_commands::content_open_folder,
            content_commands::content_pick_files,
            content_commands::content_classify,
            content_commands::content_add_files,
            content_commands::content_transfer,
            content_commands::content_export,
            content_commands::content_addons,
            content_commands::content_addon_set_enabled,
            content_commands::content_worlds,
            content_commands::content_datapack_remove,
            content_commands::content_updates,
            content_commands::content_apply_updates,
            content_commands::curseforge_key_present,
            content_commands::curseforge_key_set,
            pack_commands::pack_pick_file,
            pack_commands::pack_analyze,
            pack_commands::pack_import,
            pack_commands::modpack_download,
            pack_commands::archive_import,
            pack_commands::import_sources,
            pack_commands::import_scan,
            pack_commands::import_size,
            pack_commands::import_found,
            pack_commands::import_cancel,
            pack_commands::instance_export,
            pack_commands::backup_supported,
            pack_commands::backup_list,
            pack_commands::backup_create,
            pack_commands::backup_restore,
            pack_commands::backup_delete,
            pack_commands::backup_open_folder,
            pack_commands::merge_settings_overwrites,
            pack_commands::merge_settings,
            pack_commands::merge_content,
            settings::settings_get,
            settings::settings_set,
            settings::settings_pick_folder,
            settings::settings_pick_java,
            settings::settings_open_folder,
            settings::open_known_page,
            settings::curseforge_key_test,
            settings::autostart_set,
            settings::settings_ingame_theme,
            settings::settings_reset_client,
            settings::settings_restore_instances,
            settings::settings_reset_defaults,
            settings::storage_scan,
            settings::storage_clear,
            settings::storage_clear_unused,
            settings::storage_open,
            updater::launcher_update_check,
            updater::launcher_update_open,
            updater::launcher_update_install,
            updater::component_updates_check,
            updater::component_updates_apply,
            livelog::live_log,
            livelog::live_log_folder,
            livelog::old_logs,
            livelog::old_log,
            livelog::old_logs_folder,
            diagnostics::diagnostics_check,
            diagnostics::diagnostics_open,
            diagnostics::crash_instances,
            diagnostics::crashes_list,
            diagnostics::crash_load,
            diagnostics::crash_text,
            diagnostics::crash_open_file,
            diagnostics::crash_zip,
            diagnostics::crash_analyze,
            diagnostics::crash_disable_mod,
            account_commands::skin_of,
            account_commands::skin_lookup,
            account_commands::skin_default,
            account_commands::skin_profile,
            account_commands::skin_pick_file,
            account_commands::skin_upload,
            account_commands::skin_reset,
            account_commands::skin_cape,
            account_commands::skin_library,
            account_commands::skin_library_apply,
            account_commands::skin_library_delete,
            account_commands::security_sessions,
            account_commands::history_get,
            account_commands::history_set_enabled,
            account_commands::history_clear,
            account_commands::history_remove_server,
            library::library_data,
            library::server_ping,
            library::library_thumbnail,
            library::library_open,
            library::library_backup_world,
            servers::servers_list,
            servers::servers_ping,
            servers::servers_rate,
            servers::servers_add,
            servers::servers_remove,
            news::news_lumora,
            news::news_unseen,
            news::news_mark_seen,
            news::news_minecraft,
            news::news_article,
            news::news_image,
            news::news_open_link,
            perf::perf_info,
            perf::perf_system,
            perf::perf_apply,
            perf::perf_restore,
            social::social_state,
            social::social_chat,
            social::social_focus,
            social::social_history,
            social::social_direct,
            social::social_direct_search,
            social::social_direct_write,
            social::files::social_files_pick,
            social::files::social_files_add,
            social::files::social_files_paste,
            social::files::social_files_leave,
            social::files::social_files_stop,
            social::files::social_files_send,
            social::files::social_file_show,
            social::files::social_file_save,
            social::files::social_report_file_show,
            social::files::social_report_file_save,
            social::links::social_link_look,
            social::links::social_link_open,
            social::social_group,
            social::social_group_found,
            social::social_group_edit,
            social::social_group_preview,
            social::social_group_join,
            social::social_typing,
            social::social_reconnect,
            social::social_action,
            social::social_friend_sort,
            social::social_folder_save,
            social::social_folder_delete,
            social::social_folder_move,
            social::social_card,
            social::social_open_link,
            social::social_find,
            social::social_suggestions,
            social::social_activities,
            social::social_alerts_mark,
            social::social_alert_settings,
            social::social_alert_change,
            social::social_alert_try,
            social::social_notes,
            social::social_note_set,
            social::moderation::social_rights,
            social::moderation::social_reports,
            social::moderation::social_report_close,
            social::moderation::social_sanctions,
            social::moderation::social_punish,
            social::moderation::social_profile_of,
            social::moderation::social_profile_clear,
            social::moderation::social_lift,
            social::moderation::social_limits,
            social::moderation::social_limit_set,
            social::account::social_account,
            social::account::social_account_export,
            social::account::social_account_delete,
            social::account::social_account_keep,
            social::device_commands::social_devices,
            social::device_commands::social_devices_set_up,
            social::device_commands::social_devices_join,
            social::device_commands::social_devices_join_cancel,
            social::device_commands::social_devices_restore,
            social::device_commands::social_devices_reclaim,
            social::device_commands::social_devices_give_up,
            social::device_commands::social_devices_dropped,
            social::device_commands::social_devices_approve,
            social::device_commands::social_devices_reject,
            social::device_commands::social_devices_rename,
            social::device_commands::social_devices_remove,
            social::device_commands::social_identity_new,
            social::device_commands::social_identity_refuse,
            social::device_commands::social_identity_keep,
            social::device_commands::social_identity_old_use,
            social::device_commands::social_identity_old_forget,
            social::device_commands::social_devices_joined,
            social::device_commands::social_devices_not_joined,
            social::device_commands::social_devices_recognize,
            social::device_commands::social_recovery_new,
            social::device_commands::social_recovery_copy,
            social::device_commands::social_recovery_print,
            social::device_commands::social_recovery_drop,
            social::device_commands::social_recovery_confirm,
            social::device_commands::social_safety,
            social::device_commands::social_safety_decide,
            social::device_commands::social_sessions,
            social::device_commands::social_session_end,
            app_quit
        ])
        .build(tauri::generate_context!())
        .expect("error while starting the Lumora launcher")
        .run(|_app, event| match event {
            tauri::RunEvent::Exit => {
                clipboard::clear_secret();
                instance_lock::release();
            }
            // a click on the Dock icon, or the app was started again
            #[cfg(target_os = "macos")]
            tauri::RunEvent::Reopen { .. } => shell::show(_app),
            _ => {}
        });
}

#[cfg(test)]
mod tests {
    use std::path::Path;

    #[test]
    fn finds_the_shipped_files() {
        assert_eq!(super::shipped_dir(Path::new("/Applications/Lumora Launcher.app/Contents/MacOS")), Path::new("/Applications/Lumora Launcher.app/Contents/Resources"));
        assert_eq!(super::shipped_dir(Path::new("/x/Lumora Launcher")), Path::new("/x/Lumora Launcher"));
        assert_eq!(super::shipped_dir(Path::new("/usr/bin")), Path::new("/usr/lib/Lumora Launcher"));
        assert_eq!(super::shipped_dir(Path::new("/tmp/.mount_x/usr/bin")), Path::new("/tmp/.mount_x/usr/lib/Lumora Launcher"));
    }
}
