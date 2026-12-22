//! The launcher window and what surrounds it, as in the Java launcher's `Main`, `Tray` and `Autostart`: the window
//! is built at start with the interface language and the hardware acceleration from the settings, the Lumora icon
//! in the notification area ("Beim Schließen im Tray bleiben", starts with `--tray`), "Mit Windows starten" and the
//! action after a game start (Einstellungen › Spiel).

use std::sync::atomic::{AtomicBool, Ordering};

use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder};

use crate::game::config::Config;
use crate::i18n::t;
use crate::AppState;

const TRAY_ID: &str = "lumora";

/// Started by Windows (`--tray`): only the tray icon until the player opens the window.
static STARTED_IN_TRAY: AtomicBool = AtomicBool::new(false);

pub fn started_in_tray() -> bool {
    STARTED_IN_TRAY.load(Ordering::Relaxed)
}

/// Interface language of the settings: German unless English was chosen (as the Java launcher).
pub fn language(config: &Config) -> &'static str {
    if config.string("language").as_deref() == Some("en_us") {
        "en_us"
    } else {
        "de_de"
    }
}

/// Builds the main window (hidden after an autostart). The language goes into the page before its first script.
pub fn create_window(app: &AppHandle, config: &Config, tray: bool) -> tauri::Result<()> {
    STARTED_IN_TRAY.store(tray, Ordering::Relaxed);
    // WebView2's defaults (Tauri's) plus, when switched off in the settings, no GPU
    let mut args = String::from("--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection");
    if !config.bool_or("hardwareAcceleration", true) {
        args.push_str(" --disable-gpu");
    }
    WebviewWindowBuilder::new(app, "main", WebviewUrl::App("index.html".into()))
        .title("Lumora Client")
        .inner_size(1320.0, 840.0)
        .min_inner_size(1180.0, 720.0)
        .background_color(tauri::window::Color(7, 11, 20, 255))
        .visible(!tray)
        .additional_browser_args(&args)
        .initialization_script(format!("window.__LUMORA_LANG = {};", serde_json::Value::from(language(config))))
        .build()?;
    sync_tray(app);
    Ok(())
}

/// Brings the window back (from the tray or minimized).
pub fn show(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}

/// Whether closing the window only hides it.
fn stays_in_tray(app: &AppHandle) -> bool {
    app.state::<AppState>().game.config().0.bool_or("minimizeToTray", false) || started_in_tray()
}

/// The icon is also there while chat notifications are on, as in the Java launcher.
fn wants_tray(app: &AppHandle) -> bool {
    stays_in_tray(app) || app.state::<AppState>().game.config().0.bool_or("socialNotifications", true)
}

/// Whether the player looks at the launcher right now.
pub fn in_front(app: &AppHandle) -> bool {
    app.get_webview_window("main").is_some_and(|w| w.is_visible().unwrap_or(false) && w.is_focused().unwrap_or(false))
}

/// Shows or removes the tray icon to match the settings.
pub fn sync_tray(app: &AppHandle) {
    let want = wants_tray(app);
    let has = app.tray_by_id(TRAY_ID).is_some();
    if want && !has {
        if let Err(e) = build_tray(app) {
            log::warn!("Tray icon not available: {e}");
        }
    } else if !want && has {
        let _ = app.remove_tray_by_id(TRAY_ID);
    }
}

fn build_tray(app: &AppHandle) -> tauri::Result<()> {
    let open = MenuItem::with_id(app, "open", t("tray.open", &[]), true, None::<&str>)?;
    let quit = MenuItem::with_id(app, "quit", t("play.stop", &[]), true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&open, &PredefinedMenuItem::separator(app)?, &quit])?;
    let mut b = TrayIconBuilder::with_id(TRAY_ID).tooltip("Lumora Client").menu(&menu).show_menu_on_left_click(false);
    if let Some(icon) = app.default_window_icon() {
        b = b.icon(icon.clone());
    }
    b.on_menu_event(|app, e| match e.id().as_ref() {
        "open" => show(app),
        "quit" => request_quit(app),
        _ => {}
    })
    .on_tray_icon_event(|tray, e| {
        if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = e {
            show(tray.app_handle());
        }
    })
    .build(app)?;
    Ok(())
}

/// "Beenden": without a running game the launcher ends; with one the window asks first (`quit-requested`).
pub fn request_quit(app: &AppHandle) {
    if app.state::<AppState>().game.running().is_empty() {
        app.exit(0);
    } else {
        show(app);
        let _ = app.emit("quit-requested", ());
    }
}

