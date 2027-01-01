//! Programs the launcher starts: Java, the game, the browser, the file manager.
//!
//! An AppImage sets variables that point the launcher to the libraries inside the image. A program of the system (or
//! the game with the player's graphics driver) must not load those, so what it starts gets the variables without them.
//! Everywhere else nothing is changed.

use std::ffi::OsStr;
#[cfg(target_os = "linux")]
use std::ffi::OsString;
use std::path::Path;

/// Takes the traces of the AppImage out of the environment of `cmd`. Variables set on it afterwards stay as they are.
pub fn clean(cmd: &mut std::process::Command) {
    #[cfg(target_os = "linux")]
    for (name, value) in changes() {
        match value {
            Some(v) => cmd.env(name, v),
            None => cmd.env_remove(name),
        };
    }
    #[cfg(not(target_os = "linux"))]
    let _ = cmd;
}

/// What has to change for a child, nothing outside an AppImage.
#[cfg(target_os = "linux")]
fn changes() -> Vec<(OsString, Option<OsString>)> {
    match std::env::var_os("APPDIR").filter(|d| Path::new(d).is_absolute()) {
        Some(dir) => without_image(&dir, std::env::vars_os()),
        None => Vec::new(),
    }
}

/// Variables that the AppImage sets or that name a place in it (`None`: remove). Of a list only those places go.
#[cfg(target_os = "linux")]
fn without_image(image: &OsStr, vars: impl Iterator<Item = (OsString, OsString)>) -> Vec<(OsString, Option<OsString>)> {
    use std::os::unix::ffi::{OsStrExt, OsStringExt};
    // the start script of the image chooses a theme for GTK, whatever the player has; the last one is from below
    const SET_BY_IMAGE: [&str; 6] = ["APPDIR", "APPIMAGE", "ARGV0", "OWD", "GTK_THEME", "WEBKIT_DISABLE_DMABUF_RENDERER"];
    vars.filter_map(|(name, value)| {
        if SET_BY_IMAGE.iter().any(|n| name == *n) {
            return Some((name, None));
        }
        let inside = |p: &[u8]| Path::new(OsStr::from_bytes(p)).starts_with(image);
        let parts: Vec<&[u8]> = value.as_bytes().split(|b| *b == b':').collect();
        if !parts.iter().any(|p| inside(p)) {
            return None;
        }
        let rest: Vec<&[u8]> = parts.into_iter().filter(|p| !p.is_empty() && !inside(p)).collect();
        let rest = (!rest.is_empty()).then(|| OsString::from_vec(rest.join(&b':')));
        Some((name, rest))
    })
    .collect()
}

/// Opens a page in the browser.
pub fn open_url(url: &str) -> Result<(), String> {
    if let Some(done) = open_outside_image(url.as_ref()) {
        return done;
    }
    tauri_plugin_opener::open_url(url, None::<&str>).map_err(|e| e.to_string())
}

/// Opens a folder in the file manager or a file in its program.
pub fn open_path(path: impl AsRef<Path>) -> Result<(), String> {
    let path = path.as_ref();
    if let Some(done) = open_outside_image(path.as_os_str()) {
        return done;
    }
    tauri_plugin_opener::open_path(path, None::<&str>).map_err(|e| e.to_string())
}

/// From an AppImage with the `xdg-open` of the system; `None` everywhere else.
#[cfg(target_os = "linux")]
fn open_outside_image(target: &OsStr) -> Option<Result<(), String>> {
    use std::process::Stdio;
    if changes().is_empty() {
        return None;
    }
    let mut cmd = std::process::Command::new("xdg-open");
    cmd.arg(target).stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
    clean(&mut cmd);
    Some(match cmd.spawn() {
        Ok(mut child) => {
            std::thread::spawn(move || child.wait());
            Ok(())
        }
        Err(e) => Err(format!("xdg-open: {e}")),
    })
}

#[cfg(not(target_os = "linux"))]
fn open_outside_image(_target: &OsStr) -> Option<Result<(), String>> {
    None
}

/// Before anything else, while there is only one thread: with the NVIDIA driver the window of WebKitGTK can stay empty
/// unless it draws the older way (https://v2.tauri.app/develop/debug/linux-graphics/). A value of the player counts.
pub fn prepare_window_system() {
    #[cfg(target_os = "linux")]
    {
        const NAME: &str = "WEBKIT_DISABLE_DMABUF_RENDERER";
        if std::env::var_os(NAME).is_none() && Path::new("/proc/driver/nvidia/version").exists() {
            std::env::set_var(NAME, "1");
        }
    }
}

#[cfg(all(test, target_os = "linux"))]
mod tests {
    use super::*;

    #[test]
    fn a_child_sees_nothing_of_the_image() {
        let vars = [
            ("APPDIR", "/tmp/.mount_Lumora"),
            ("GDK_BACKEND", "wayland"),
            ("GTK_THEME", "Adwaita:light"),
            ("GTK_PATH", "/tmp/.mount_Lumora//usr/lib/gtk-3.0"),
            ("LD_LIBRARY_PATH", "/tmp/.mount_Lumora/usr/lib:/opt/own/lib:"),
            ("XDG_DATA_DIRS", "/tmp/.mount_Lumora/usr/share:/usr/local/share:/usr/share"),
            ("PATH", "/usr/bin:/bin"),
            ("OTHER", "/tmp/.mount_LumoraX/usr"),
        ];
        let changed = without_image(OsStr::new("/tmp/.mount_Lumora"), vars.iter().map(|(n, v)| (n.into(), v.into())));
        let expected: Vec<(OsString, Option<OsString>)> = vec![
            ("APPDIR".into(), None),
            ("GTK_THEME".into(), None),
            ("GTK_PATH".into(), None),
            ("LD_LIBRARY_PATH".into(), Some("/opt/own/lib".into())),
            ("XDG_DATA_DIRS".into(), Some("/usr/local/share:/usr/share".into())),
        ];
        assert_eq!(changed, expected);
    }
}
