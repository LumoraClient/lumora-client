//! Windows notifications (chat messages, requests, "Lumora läuft weiter"), as the tray balloons of the Java launcher;
//! a click brings the window back. Unpackaged programs need a registered application id for them: name and icon under
//! `HKCU\Software\Classes\AppUserModelId` (this user only), written before the first notification.
//!
//! macOS: through the system's `osascript`, so they appear under its name and a click does not open the launcher.

use tauri::AppHandle;

pub fn show(app: &AppHandle, title: &str, text: &str) {
    show_with(app, title, text, "soft");
}

/// `sound`: one of [`crate::social::SOUNDS`]; they are sounds of the system, so its volume and settings count.
#[cfg(windows)]
pub fn show_with(app: &AppHandle, title: &str, text: &str, sound: &str) {
    if let Err(e) = windows_toast::show(app, title, text, sound) {
        log::warn!("Notification not shown: {e}");
    }
}

#[cfg(target_os = "macos")]
const SCRIPT: &str = "on run argv\nset s to item -1 of argv\nif s is \"\" then\ndisplay notification (item -2 of argv) with title (item -3 of argv)\nelse\ndisplay notification (item -2 of argv) with title (item -3 of argv) sound name s\nend if\nend run";

#[cfg(target_os = "macos")]
pub fn show_with(_app: &AppHandle, title: &str, text: &str, sound: &str) {
    let (title, text) = (title.to_string(), text.to_string());
    let sound = match sound {
        "none" => "",
        "bright" => "Glass",
        "short" => "Tink",
        _ => "Ping",
    };
    std::thread::spawn(move || match crate::shell::osascript(SCRIPT, &[&title, &text, sound]) {
        Ok(o) if o.status.success() => {}
        Ok(o) => log::warn!("Notification not shown: {}", String::from_utf8_lossy(&o.stderr).trim()),
        Err(e) => log::warn!("Notification not shown: {e}"),
    });
}

#[cfg(not(any(windows, target_os = "macos")))]
pub fn show_with(_app: &AppHandle, _title: &str, _text: &str, _sound: &str) {}

/// The notification's XML; the texts come from other players, so they are escaped.
#[cfg_attr(not(windows), allow(dead_code))]
fn xml(title: &str, text: &str, sound: &str) -> String {
    let (title, text) = (crate::i18n::html(title), crate::i18n::html(text));
    let audio = match sound {
        "none" => "silent=\"true\"",
        "bright" => "src=\"ms-winsoundevent:Notification.Reminder\"",
        "short" => "src=\"ms-winsoundevent:Notification.IM\"",
        _ => "src=\"ms-winsoundevent:Notification.Default\"",
    };
    format!("<toast><visual><binding template=\"ToastGeneric\"><text>{title}</text><text>{text}</text></binding></visual><audio {audio}/></toast>")
}

#[cfg(windows)]
mod windows_toast {
    use std::collections::VecDeque;
    use std::sync::{Mutex, OnceLock};

    use tauri::{AppHandle, Manager};
    use windows::core::HSTRING;
    use windows::Data::Xml::Dom::XmlDocument;
    use windows::Foundation::TypedEventHandler;
    use windows::UI::Notifications::{ToastNotification, ToastNotificationManager};

    const ICON: &[u8] = include_bytes!("../icons/128x128.png");

    /// The app id of the installer's shortcuts; development builds have their own.
    const APP_ID: &str = if cfg!(debug_assertions) { "dev.lumora.launcher.dev" } else { "dev.lumora.launcher" };

    fn register(app: &AppHandle) {
        static ONCE: OnceLock<()> = OnceLock::new();
        ONCE.get_or_init(|| {
            let key = format!(r"HKCU\Software\Classes\AppUserModelId\{APP_ID}");
            crate::shell::reg(&["add", &key, "/v", "DisplayName", "/t", "REG_SZ", "/d", "Lumora Client", "/f"]);
            let icon = app.state::<crate::AppState>().paths.root().join("cache").join("notification.png");
            if icon.is_file() || crate::fsutil::write_atomically(&icon, ICON).is_ok() {
                crate::shell::reg(&["add", &key, "/v", "IconUri", "/t", "REG_SZ", "/d", &icon.display().to_string(), "/f"]);
            }
        });
    }

    pub fn show(app: &AppHandle, title: &str, text: &str, sound: &str) -> windows::core::Result<()> {
        // the click handler lives as long as its notification: the newest ones are kept
        static SHOWN: Mutex<VecDeque<ToastNotification>> = Mutex::new(VecDeque::new());
        register(app);
        let doc = XmlDocument::new()?;
        doc.LoadXml(&HSTRING::from(super::xml(title, text, sound)))?;
        let toast = ToastNotification::CreateToastNotification(&doc)?;
        let handle = app.clone();
        toast.Activated(&TypedEventHandler::new(move |_, _| {
            crate::shell::show(&handle);
            Ok(())
        }))?;
        ToastNotificationManager::CreateToastNotifierWithId(&HSTRING::from(APP_ID))?.Show(&toast)?;
        let mut shown = SHOWN.lock().unwrap_or_else(|e| e.into_inner());
        shown.push_back(toast);
        if shown.len() > 10 {
            shown.pop_front();
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn texts_cannot_change_the_notification() {
        let x = super::xml("Alex", "</text><image src=\"https://x\"/>", "none");
        assert!(x.contains("&lt;image") && !x.contains("<image") && x.contains("<audio silent=\"true\"/>"));
    }

    #[cfg(target_os = "macos")]
    #[test]
    fn the_script_compiles() {
        let d = tempfile::tempdir().unwrap();
        let out = std::process::Command::new("/usr/bin/osacompile").arg("-o").arg(d.path().join("x.scpt")).args(["-e", super::SCRIPT]).output().unwrap();
        assert!(out.status.success(), "{}", String::from_utf8_lossy(&out.stderr));
    }
}