/// Window close button: to the tray when that is switched on; else the launcher ends, after a question while a
/// game runs (`quit-requested`).
pub fn on_close_requested(app: &AppHandle, api: &tauri::CloseRequestApi) {
    static HINT: AtomicBool = AtomicBool::new(false);
    if stays_in_tray(app) && app.tray_by_id(TRAY_ID).is_some() {
        api.prevent_close();
        if let Some(w) = app.get_webview_window("main") {
            let _ = w.hide();
        }
        if !HINT.swap(true, Ordering::Relaxed) {
            crate::toast::show(app, &t("tray.still_running", &[]), &t("tray.still_running.text", &[]));
        }
    } else if !app.state::<AppState>().game.running().is_empty() {
        api.prevent_close();
        let _ = app.emit("quit-requested", ());
    }
}

/// Einstellungen › Spiel › "Aktion nach dem Start": keep the launcher, minimize it, or close it (the game keeps running).
pub fn after_launch(app: &AppHandle) {
    let (config, _) = app.state::<AppState>().game.config();
    match config.string("afterLaunch").as_deref() {
        Some("hide") => {
            if let Some(w) = app.get_webview_window("main") {
                let _ = w.minimize();
            }
        }
        Some("close") => app.exit(0),
        _ => {}
    }
}

// ---- autostart (HKCU Run key, only this user, no admin rights)

const RUN_KEY: &str = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Run";
const RUN_VALUE: &str = "LumoraLauncher";

/// The installed launcher EXE; None in development builds and on other systems.
fn autostart_exe() -> Option<std::path::PathBuf> {
    if cfg!(debug_assertions) || !cfg!(windows) {
        return None;
    }
    std::env::current_exe().ok().filter(|p| p.is_file())
}

pub(crate) fn reg(args: &[&str]) -> Option<(bool, String)> {
    let mut cmd = std::process::Command::new("reg");
    cmd.args(args);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000);
    }
    let out = cmd.output().ok()?;
    Some((out.status.success(), String::from_utf8_lossy(&out.stdout).into_owned()))
}

/// None when unsupported (not the installed EXE), else whether the Run value points to this EXE.
pub fn autostart_enabled() -> Option<bool> {
    let exe = autostart_exe()?;
    let on = reg(&["query", RUN_KEY, "/v", RUN_VALUE]).is_some_and(|(ok, out)| ok && out.contains(&exe.display().to_string()));
    Some(on)
}

/// Switches the Run value; true when the change worked.
pub fn set_autostart(on: bool) -> bool {
    let Some(exe) = autostart_exe() else { return false };
    let data = format!("\"{}\" --tray", exe.display());
    let result = if on {
        reg(&["add", RUN_KEY, "/v", RUN_VALUE, "/t", "REG_SZ", "/d", &data, "/f"])
    } else {
        reg(&["delete", RUN_KEY, "/v", RUN_VALUE, "/f"])
    };
    if result.as_ref().is_some_and(|r| r.0) {
        return true;
    }
    log::warn!("Autostart {} failed", if on { "on" } else { "off" });
    // switching off a value that is not there counts as done
    !on && autostart_enabled() == Some(false)
}

/// "Mit Windows starten" was switched on in the Java launcher: the entry starts this launcher from now on (else both
/// would want the same folder). Only the installed launcher does this, and only for the player's normal folder.
pub fn adopt_autostart() {
    if autostart_exe().is_none_or(|e| !e.with_file_name("uninstall.exe").is_file()) || std::env::var_os("LUMORA_HOME").is_some() {
        return;
    }
    std::thread::spawn(|| {
        let old = reg(&["query", RUN_KEY, "/v", RUN_VALUE]).is_some_and(|(ok, out)| ok && is_java_launcher(&out));
        if old && set_autostart(true) {
            log::info!("Autostart taken over from the Java launcher");
        }
    });
}

/// Whether a Run entry starts the Java launcher's EXE.
fn is_java_launcher(entry: &str) -> bool {
    entry.to_ascii_lowercase().contains(r"\lumoralauncher.exe")
}

#[cfg(test)]
mod tests {
    #[test]
    fn tells_the_java_launchers_autostart_apart() {
        assert!(super::is_java_launcher(r#"LumoraLauncher REG_SZ "C:\Users\x\AppData\Local\LumoraClient\portable\0123456789abcdef\LumoraLauncher\LumoraLauncher.exe" --tray"#));
        assert!(!super::is_java_launcher(r#"LumoraLauncher REG_SZ "C:\Users\x\AppData\Local\Lumora Launcher\lumora-launcher.exe" --tray"#));
    }
}
