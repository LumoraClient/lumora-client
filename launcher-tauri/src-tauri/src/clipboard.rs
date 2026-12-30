//! A secret on the clipboard: kept out of its history, and taken away again after a short time.

use std::sync::Mutex;
use std::time::Duration;

use zeroize::Zeroizing;

const KEPT: Duration = Duration::from_secs(60);

/// What was put there last; the number tells an older timer that it is not meant any more.
static COPIED: Mutex<(u64, Option<Zeroizing<String>>)> = Mutex::new((0, None));

pub fn copy_secret(text: Zeroizing<String>) -> std::io::Result<()> {
    let mut copied = COPIED.lock().unwrap_or_else(|e| e.into_inner());
    system::set(&text)?;
    copied.0 += 1;
    copied.1 = Some(text);
    let mine = copied.0;
    std::thread::spawn(move || {
        std::thread::sleep(KEPT);
        clear_if(|n| n == mine);
    });
    Ok(())
}

/// Before the launcher ends.
pub fn clear_secret() {
    clear_if(|_| true);
}

fn clear_if(wanted: impl Fn(u64) -> bool) {
    let mut copied = COPIED.lock().unwrap_or_else(|e| e.into_inner());
    if !wanted(copied.0) {
        return;
    }
    if let Some(secret) = copied.1.take() {
        // something else that was copied meanwhile stays
        if system::get().is_some_and(|now| *now == *secret) {
            system::clear();
        }
    }
}

#[cfg(any(windows, target_os = "macos"))]
mod system {
    #[cfg(target_os = "macos")]
    use arboard::SetExtApple;
    #[cfg(windows)]
    use arboard::SetExtWindows;
    use arboard::Clipboard;
    use zeroize::Zeroizing;

    pub fn set(text: &str) -> std::io::Result<()> {
        let mut clipboard = Clipboard::new().map_err(std::io::Error::other)?;
        let set = clipboard.set().exclude_from_history();
        #[cfg(windows)]
        let set = set.exclude_from_cloud().exclude_from_monitoring();
        set.text(text).map_err(std::io::Error::other)
    }

    pub fn get() -> Option<Zeroizing<String>> {
        Clipboard::new().ok()?.get_text().ok().map(Zeroizing::new)
    }

    pub fn clear() {
        if let Err(e) = Clipboard::new().and_then(|mut c| c.clear()) {
            log::warn!("The clipboard could not be cleared: {e}");
        }
    }
}

/// There are no keys to copy on other systems.
#[cfg(not(any(windows, target_os = "macos")))]
mod system {
    use zeroize::Zeroizing;

    pub fn set(_: &str) -> std::io::Result<()> {
        Err(std::io::ErrorKind::Unsupported.into())
    }

    pub fn get() -> Option<Zeroizing<String>> {
        None
    }

    pub fn clear() {}
}
