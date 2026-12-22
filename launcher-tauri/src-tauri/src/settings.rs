//! Einstellungen (stage 5), ported from the Java launcher's `SettingsPage`: every value is read from and written to
//! `config/launcher.json` right away (no save button). The web view sends a key and a value; Rust only accepts the
//! keys of the settings page and checks every value as the Java launcher's `LauncherConfig` does.

use std::path::PathBuf;
use std::sync::Mutex;

use serde::Serialize;
use serde_json::{json, Map, Value};
use tauri::{AppHandle, Manager, State};
use tauri_plugin_dialog::DialogExt;

use crate::content::model::{ProjectType, SearchQuery};
use crate::game::config::{minecraft_dir, Config, MAX_MEMORY_MB, MIN_MEMORY_MB};
use crate::game::error::GameError;
use crate::storage::{self, Kind, Storage};
use crate::{shell, AppState, UiError};

type CmdResult<T> = Result<T, UiError>;

fn ui(key: &'static str, args: &[&dyn ToString]) -> UiError {
    GameError::new(key, args).into()
}

fn io_ui(e: std::io::Error) -> UiError {
    GameError::from(e).into()
}

/// On/off settings and their defaults (LauncherConfig).
const BOOLS: &[(&str, bool)] = &[
    ("portableSelfUpdate", true),
    ("checkForUpdates", true),
    ("prereleases", false),
    ("minimizeToTray", false),
    ("showSnapshots", false),
    ("quickPlay", true),
    ("reduceMotion", false),
    ("hardwareAcceleration", true),
    ("multipleInstances", false),
    ("forceFullscreen", false),
    ("performanceFlags", true),
    ("rememberPatch", false),
    ("socialShareServer", true),
    ("connectionHistory", true),
    ("unreadBadge", true),
    ("discordShowServer", true),
    ("anonymousStats", false),
    ("heapDumpOnOom", false),
    ("hangDump", false),
    ("advancedSettings", false),
];

/// Choices; the first value is the default.
const CHOICES: &[(&str, &[&str])] = &[
    ("language", &["de_de", "en_us"]),
    ("startPage", &["home", "news", "servers", "social"]),
    ("afterLaunch", &["keep", "hide", "close"]),
    ("graphicsBackend", &["default", "vulkan", "opengl"]),
    ("notificationLevel", &["all", "messages", "none"]),
    ("debugMode", &["off", "listen", "attach"]),
];

