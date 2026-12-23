//! Diagnose, Logs and Abstürze (stage 5), ported from the Java launcher's `diagnosticsPage`, `logsPage`, `SystemCheck`
//! and `CrashPage`: the system check, the live log (launcher log lines plus the masked game output, kept in memory
//! like the Java launcher's log area) and the commands of the crash page.

use std::collections::{HashSet, VecDeque};
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex};

use serde::Serialize;
use tauri::{AppHandle, State};
use tauri_plugin_dialog::DialogExt;

use crate::crash::{self, Diagnosis, Report, Target};
use crate::game::error::GameError;
use crate::i18n::t;
use crate::{AppState, UiError};

type CmdResult<T> = Result<T, UiError>;

// ------------------------------------------------------------------------------------------------ live log

const MAX_LINES: usize = 5000;

struct Buffer {
    /// Number of the first line in `lines`.
    first: u64,
    lines: VecDeque<String>,
}

static BUFFER: LazyLock<Mutex<Buffer>> = LazyLock::new(|| Mutex::new(Buffer { first: 0, lines: VecDeque::new() }));

/// Adds a line to the live log (launcher log lines are already formatted, game lines are already masked).
pub fn push_line(line: String) {
    let mut b = BUFFER.lock().unwrap_or_else(|e| e.into_inner());
    b.lines.push_back(line);
    while b.lines.len() > MAX_LINES {
        b.lines.pop_front();
        b.first += 1;
    }
}

/// Log target of the launcher log that feeds the live log.
pub fn log_target() -> tauri_plugin_log::Target {
    let dispatch = tauri_plugin_log::fern::Dispatch::new().chain(tauri_plugin_log::fern::Output::call(|record| push_line(record.args().to_string())));
    tauri_plugin_log::Target::new(tauri_plugin_log::TargetKind::Dispatch(dispatch))
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LogChunk {
    /// Pass back as `from` for the next lines.
    next: u64,
    lines: Vec<String>,
    /// The lines before `from` are gone (more than 5000 new lines): the view starts over.
    reset: bool,
    file: String,
}

/// The live log lines from number `from` on (0 = everything still kept).
#[tauri::command]
pub fn logs_since(state: State<'_, AppState>, from: u64) -> LogChunk {
    let b = BUFFER.lock().unwrap_or_else(|e| e.into_inner());
    let end = b.first + b.lines.len() as u64;
    let reset = from < b.first || from > end;
    let start = if reset { b.first } else { from };
    LogChunk {
        next: end,
        lines: b.lines.iter().skip((start - b.first) as usize).cloned().collect(),
        reset,
        file: launcher_log(&state).display().to_string(),
    }
}

/// The launcher's log file (logs/launcher-tauri.log of the launcher folder).
fn launcher_log(state: &AppState) -> PathBuf {
    state.paths.logs().join("launcher-tauri.log")
}

// ------------------------------------------------------------------------------------------------ system check

#[derive(Serialize, Clone)]
pub struct Item {
    name: String,
    /// ok, warn, fail
    status: &'static str,
    detail: String,
}

/// Environment checks: launcher, OS, memory, GPU, disk space, data folder (SystemCheck).
fn system_check(data_root: &Path) -> Vec<Item> {
    let item = |name: String, ok: bool, bad: &'static str, detail: String| Item { name, status: if ok { "ok" } else { bad }, detail };
    let mut items = vec![item("Launcher".into(), true, "ok", format!("Lumora Launcher {} (Tauri {})", crate::VERSION, tauri::VERSION))];
    let (os_name, bits64) = os_description();
    items.push(item(
        t("diag.os", &[]),
        bits64,
        "fail",
        if bits64 { os_name } else { format!("{os_name} - {}", t("diag.os.need64", &[])) },
    ));
    let ram = crate::settings::total_ram_mb();
    items.push(item(
        t("home.stat.ram", &[]),
        ram >= 6144,
        "warn",
        if ram < 6144 { format!("{ram} MB - {}", t("diag.ram.recommended", &[])) } else { format!("{ram} MB") },
    ));
    let gpus = gpu_names();
    items.push(item(t("diag.gpus", &[]), !gpus.is_empty(), "warn", if gpus.is_empty() { t("diag.unknown", &[]) } else { gpus.join("; ") }));
    let probe = if data_root.is_dir() { data_root.to_path_buf() } else { data_root.ancestors().last().unwrap_or(data_root).to_path_buf() };
    let (free, _) = crate::storage::disk_space(&probe);
    if free >= 0 {
        let free_mb = free / 1_048_576;
        let drive = probe.ancestors().last().unwrap_or(&probe).display().to_string();
        let mut detail = t("diag.disk.free", &[&free_mb.to_string(), &drive]);
        if free_mb <= 3000 {
            detail = format!("{detail} - {}", t("diag.disk.recommended", &[]));
        }
        items.push(item(t("diag.disk", &[]), free_mb > 3000, "warn", detail));
    } else {
        items.push(item(t("diag.disk", &[]), false, "warn", t("diag.unknown", &[])));
    }
    items.push(item(t("diag.data_dir", &[]), true, "ok", data_root.display().to_string()));
    items
}

fn render(items: &[Item]) -> String {
    items.iter().map(|i| format!("[{:<4}] {:<22} {}\n", i.status.to_uppercase(), i.name, i.detail)).collect()
}

/// "Windows 11 (Build 26100) x64" and whether the system is 64-bit.
fn os_description() -> (String, bool) {
    #[cfg(windows)]
    {
        let arch = std::env::var("PROCESSOR_ARCHITEW6432").or_else(|_| std::env::var("PROCESSOR_ARCHITECTURE")).unwrap_or_default();
        let bits64 = matches!(arch.to_uppercase().as_str(), "AMD64" | "ARM64" | "IA64");
        let build = registry_value(r"HKLM\SOFTWARE\Microsoft\Windows NT\CurrentVersion", "CurrentBuild").and_then(|b| b.parse::<u32>().ok());
        let display = registry_value(r"HKLM\SOFTWARE\Microsoft\Windows NT\CurrentVersion", "DisplayVersion");
        let name = match build {
            Some(b) if b >= 22000 => "Windows 11",
            Some(_) => "Windows 10",
            None => "Windows",
        };
        let mut s = name.to_string();
        if let Some(d) = display {
            s.push(' ');
            s.push_str(&d);
        }
        if let Some(b) = build {
            s.push_str(&format!(" (Build {b})"));
        }
        s.push(' ');
        s.push_str(&arch.to_lowercase());
        (s, bits64)
    }
    #[cfg(not(windows))]
    {
        let mut name = std::env::consts::OS.to_string();
        if cfg!(target_os = "macos") {
            let version = std::process::Command::new("/usr/bin/sw_vers").arg("-productVersion").output().map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string());
            name = format!("macOS {}", version.unwrap_or_default());
        }
        (format!("{} {}", name.trim(), std::env::consts::ARCH), cfg!(target_pointer_width = "64"))
    }
}

