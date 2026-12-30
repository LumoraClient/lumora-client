//! A secret on the clipboard: kept out of its history, and taken away again after a short time.

use std::sync::Mutex;
use std::time::Duration;

use zeroize::Zeroizing;

const KEPT: Duration = Duration::from_secs(60);
/// Another program may have the clipboard open just now.
const AGAIN: Duration = Duration::from_secs(2);
const TRIES_AT_EXIT: usize = 5;

/// Only where nothing else gets it: macOS would pass it on to the other devices of the Apple account.
pub const KEEPS_SECRETS: bool = cfg!(windows);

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
        while !cleared(|n| n == mine) {
            std::thread::sleep(AGAIN);
        }
    });
    Ok(())
}

/// Before the launcher ends.
pub fn clear_secret() {
    for _ in 0..TRIES_AT_EXIT {
        if cleared(|_| true) {
            return;
        }
        std::thread::sleep(Duration::from_millis(100));
    }
    log::warn!("The clipboard could not be cleared");
}

/// False: not now, the secret may still be there.
fn cleared(wanted: impl Fn(u64) -> bool) -> bool {
    let mut copied = COPIED.lock().unwrap_or_else(|e| e.into_inner());
    if !wanted(copied.0) {
        return true;
    }
    let done = copied.1.as_ref().is_none_or(|secret| gone(secret, system::get(), system::clear));
    if done {
        copied.1 = None;
    }
    done
}

/// `now`: the text that is there, None when it is something else, an error when nobody can read it at the moment.
fn gone(secret: &str, now: std::io::Result<Option<Zeroizing<String>>>, clear: impl FnOnce() -> std::io::Result<()>) -> bool {
    match now {
        Ok(Some(now)) if *now == *secret => clear().is_ok(),
        // something else that was copied meanwhile stays
        Ok(_) => true,
        Err(_) => false,
    }
}

#[cfg(windows)]
mod system {
    use arboard::{Clipboard, Error, SetExtWindows};
    use zeroize::Zeroizing;

    pub fn set(text: &str) -> std::io::Result<()> {
        let mut clipboard = Clipboard::new().map_err(std::io::Error::other)?;
        let set = clipboard.set().exclude_from_history().exclude_from_cloud().exclude_from_monitoring();
        set.text(text).map_err(std::io::Error::other)
    }

    pub fn get() -> std::io::Result<Option<Zeroizing<String>>> {
        match Clipboard::new().and_then(|mut c| c.get_text()) {
            Ok(text) => Ok(Some(Zeroizing::new(text))),
            Err(Error::ContentNotAvailable | Error::ConversionFailure) => Ok(None),
            Err(e) => Err(std::io::Error::other(e)),
        }
    }

    pub fn clear() -> std::io::Result<()> {
        Clipboard::new().and_then(|mut c| c.clear()).map_err(std::io::Error::other)
    }
}

#[cfg(not(windows))]
mod system {
    use zeroize::Zeroizing;

    pub fn set(_: &str) -> std::io::Result<()> {
        Err(std::io::ErrorKind::Unsupported.into())
    }

    pub fn get() -> std::io::Result<Option<Zeroizing<String>>> {
        Ok(None)
    }

    pub fn clear() -> std::io::Result<()> {
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_busy_clipboard_is_tried_again() {
        let text = |s: &str| Ok(Some(Zeroizing::new(s.to_string())));
        let never = || -> std::io::Result<()> { panic!("something else is there") };
        let busy = || std::io::Error::other("busy");
        assert!(!gone("key", Err(busy()), never), "nobody knows what is there");
        assert!(!gone("key", text("key"), || Err(busy())));
        assert!(gone("key", text("key"), || Ok(())));
        assert!(gone("key", text("other"), never) && gone("key", Ok(None), never));
    }
}
