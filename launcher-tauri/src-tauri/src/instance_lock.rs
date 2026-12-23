//! One launcher per Lumora folder, shared with the Java launcher's `SingleInstance`: the running one holds
//! `launcher.lock` and listens on a loopback port that `launcher.port` names together with a random token. A second
//! start asks it to show its window and ends. Both launchers write the same settings, so they must not run together.

use std::fs::{File, OpenOptions};
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

const LOCK_FILE: &str = "launcher.lock";
const PORT_FILE: &str = "launcher.port";
const MAX_LINE: u64 = 200;
/// Only this launcher knows these requests; the Java launcher answers "NO".
const SHOW: &str = "TAURI_SHOW";
const PING: &str = "TAURI_PING";
/// What the Java launcher sends.
const JAVA_SHOW: &str = "SHOW";
const JAVA_PING: &str = "PING";

pub struct InstanceLock {
    /// Held until the process ends.
    _lock: File,
    listener: TcpListener,
    token: String,
    port_file: PathBuf,
}

/// What a second start found.
#[derive(Debug, PartialEq)]
pub enum Other {
    /// This launcher runs already and has been told.
    Told,
    /// The Java launcher holds the folder.
    Java,
    Unresponsive,
}

fn try_lock(dir: &Path) -> std::io::Result<Option<File>> {
    std::fs::create_dir_all(dir)?;
    let f = OpenOptions::new().create(true).truncate(false).write(true).open(dir.join(LOCK_FILE))?;
    match f.try_lock() {
        Ok(()) => Ok(Some(f)),
        Err(std::fs::TryLockError::WouldBlock) => Ok(None),
        Err(std::fs::TryLockError::Error(e)) => Err(e),
    }
}

/// Takes the lock of `dir`; None while another launcher holds it.
pub fn claim(dir: &Path) -> std::io::Result<Option<InstanceLock>> {
    let Some(lock) = try_lock(dir)? else { return Ok(None) };
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0))?;
    let token = hex::encode(rand::random::<[u8; 16]>());
    let port_file = dir.join(PORT_FILE);
    crate::fsutil::write_atomically(&port_file, format!("{} {token}", listener.local_addr()?.port()).as_bytes())?;
    Ok(Some(InstanceLock { _lock: lock, listener, token, port_file }))
}

impl InstanceLock {
    /// Answers later starts on a background thread; `show` brings the window to the front.
    pub fn serve(self, show: impl Fn() + Send + 'static) {
        // the lock lives as long as the process; the port file goes at the end (`release`)
        let port_file = self.port_file.clone();
        *RELEASE.get_or_init(Default::default).lock().unwrap_or_else(|e| e.into_inner()) = Some((port_file, self.token.clone()));
        std::thread::Builder::new()
            .name("single instance".into())
            .spawn(move || {
                // the whole value, not only the fields used here: the lock must stay with this thread
                let me = self;
                for s in me.listener.incoming().flatten() {
                    if answer(s, &me.token).unwrap_or(false) {
                        show();
                    }
                }
            })
            .ok();
    }
}

static RELEASE: OnceLock<Mutex<Option<(PathBuf, String)>>> = OnceLock::new();

/// Removes the port file at the end of the launcher.
pub fn release() {
    let Some((file, token)) = RELEASE.get().and_then(|r| r.lock().unwrap_or_else(|e| e.into_inner()).take()) else { return };
    if std::fs::read_to_string(&file).is_ok_and(|s| s.ends_with(&token)) {
        let _ = std::fs::remove_file(file);
    }
}

fn read_line(s: &TcpStream) -> std::io::Result<String> {
    let mut line = String::new();
    BufReader::new(s.take(MAX_LINE)).read_line(&mut line)?;
    Ok(line.trim().to_string())
}