/// A REG_SZ value via reg.exe (no extra dependency, read-only).
#[cfg(windows)]
fn registry_value(key: &str, name: &str) -> Option<String> {
    let out = hidden(std::process::Command::new("reg").args(["query", key, "/v", name])).output().ok()?;
    let text = String::from_utf8_lossy(&out.stdout);
    text.lines().find_map(|l| {
        let mut parts = l.split_whitespace();
        (parts.next()? == name).then(|| parts.skip(1).collect::<Vec<_>>().join(" "))
    })
}

fn hidden(cmd: &mut std::process::Command) -> &mut std::process::Command {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000);
    }
    cmd
}

/// Graphics adapters with driver version (at most four, 15 s at most).
pub(crate) fn gpu_names() -> Vec<String> {
    let mut cmd = if cfg!(windows) {
        let mut c = std::process::Command::new("powershell.exe");
        c.args([
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            "Get-CimInstance Win32_VideoController | ForEach-Object { $_.Name + ' (driver ' + $_.DriverVersion + ')' }",
        ]);
        c
    } else if cfg!(target_os = "macos") {
        let mut c = std::process::Command::new("sh");
        c.args(["-c", "system_profiler SPDisplaysDataType | grep 'Chipset Model' | cut -d: -f2"]);
        c
    } else {
        let mut c = std::process::Command::new("sh");
        c.args(["-c", "command -v lspci >/dev/null && lspci | grep -Ei 'vga|3d|display' | cut -d: -f3-"]);
        c
    };
    let Ok(mut child) = hidden(&mut cmd).stdin(std::process::Stdio::null()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::null()).spawn()
    else {
        return Vec::new();
    };
    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(15);
    loop {
        match child.try_wait() {
            Ok(Some(_)) => break,
            Ok(None) if std::time::Instant::now() < deadline => std::thread::sleep(std::time::Duration::from_millis(100)),
            _ => {
                let _ = child.kill();
                let _ = child.wait();
                return Vec::new();
            }
        }
    }
    let mut out = String::new();
    if let Some(mut s) = child.stdout.take() {
        let _ = std::io::Read::read_to_string(&mut s, &mut out);
    }
    out.lines().map(str::trim).filter(|s| !s.is_empty()).take(4).map(str::to_string).collect()
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DiagnosticsInfo {
    items: Vec<Item>,
}

/// "Erneut prüfen" (runs off the UI thread: the GPU query takes a moment).
#[tauri::command]
pub async fn diagnostics_check(state: State<'_, AppState>) -> CmdResult<DiagnosticsInfo> {
    let (_, paths) = state.game.config();
    let root = paths.root().to_path_buf();
    let items = tauri::async_runtime::spawn_blocking(move || system_check(&root)).await.map_err(|e| GameError::tech(e.to_string()))?;
    Ok(DiagnosticsInfo { items })
}

/// Folder buttons of the diagnostics page: logs (launcher), game (selected instance), diagnostics (game diagnostics).
#[tauri::command]
pub fn diagnostics_open(state: State<'_, AppState>, which: String) -> CmdResult<()> {
    let dir = match which.as_str() {
        "logs" => state.paths.logs(),
        "game" => state.game.selected_game_dir()?,
        "diagnostics" => state.game.config().1.root().join("diagnostics"),
        _ => return Err(GameError::tech(format!("unknown folder {which}")).into()),
    };
    open_dir(&dir)
}

fn open_dir(dir: &Path) -> CmdResult<()> {
    std::fs::create_dir_all(dir).map_err(GameError::from)?;
    tauri_plugin_opener::open_path(dir, None::<&str>).map_err(|e| {
        log::warn!("Open folder failed: {e}");
        UiError { key: "error.open_folder".into(), args: Vec::new() }
    })
}

// ------------------------------------------------------------------------------------------------ crashes

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CrashInstance {
    key: String,
    name: String,
    minecraft_version: String,
}

/// The instances the crash page can filter by (each game folder once).
#[tauri::command]
pub fn crash_instances(state: State<'_, AppState>) -> Vec<CrashInstance> {
    let mut seen = HashSet::new();
    state
        .game
        .crash_targets()
        .into_iter()
        .filter(|t| seen.insert(t.game_dir.clone()))
        .map(|t| CrashInstance { key: t.key, name: t.name, minecraft_version: t.minecraft_version })
        .collect()
}

/// Crashes of one instance (`instance`) or of all, newest first (reads the mods: off the UI thread).
#[tauri::command]
pub async fn crashes_list(state: State<'_, AppState>, instance: Option<String>) -> CmdResult<Vec<Report>> {
    let targets: Vec<Target> = state.game.crash_targets().into_iter().filter(|t| instance.as_ref().is_none_or(|k| &t.key == k)).collect();
    tauri::async_runtime::spawn_blocking(move || crash::list(&targets)).await.map_err(|e| GameError::tech(e.to_string()).into())
}

/// The instance and the report file, checked: only `.txt` files directly in the instance's crash-reports folder.
fn locate(state: &AppState, instance: &str, file: &str) -> CmdResult<(Target, PathBuf)> {
    let target = state.game.crash_targets().into_iter().find(|t| t.key == instance).ok_or_else(|| GameError::new("instances.error.missing", &[&instance]))?;
    let dir = target.game_dir.join("crash-reports");
    let name = Path::new(file).file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    let path = crate::fsutil::resolve_inside(&dir, &name).map_err(GameError::from)?;
    if Path::new(file) != path || !name.ends_with(".txt") || !path.is_file() {
        return Err(GameError::tech(format!("not a crash report: {file}")).into());
    }
    Ok((target, path))
}

/// One report (the dialog right after a crash).
#[tauri::command]
pub async fn crash_load(state: State<'_, AppState>, instance: String, file: String) -> CmdResult<Report> {
    let (target, path) = locate(&state, &instance, &file)?;
    tauri::async_runtime::spawn_blocking(move || crash::load(&target, &path)).await.map_err(|e| GameError::tech(e.to_string()))?.map_err(|e| GameError::from(e).into())
}

/// The anonymized report text ("Bericht anzeigen", "Für Support kopieren").
#[tauri::command]
pub fn crash_text(state: State<'_, AppState>, instance: String, file: String) -> CmdResult<String> {
    let (_, path) = locate(&state, &instance, &file)?;
    crash::share_text(&path).map_err(|e| GameError::from(e).into())
}

/// "Datei öffnen": the report in the default text editor, else its folder.
#[tauri::command]
pub fn crash_open_file(state: State<'_, AppState>, instance: String, file: String) -> CmdResult<()> {
    let (_, path) = locate(&state, &instance, &file)?;
    if tauri_plugin_opener::open_path(&path, None::<&str>).is_err() {
        return open_dir(path.parent().unwrap_or(&path));
    }
    Ok(())
}

/// "Diagnosepaket …": asks where to save, then writes the anonymized zip. Returns the file, None when cancelled.
#[tauri::command]
pub async fn crash_zip(app: AppHandle, state: State<'_, AppState>, instance: String, file: String) -> CmdResult<Option<String>> {
    let (target, path) = locate(&state, &instance, &file)?;
    let name = format!("lumora-diagnose-{}.zip", crate::game::instances::slug(&target.name));
    let mut dialog = app.dialog().file().add_filter("ZIP", &["zip"]).set_file_name(&name);
    if let Some(home) = std::env::var_os("USERPROFILE").or_else(|| std::env::var_os("HOME")) {
        dialog = dialog.set_directory(home);
    }
    let Some(out) = dialog.blocking_save_file().and_then(|p| p.into_path().ok()) else { return Ok(None) };
    let (_, paths) = state.game.config();
    let log = launcher_log(&state);
    let root = paths.root().to_path_buf();
    let out2 = out.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let report = crash::load(&target, &path)?;
        crash::write_diagnostics_zip(&report, &target.game_dir, &log, &render(&system_check(&root)), &out2)
    })
    .await
    .map_err(|e| GameError::tech(e.to_string()))?
    .map_err(|e| UiError { key: "error.plain".into(), args: vec![e.to_string()] })?;
    Ok(Some(out.display().to_string()))
}