/// Numbers: (key, min, max, default).
const INTS: &[(&str, i64, i64, i64)] = &[("parallelDownloads", 1, 16, 8), ("downloadCacheGb", 0, 256, 8)];
const LOG_DAYS: &[i64] = &[0, 3, 7, 14, 30];
const DEFAULT_DEBUG_ADDRESS: &str = "127.0.0.1:5005";

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileChip {
    id: String,
    minecraft_version: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Settings {
    values: Map<String, Value>,
    version: &'static str,
    /// The data folder of this session and the one chosen for the next start.
    data_dir: String,
    install_dir: String,
    standard_dir: String,
    /// The launcher's own folder (settings, accounts, launcher logs).
    launcher_dir: String,
    total_ram_mb: u64,
    profiles: Vec<ProfileChip>,
    /// None: not available (only the installed launcher can start with Windows).
    autostart: Option<bool>,
    curseforge: bool,
}

fn values(c: &Config) -> Map<String, Value> {
    let mut m = Map::new();
    for (k, d) in BOOLS {
        m.insert((*k).into(), json!(c.bool_or(k, *d)));
    }
    for (k, opts) in CHOICES {
        let v = c.string(k).filter(|v| opts.contains(&v.as_str())).unwrap_or_else(|| opts[0].to_string());
        m.insert((*k).into(), json!(v));
    }
    for (k, min, max, d) in INTS {
        m.insert((*k).into(), json!(c.get::<i64>(k).unwrap_or(*d).clamp(*min, *max)));
    }
    m.insert("logRetentionDays".into(), json!(c.get::<i64>("logRetentionDays").filter(|d| LOG_DAYS.contains(d)).unwrap_or(0)));
    m.insert("maxMemoryMb".into(), json!(c.max_memory_mb()));
    m.insert("minMemoryMb".into(), json!(c.min_memory_mb()));
    let (w, h) = c.window_size().map_or((None, None), |(w, h)| (Some(w), Some(h)));
    m.insert("windowWidth".into(), json!(w));
    m.insert("windowHeight".into(), json!(h));
    m.insert("accentColor".into(), json!(c.accent_color()));
    m.insert("pixelStyle".into(), json!(c.pixel_style()));
    m.insert("javaPath".into(), json!(c.java_path()));
    m.insert("extraJvmArgs".into(), json!(c.extra_jvm_args()));
    m.insert("environmentVariables".into(), json!(c.list("environmentVariables")));
    m.insert("debugAddress".into(), json!(c.debug_address().unwrap_or_else(|| DEFAULT_DEBUG_ADDRESS.into())));
    m.insert("visibleProfiles".into(), json!(c.list("visibleProfiles")));
    m
}

pub(crate) fn total_ram_mb() -> u64 {
    #[cfg(windows)]
    {
        use windows::Win32::System::SystemInformation::{GlobalMemoryStatusEx, MEMORYSTATUSEX};
        let mut s = MEMORYSTATUSEX { dwLength: std::mem::size_of::<MEMORYSTATUSEX>() as u32, ..Default::default() };
        // SAFETY: dwLength is set and the struct lives for the call
        if unsafe { GlobalMemoryStatusEx(&mut s) }.is_ok() {
            return s.ullTotalPhys / (1024 * 1024);
        }
    }
    8192
}

fn settings_of(state: &AppState) -> Settings {
    let (config, paths) = state.game.config();
    Settings {
        values: values(&config),
        version: env!("CARGO_PKG_VERSION"),
        data_dir: paths.root().display().to_string(),
        install_dir: config.install_dir().unwrap_or_else(|| state.game.bootstrap().root().to_path_buf()).display().to_string(),
        standard_dir: config.standard_game_dir().unwrap_or_else(minecraft_dir).display().to_string(),
        launcher_dir: state.game.bootstrap().root().display().to_string(),
        total_ram_mb: total_ram_mb(),
        profiles: state
            .game
            .catalog()
            .profiles
            .iter()
            .map(|p| ProfileChip { id: p.id.clone(), minecraft_version: p.minecraft_version.clone() })
            .collect(),
        autostart: shell::autostart_enabled(),
        curseforge: state.content.curseforge_key_present(),
    }
}

#[tauri::command]
pub fn settings_get(state: State<'_, AppState>) -> Settings {
    settings_of(&state)
}

fn valid_env(entry: &str) -> bool {
    static RE: std::sync::LazyLock<regex::Regex> =
        std::sync::LazyLock::new(|| regex::Regex::new(r"^[A-Za-z_][A-Za-z0-9_]{0,127}=[^\r\n\x00]{0,4096}$").expect("valid regex"));
    RE.is_match(entry)
}

fn valid_debug_address(a: &str) -> bool {
    static RE: std::sync::LazyLock<regex::Regex> =
        std::sync::LazyLock::new(|| regex::Regex::new(r"^(localhost|127\.0\.0\.1|\[::1]):([0-9]{1,5})$").expect("valid regex"));
    RE.captures(a).and_then(|c| c[2].parse::<u32>().ok()).is_some_and(|p| (1..=65535).contains(&p))
}

fn bounded(v: &Value, min: i64, max: i64) -> Option<i64> {
    v.as_i64().filter(|n| (min..=max).contains(n))
}

/// Applies one change to the settings document; Err for an unknown key or a value the page cannot send.
fn apply(c: &mut Config, profiles: &[String], key: &str, v: &Value) -> Result<(), UiError> {
    let bad = || ui("settings.invalid_value", &[&key]);
    if let Some((k, _)) = BOOLS.iter().find(|(k, _)| *k == key) {
        c.set(k, v.as_bool().ok_or_else(bad)?);
        return Ok(());
    }
    if let Some((k, opts)) = CHOICES.iter().find(|(k, _)| *k == key) {
        let s = v.as_str().filter(|s| opts.contains(s)).ok_or_else(bad)?;
        c.set(k, s);
        if *k == "notificationLevel" {
            c.set("socialNotifications", s != "none");
        }
        return Ok(());
    }
    if let Some((k, min, max, _)) = INTS.iter().find(|(k, ..)| *k == key) {
        c.set(k, bounded(v, *min, *max).ok_or_else(bad)?);
        return Ok(());
    }
    match key {
        "pixelStyle" => {
            c.set("pixelStyle", v.as_bool().ok_or_else(bad)?);
            c.set("schemaVersion", 3);
        }
        "logRetentionDays" => c.set(key, v.as_i64().filter(|d| LOG_DAYS.contains(d)).ok_or_else(bad)?),
        "maxMemoryMb" => {
            let max = bounded(v, i64::from(MIN_MEMORY_MB), i64::from(MAX_MEMORY_MB)).ok_or_else(bad)?;
            c.set(key, max);
            c.set("minMemoryMb", i64::from(c.min_memory_mb()).min(max));
        }
        "windowSize" => {
            // like the Java page: a value outside the range counts as "not set"
            let w = v.get("width").and_then(|x| bounded(x, 640, 16384));
            let h = v.get("height").and_then(|x| bounded(x, 480, 16384));
            c.set("windowWidth", w);
            c.set("windowHeight", h);
        }
        "accentColor" => {
            let s = v.as_str().filter(|s| s.len() == 7 && s.starts_with('#') && s[1..].chars().all(|ch| ch.is_ascii_hexdigit())).ok_or_else(bad)?;
            c.set(key, s.to_ascii_uppercase());
        }
        "javaPath" => {
            let s = v.as_str().map(str::trim).unwrap_or("");
            if s.chars().count() > 1024 || s.chars().any(char::is_control) {
                return Err(bad());
            }
            c.set(key, (!s.is_empty()).then_some(s));
        }
        "extraJvmArgs" => {
            let args: Vec<&str> = v.as_str().ok_or_else(bad)?.split_whitespace().collect();
            if args.len() > 200 || args.iter().any(|a| a.len() > 4096) {
                return Err(bad());
            }
            c.set(key, args);
        }
        "environmentVariables" => {
            // one entry per line or comma (LaunchOptions.parseEnvironment)
            let text = v.as_str().ok_or_else(bad)?;
            let parsed: Vec<&str> = text.split(['\r', '\n', ',']).map(str::trim).filter(|p| !p.is_empty()).collect();
            let invalid: Vec<&str> = parsed.iter().copied().filter(|e| !valid_env(e)).collect();
            if !invalid.is_empty() {
                let text = crate::i18n::t("settings.game.env.invalid", &[]) + &invalid.join("\n");
                return Err(UiError::from(GameError::plain(text)));
            }
            c.set(key, parsed);
        }
        "debugAddress" => {
            let s = v.as_str().map(str::trim).filter(|s| valid_debug_address(s)).ok_or_else(|| ui("settings.debug.address.invalid", &[]))?;
            c.set(key, s);
        }
        "visibleProfiles" => {
            let chosen: Vec<String> = v
                .as_array()
                .ok_or_else(bad)?
                .iter()
                .filter_map(Value::as_str)
                .filter(|id| profiles.iter().any(|p| p == id))
                .map(str::to_string)
                .collect();
            if chosen.is_empty() {
                return Err(bad());
            }
            if !chosen.iter().any(|id| Some(id) == c.selected_profile().as_ref()) {
                c.set("selectedProfile", &chosen[0]);
            }
            // all versions = an empty list
            c.set(key, if chosen.len() == profiles.len() { Vec::new() } else { chosen });
        }
        _ => return Err(bad()),
    }
    Ok(())
}

/// Changes one setting and returns the page's new state.
#[tauri::command]
pub fn settings_set(app: AppHandle, state: State<'_, AppState>, key: String, value: Value) -> CmdResult<Settings> {
    let (mut config, _) = state.game.config();
    let profiles: Vec<String> = state.game.catalog().profiles.iter().map(|p| p.id.clone()).collect();
    apply(&mut config, &profiles, &key, &value)?;
    config.save().map_err(io_ui)?;
    match key.as_str() {
        "minimizeToTray" | "notificationLevel" => shell::sync_tray(&app),
        "discordShowServer" => app.state::<crate::discord::Presence>().poke(),
        _ => {}
    }
    Ok(settings_of(&state))
}

/// "Ändern" for the data folder ("data") or the standard game folder ("game"); None when cancelled.
#[tauri::command]
pub async fn settings_pick_folder(app: AppHandle, state: State<'_, AppState>, which: String) -> CmdResult<Option<Settings>> {
    let (mut config, _) = state.game.config();
    let start = match which.as_str() {
        "data" => config.install_dir().unwrap_or_else(|| state.game.bootstrap().root().to_path_buf()),
        "game" => config.standard_game_dir().unwrap_or_else(minecraft_dir),
        _ => return Err(ui("settings.invalid_value", &[&which])),
    };
    let picked = app.dialog().file().set_directory(&start).blocking_pick_folder();
    let Some(dir) = picked.and_then(|p| p.into_path().ok()) else { return Ok(None) };
    let dir = std::path::absolute(&dir).unwrap_or(dir);
    if which == "data" {
        let default = state.game.bootstrap().root().to_path_buf();
        config.set("installDir", (dir != default).then(|| dir.display().to_string()));
    } else {
        config.set("standardGameDir", (dir != minecraft_dir()).then(|| dir.display().to_string()));
    }
    config.save().map_err(io_ui)?;
    Ok(Some(settings_of(&state)))
}

/// Chooses Java for all games (Einstellungen › Spiel › Java); None when cancelled.
#[tauri::command]
pub async fn settings_pick_java(app: AppHandle, state: State<'_, AppState>) -> CmdResult<Option<Settings>> {
    let picked = app.dialog().file().set_title(crate::i18n::t("settings.game.java.choose", &[])).add_filter("Java", &["exe"]).blocking_pick_file();
    let Some(path) = picked.and_then(|p| p.into_path().ok()) else { return Ok(None) };
    let (mut config, _) = state.game.config();
    config.set("javaPath", path.display().to_string());
    config.save().map_err(io_ui)?;
    Ok(Some(settings_of(&state)))
}

fn open_dir(dir: &std::path::Path) -> CmdResult<()> {
    let _ = std::fs::create_dir_all(dir);
    tauri_plugin_opener::open_path(dir, None::<&str>).map_err(|e| {
        log::warn!("Open folder failed: {e}");
        ui("error.open_folder", &[])
    })
}

/// Opens one of the launcher's folders: "data", "game" (standard game folder), "launcher", "logs".
#[tauri::command]
pub fn settings_open_folder(state: State<'_, AppState>, which: String) -> CmdResult<()> {
    let (config, paths) = state.game.config();
    let dir: PathBuf = match which.as_str() {
        "data" => paths.root().to_path_buf(),
        "game" => config.standard_game_dir().unwrap_or_else(minecraft_dir),
        "launcher" => state.game.bootstrap().root().to_path_buf(),
        "logs" => state.game.bootstrap().logs(),
        _ => return Err(ui("settings.invalid_value", &[&which])),
    };
    open_dir(&dir)
}

/// Opens one of the fixed public pages the settings link to (never an address from the web view).
#[tauri::command]
pub fn open_known_page(which: String) -> CmdResult<()> {
    let url = match which.as_str() {
        "curseforge_console" => "https://console.curseforge.com/",
        "ms_two_step" => "https://account.live.com/proofs/manage/additional",
        "ms_activity" => "https://account.live.com/Activity",
        _ => return Err(ui("settings.invalid_value", &[&which])),
    };
    crate::open_external(url).map_err(|e| UiError { key: "auth.browser_failed".into(), args: vec![e] })
}

/// "Prüfen": one CurseForge search with the stored key.
#[tauri::command]
pub async fn curseforge_key_test(state: State<'_, AppState>) -> CmdResult<()> {
    if !state.content.curseforge_key_present() {
        return Err(ui("discover.curseforge.key", &[]));
    }
    let q = SearchQuery { text: "jei".into(), project_type: Some(ProjectType::Mod), limit: 1, ..Default::default() };
    match state.content.repo.curseforge.search(&q).await {
        Ok(_) => Ok(()),
        Err(e) => Err(ui("settings.integrations.curseforge.bad", &[&e])),
    }
}

/// "Mit Windows starten".
#[tauri::command]
pub fn autostart_set(on: bool) -> CmdResult<bool> {
    if shell::set_autostart(on) {
        Ok(on)
    } else {
        Err(ui(if on { "settings.general.autostart.failed_on" } else { "settings.general.autostart.failed_off" }, &[]))
    }
}

/// "Ingame-Erlebnis anpassen": menu design in the game, taken over once per version at its next start.
#[tauri::command]
pub fn settings_ingame_theme(state: State<'_, AppState>, lumora: bool) -> CmdResult<()> {
    let (mut config, _) = state.game.config();
    config.set("gameTheme", if lumora { "lumora" } else { "vanilla" });
    let millis = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0);
    config.set("gameThemeSeed", format!("launcher-{millis}"));
    config.save().map_err(io_ui)
}