/// One request; true when the window is to be shown.
fn answer(mut s: TcpStream, token: &str) -> std::io::Result<bool> {
    s.set_read_timeout(Some(Duration::from_secs(2)))?;
    let line = read_line(&s)?;
    let request = line.split_once(' ').filter(|(t, _)| *t == token).map(|(_, r)| r);
    let known = matches!(request, Some(SHOW | PING | JAVA_SHOW | JAVA_PING));
    s.write_all(if known { b"OK\n" } else { b"NO\n" })?;
    Ok(matches!(request, Some(SHOW | JAVA_SHOW)))
}

/// The answer of the launcher that holds `dir`, if there is one.
fn send(dir: &Path, request: &str) -> Option<String> {
    let file = dir.join(PORT_FILE);
    if std::fs::metadata(&file).ok()?.len() > MAX_LINE {
        return None;
    }
    let text = std::fs::read_to_string(&file).ok()?;
    let (port, token) = text.trim().split_once(' ')?;
    let addr = SocketAddr::from((Ipv4Addr::LOCALHOST, port.parse().ok()?));
    let mut s = TcpStream::connect_timeout(&addr, Duration::from_secs(1)).ok()?;
    s.set_read_timeout(Some(Duration::from_secs(3))).ok()?;
    s.write_all(format!("{token} {request}\n").as_bytes()).ok()?;
    read_line(&s).ok()
}

/// Asks the launcher that holds `dir` to show its window (`show`) or only whether it is there. Retries until `wait` is
/// over, it may just be starting. None when the folder became free in the meantime.
pub fn signal(dir: &Path, show: bool, wait: Duration) -> Option<Other> {
    let end = Instant::now() + wait;
    loop {
        match send(dir, if show { SHOW } else { PING }).as_deref() {
            Some("OK") => return Some(Other::Told),
            Some("NO") if send(dir, JAVA_PING).as_deref() == Some("OK") => return Some(Other::Java),
            _ => {}
        }
        if matches!(try_lock(dir), Ok(Some(_))) {
            return None;
        }
        if Instant::now() >= end {
            return Some(Other::Unresponsive);
        }
        std::thread::sleep(Duration::from_millis(200));
    }
}

/// Before the window exists: takes the folder, or tells the running launcher and ends this start (`Err`). `Ok(None)`:
/// the lock could not be used, or the player wants another launcher next to one that does not answer.
pub fn start(dir: &Path, tray: bool) -> Result<Option<InstanceLock>, ()> {
    loop {
        match claim(dir) {
            Ok(Some(l)) => return Ok(Some(l)),
            Ok(None) => {}
            Err(e) => {
                log::warn!("Single instance check failed: {e}");
                return Ok(None);
            }
        }
        allow_foreground();
        match signal(dir, !tray, Duration::from_secs(10)) {
            None => {}
            Some(Other::Told) => return Err(()),
            // started by Windows: the launcher that is there stays
            Some(_) if tray => return Err(()),
            Some(Other::Java) => {
                if !ask(&crate::i18n::t("main.old_launcher", &[]), true) {
                    return Err(());
                }
            }
            Some(Other::Unresponsive) => {
                return if ask(&crate::i18n::t("main.unresponsive", &[]), false) { Ok(None) } else { Err(()) };
            }
        }
    }
}

/// Lets the running launcher come to the front (Windows only allows that to the program the player just started).
fn allow_foreground() {
    #[cfg(windows)]
    {
        use windows::Win32::UI::WindowsAndMessaging::{AllowSetForegroundWindow, ASFW_ANY};
        // SAFETY: plain call without pointers
        let _ = unsafe { AllowSetForegroundWindow(ASFW_ANY) };
    }
}

/// A plain system question (there is no window yet): retry/cancel or yes/no.
#[cfg(windows)]
fn ask(text: &str, retry: bool) -> bool {
    use windows::core::HSTRING;
    use windows::Win32::UI::WindowsAndMessaging::{MessageBoxW, IDRETRY, IDYES, MB_ICONWARNING, MB_RETRYCANCEL, MB_SETFOREGROUND, MB_YESNO};
    let buttons = if retry { MB_RETRYCANCEL } else { MB_YESNO };
    // SAFETY: both strings live for the call
    let r = unsafe { MessageBoxW(None, &HSTRING::from(text), &HSTRING::from("Lumora Client"), buttons | MB_ICONWARNING | MB_SETFOREGROUND) };
    r == IDRETRY || r == IDYES
}