/// "Analysieren": the diagnosis of one report with the fix button.
#[tauri::command]
pub async fn crash_analyze(state: State<'_, AppState>, instance: String, file: String) -> CmdResult<Diagnosis> {
    let (target, path) = locate(&state, &instance, &file)?;
    let (config, _) = state.game.config();
    let ctx = crash::Context {
        minecraft_version: target.minecraft_version.clone(),
        max_memory_mb: config.max_memory_mb(),
        total_ram_mb: crate::settings::total_ram_mb(),
        graphics_backend: config.graphics_backend(),
    };
    tauri::async_runtime::spawn_blocking(move || -> std::io::Result<Diagnosis> {
        let report = crash::load(&target, &path)?;
        Ok(crash::analyze(&report, &target.game_dir, &ctx))
    })
    .await
    .map_err(|e| GameError::tech(e.to_string()))?
    .map_err(|e| GameError::from(e).into())
}

/// "Mod deaktivieren": renames the player's own mod to `.jar.disabled` (nothing is deleted). Only jars directly in
/// the instance's mods folder that are not part of Lumora.
#[tauri::command]
pub fn crash_disable_mod(state: State<'_, AppState>, instance: String, file: String) -> CmdResult<()> {
    let target = state.game.crash_targets().into_iter().find(|t| t.key == instance).ok_or_else(|| GameError::new("instances.error.missing", &[&instance]))?;
    let mods = target.game_dir.join("mods");
    let name = Path::new(&file).file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    let jar = crate::fsutil::resolve_inside(&mods, &name).map_err(GameError::from)?;
    if Path::new(&file) != jar || !name.ends_with(".jar") || !jar.is_file() || target.core_files.contains(&name) {
        return Err(GameError::tech(format!("not an own mod: {file}")).into());
    }
    let disabled = jar.with_file_name(format!("{name}.disabled"));
    std::fs::rename(&jar, &disabled).map_err(|e| UiError {
        key: "error.plain".into(),
        args: vec![format!("{}\n{}", e, t("crash.disable.still_running", &[]))],
    })?;
    log::info!("Disabled mod {name} of {instance} after a crash");
    Ok(())
}