/// "Lumora-Client-Einstellungen zurücksetzen": every instance's `config` folder is renamed to
/// `config.backup-<time>` (kept as a backup). Returns how many were renamed.
#[tauri::command]
pub fn settings_reset_client(state: State<'_, AppState>) -> CmdResult<usize> {
    if !state.game.running().is_empty() {
        return Err(ui("settings.debug.client_reset.running", &[]));
    }
    let (_, paths) = state.game.config();
    let stamp = local_stamp();
    let mut renamed = 0;
    for parent in ["data", "instances"] {
        let Ok(rd) = std::fs::read_dir(paths.root().join(parent)) else { continue };
        let mut dirs: Vec<PathBuf> = rd.flatten().filter(|e| e.file_type().is_ok_and(|t| t.is_dir())).map(|e| e.path()).collect();
        dirs.sort();
        for inst in dirs {
            let config = inst.join("config");
            if std::fs::symlink_metadata(&config).is_ok_and(|m| m.is_dir()) {
                std::fs::rename(&config, inst.join(format!("config.backup-{stamp}")))
                    .map_err(|e| ui("settings.debug.client_reset.failed", &[&e]))?;
                renamed += 1;
            }
        }
    }
    log::info!("Lumora settings reset: {renamed} folders kept as config.backup-{stamp}");
    Ok(renamed)
}