#[cfg(target_os = "macos")]
const DIALOG: &str = "on run argv
try
activate
end try
display dialog (item -3 of argv) with title \"Lumora Client\" buttons {item -2 of argv, item -1 of argv} default button 2 cancel button 1 with icon caution
end run";

/// As on Windows; the cancel button ends the script with an error, so does a dialog that cannot be shown.
#[cfg(target_os = "macos")]
fn ask(text: &str, retry: bool) -> bool {
    let (no, yes) = if retry { ("common.cancel", "common.retry") } else { ("common.no", "common.yes") };
    let (no, yes) = (crate::i18n::t(no, &[]), crate::i18n::t(yes, &[]));
    crate::shell::osascript(DIALOG, &[text, &no, &yes]).is_ok_and(|o| o.status.success())
}

#[cfg(not(any(windows, target_os = "macos")))]
fn ask(_text: &str, _retry: bool) -> bool {
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc;

    #[test]
    fn a_second_start_shows_the_first() {
        let d = tempfile::tempdir().unwrap();
        let (tx, rx) = mpsc::channel();
        claim(d.path()).unwrap().unwrap().serve(move || tx.send(()).unwrap());
        assert!(claim(d.path()).unwrap().is_none());
        assert_eq!(signal(d.path(), false, Duration::ZERO), Some(Other::Told));
        assert!(rx.recv_timeout(Duration::from_millis(100)).is_err());
        assert_eq!(signal(d.path(), true, Duration::ZERO), Some(Other::Told));
        assert!(rx.recv_timeout(Duration::from_secs(5)).is_ok());
        // the Java launcher's request works too, one without the token does not
        assert_eq!(send(d.path(), "SHOW").as_deref(), Some("OK"));
        let port = std::fs::read_to_string(d.path().join(PORT_FILE)).unwrap();
        std::fs::write(d.path().join(PORT_FILE), format!("{} {}", port.split_once(' ').unwrap().0, "0".repeat(32))).unwrap();
        assert_eq!(send(d.path(), "SHOW").as_deref(), Some("NO"));
    }

    /// The Java launcher: knows SHOW and PING only.
    #[test]
    fn recognizes_the_java_launcher() {
        let d = tempfile::tempdir().unwrap();
        let _held = try_lock(d.path()).unwrap().unwrap();
        let l = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        std::fs::write(d.path().join(PORT_FILE), format!("{} abc", l.local_addr().unwrap().port())).unwrap();
        std::thread::spawn(move || {
            for mut s in l.incoming().flatten() {
                let line = read_line(&s).unwrap();
                s.write_all(if line == "abc PING" { b"OK\n" } else { b"NO\n" }).unwrap();
            }
        });
        assert_eq!(signal(d.path(), true, Duration::ZERO), Some(Other::Java));
    }

    #[cfg(target_os = "macos")]
    #[test]
    fn the_dialog_script_compiles() {
        let d = tempfile::tempdir().unwrap();
        let out = std::process::Command::new("/usr/bin/osacompile").arg("-o").arg(d.path().join("x.scpt")).args(["-e", DIALOG]).output().unwrap();
        assert!(out.status.success(), "{}", String::from_utf8_lossy(&out.stderr));
    }

    #[test]
    fn a_free_folder_and_a_silent_launcher() {
        let d = tempfile::tempdir().unwrap();
        assert_eq!(signal(d.path(), true, Duration::ZERO), None);
        let _held = try_lock(d.path()).unwrap().unwrap();
        assert_eq!(signal(d.path(), true, Duration::ZERO), Some(Other::Unresponsive));
    }
}