/// yyyyMMdd-HHmmss in local time (Windows: the system clock's local time).
fn local_stamp() -> String {
    #[cfg(windows)]
    {
        use windows::Win32::System::SystemInformation::GetLocalTime;
        // SAFETY: plain call without arguments
        let t = unsafe { GetLocalTime() };
        format!("{:04}{:02}{:02}-{:02}{:02}{:02}", t.wYear, t.wMonth, t.wDay, t.wHour, t.wMinute, t.wSecond)
    }
    #[cfg(not(windows))]
    {
        let s = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
        format!("{s}")
    }
}

/// "Instanzen von Festplatte wiederherstellen": folders in `instances/` without a choice become own instances with
/// their own settings again. Returns the ids added.
#[tauri::command]
pub fn settings_restore_instances(state: State<'_, AppState>) -> CmdResult<Vec<String>> {
    static ID: std::sync::LazyLock<regex::Regex> =
        std::sync::LazyLock::new(|| regex::Regex::new(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$").expect("valid regex"));
    let (mut config, paths) = state.game.config();
    let mut added = Vec::new();
    if let Ok(rd) = std::fs::read_dir(paths.root().join("instances")) {
        let mut ids: Vec<String> =
            rd.flatten().filter(|e| e.file_type().is_ok_and(|t| t.is_dir())).map(|e| e.file_name().to_string_lossy().into_owned()).collect();
        ids.sort();
        for id in ids {
            if ID.is_match(&id) && !config.has_instance_choice(&id) {
                config.set_instance_choice(&id, crate::game::config::InstanceChoice { own: true, shared_settings: false });
                added.push(id);
            }
        }
    }
    if !added.is_empty() {
        config.save().map_err(io_ui)?;
    }
    Ok(added)
}

/// "Einstellungen zurücksetzen": the launcher settings back to their defaults (accounts, instances and folders stay).
#[tauri::command]
pub fn settings_reset_defaults(app: AppHandle, state: State<'_, AppState>) -> CmdResult<Settings> {
    let (mut config, _) = state.game.config();
    for (k, d) in BOOLS {
        // as the Java page: the advanced mode, statistics and Discord stay as they are
        if !["advancedSettings", "anonymousStats", "discordShowServer"].contains(k) {
            config.set(k, *d);
        }
    }
    for (k, opts) in CHOICES {
        if *k != "language" {
            config.set(k, opts[0]);
        }
    }
    for (k, _, _, d) in INTS {
        config.set(k, *d);
    }
    config.set("logRetentionDays", 0);
    config.set("maxMemoryMb", 4096);
    config.set("minMemoryMb", 1024);
    config.set("javaPath", Value::Null);
    config.set("extraJvmArgs", Vec::<String>::new());
    config.set("environmentVariables", Vec::<String>::new());
    config.set("windowWidth", Value::Null);
    config.set("windowHeight", Value::Null);
    config.set("accentColor", crate::game::config::DEFAULT_ACCENT);
    config.set("pixelStyle", true);
    config.set("debugAddress", DEFAULT_DEBUG_ADDRESS);
    config.set("socialNotifications", true);
    config.save().map_err(io_ui)?;
    shell::sync_tray(&app);
    Ok(settings_of(&state))
}

// ---- storage

#[tauri::command]
pub async fn storage_scan(state: State<'_, AppState>) -> CmdResult<storage::Report> {
    let (_, paths) = state.game.config();
    tokio::task::spawn_blocking(move || Storage { paths: &paths }.scan()).await.map_err(|e| UiError::from(GameError::plain(e.to_string())))
}

fn storage_kind(kind: &str) -> CmdResult<Kind> {
    Kind::parse(kind).ok_or_else(|| ui("settings.invalid_value", &[&kind]))
}

/// "Leeren" of a category the launcher can download again; not while a game runs.
#[tauri::command]
pub async fn storage_clear(state: State<'_, AppState>, kind: String) -> CmdResult<u64> {
    let k = storage_kind(&kind)?;
    if !state.game.running().is_empty() {
        return Err(ui("storage.game_running", &[]));
    }
    let (_, paths) = state.game.config();
    tokio::task::spawn_blocking(move || Storage { paths: &paths }.clear(k))
        .await
        .map_err(|e| UiError::from(GameError::plain(e.to_string())))?
        .map_err(|e| UiError::from(GameError::plain(e.to_string())))
}

/// "Ungenutzte Dateien entfernen"; not while a game runs.
#[tauri::command]
pub async fn storage_clear_unused(state: State<'_, AppState>) -> CmdResult<u64> {
    if !state.game.running().is_empty() {
        return Err(ui("storage.game_running", &[]));
    }
    let (_, paths) = state.game.config();
    tokio::task::spawn_blocking(move || Storage { paths: &paths }.clear_unused()).await.map_err(|e| UiError::from(GameError::plain(e.to_string())))
}

#[tauri::command]
pub fn storage_open(state: State<'_, AppState>, kind: String) -> CmdResult<()> {
    let k = storage_kind(&kind)?;
    let (_, paths) = state.game.config();
    open_dir(&Storage { paths: &paths }.folder(k))
}

/// Clean-up at start (Einstellungen › Speicher): download cache limit and old game logs, in the background.
pub fn housekeeping(state: &AppState) {
    let (config, paths) = state.game.config();
    let cache_gb = config.get::<u64>("downloadCacheGb").unwrap_or(8).min(256);
    let days = config.get::<u32>("logRetentionDays").filter(|d| LOG_DAYS.contains(&i64::from(*d))).unwrap_or(0);
    std::thread::Builder::new()
        .name("housekeeping".into())
        .spawn(move || {
            storage::prune_cache(&paths.root().join("cache").join("mods"), cache_gb * 1024 * 1024 * 1024);
            storage::delete_old_logs(&paths, days);
        })
        .ok();
}

// ---- launcher update check (the update itself comes with the new installer)

const REPOSITORY: &str = "LumoraClient/lumora-launcher";

#[derive(Serialize, Clone)]
#[serde(rename_all = "camelCase")]
pub struct LauncherRelease {
    version: String,
    notes: String,
}

static RELEASE_PAGE: Mutex<Option<String>> = Mutex::new(None);

/// Compares "1.2.3" and "1.2.3-pre.1" like the Java launcher's `LauncherUpdate.compare` (a pre-release is older).
fn compare(a: &str, b: &str) -> std::cmp::Ordering {
    let split = |s: &str| {
        let s = s.trim_start_matches('v');
        let (main, pre) = s.split_once(['-', '+']).map_or((s, None), |(m, p)| (m, Some(p.to_string())));
        (main.split('.').map(|x| x.parse::<u64>().unwrap_or(0)).collect::<Vec<_>>(), pre)
    };
    let (x, xp) = split(a);
    let (y, yp) = split(b);
    for i in 0..x.len().max(y.len()) {
        let o = x.get(i).unwrap_or(&0).cmp(y.get(i).unwrap_or(&0));
        if o.is_ne() {
            return o;
        }
    }
    match (xp, yp) {
        (None, Some(_)) => std::cmp::Ordering::Greater,
        (Some(_), None) => std::cmp::Ordering::Less,
        (Some(p), Some(q)) => p.cmp(&q),
        (None, None) => std::cmp::Ordering::Equal,
    }
}

/// Looks for a newer launcher on GitHub Releases (pre-releases only on that channel); None when up to date.
#[tauri::command]
pub async fn launcher_update_check(state: State<'_, AppState>) -> CmdResult<Option<LauncherRelease>> {
    let pre = state.game.config().0.bool_or("prereleases", false);
    let url = format!("https://api.github.com/repos/{REPOSITORY}/releases?per_page=30");
    let failed = |e: String| UiError::from(GameError::plain(e));
    let resp = state.http.get(&url).header("Accept", "application/vnd.github+json").send().await.map_err(|e| failed(e.to_string()))?;
    if !resp.status().is_success() {
        return Err(failed(format!("HTTP {}", resp.status().as_u16())));
    }
    let list: Vec<Value> = resp.json().await.map_err(|e| failed(e.to_string()))?;
    let current = env!("CARGO_PKG_VERSION");
    let best = list
        .iter()
        .filter(|r| !r["draft"].as_bool().unwrap_or(false) && (pre || !r["prerelease"].as_bool().unwrap_or(false)))
        .filter_map(|r| {
            let tag = r["tag_name"].as_str()?.trim_start_matches('v').to_string();
            let page = r["html_url"].as_str()?.to_string();
            page.starts_with(&format!("https://github.com/{REPOSITORY}/releases/")).then(|| (tag, page, r["body"].as_str().unwrap_or("").to_string()))
        })
        .max_by(|a, b| compare(&a.0, &b.0));
    match best {
        Some((version, page, notes)) if compare(&version, current).is_gt() => {
            *RELEASE_PAGE.lock().unwrap_or_else(|e| e.into_inner()) = Some(page);
            let notes: String = notes.chars().take(4000).collect();
            Ok(Some(LauncherRelease { version, notes }))
        }
        _ => Ok(None),
    }
}

/// Opens the page of the release the last check found.
#[tauri::command]
pub fn launcher_update_open() -> CmdResult<()> {
    let page = RELEASE_PAGE.lock().unwrap_or_else(|e| e.into_inner()).clone();
    match page {
        Some(p) => crate::open_external(&p).map_err(|e| UiError { key: "auth.browser_failed".into(), args: vec![e] }),
        None => Ok(()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn config() -> (tempfile::TempDir, Config) {
        let d = tempfile::tempdir().unwrap();
        let c = Config::load(&d.path().join("launcher.json"));
        (d, c)
    }

    #[test]
    fn accepts_only_known_keys_and_valid_values() {
        let (_d, mut c) = config();
        let p = vec!["a".to_string(), "b".to_string()];
        assert!(apply(&mut c, &p, "quickPlay", &json!(false)).is_ok());
        assert!(!c.bool_or("quickPlay", true));
        assert!(apply(&mut c, &p, "quickPlay", &json!("no")).is_err());
        assert!(apply(&mut c, &p, "installDir", &json!("C:/x")).is_err());
        assert!(apply(&mut c, &p, "afterLaunch", &json!("explode")).is_err());
        assert!(apply(&mut c, &p, "parallelDownloads", &json!(17)).is_err());
        assert!(apply(&mut c, &p, "accentColor", &json!("#12345g")).is_err());
        assert!(apply(&mut c, &p, "accentColor", &json!("#a1b2c3")).is_ok());
        assert_eq!(c.accent_color(), "#A1B2C3");
        assert!(apply(&mut c, &p, "debugAddress", &json!("10.0.0.1:5005")).is_err());
        assert!(apply(&mut c, &p, "debugAddress", &json!("localhost:9000")).is_ok());
        assert!(apply(&mut c, &p, "environmentVariables", &json!("OK=1\nbad name=2")).is_err());
        assert!(apply(&mut c, &p, "environmentVariables", &json!("OK=1, B=2")).is_ok());
        assert_eq!(c.list("environmentVariables"), vec!["OK=1", "B=2"]);
    }

    #[test]
    fn memory_window_and_versions() {
        let (_d, mut c) = config();
        let p = vec!["a".to_string(), "b".to_string()];
        c.set("minMemoryMb", 3000);
        apply(&mut c, &p, "maxMemoryMb", &json!(2048)).unwrap();
        assert_eq!(c.min_memory_mb(), 2048);
        apply(&mut c, &p, "windowSize", &json!({"width": 1920, "height": 100})).unwrap();
        assert_eq!(c.window_size(), None);
        apply(&mut c, &p, "visibleProfiles", &json!(["b", "zzz"])).unwrap();
        assert_eq!(c.list("visibleProfiles"), vec!["b"]);
        assert_eq!(c.selected_profile().as_deref(), Some("b"));
        apply(&mut c, &p, "visibleProfiles", &json!(["a", "b"])).unwrap();
        assert!(c.list("visibleProfiles").is_empty());
        assert!(apply(&mut c, &p, "visibleProfiles", &json!([])).is_err());
    }

    #[test]
    fn versions_compare() {
        assert!(compare("0.4.0", "0.3.106").is_gt());
        assert!(compare("0.4.0-pre.1", "0.4.0").is_lt());
        assert!(compare("v1.0", "1.0.0").is_eq());
    }
}
