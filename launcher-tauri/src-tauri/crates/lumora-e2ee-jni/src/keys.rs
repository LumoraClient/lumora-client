//! The launcher writes the keys of the databases into the standard input of the game. This library reads them itself:
//! they are never in the memory of Java, on the command line, in the environment or in a log.

use std::fs::File;
use std::io::Read;
use std::mem::ManuallyDrop;

use lumora_e2ee::{Account, DbKey, Error};
use zeroize::Zeroizing;

const LENGTH: usize = 4 + 1 + 16 + 32 + 32;

pub struct Keys {
    pub account: Account,
    pub game: DbKey,
    pub trust: DbKey,
}

/// Exactly `"LE2K" · u8 1 · account · key of game.db · key of trust.db` and then the end.
pub fn read() -> Result<Keys, Error> {
    // one byte more, to see that nothing follows
    let mut all = Zeroizing::new([0u8; LENGTH + 1]);
    let mut n = 0;
    let mut input = input();
    while n < all.len() {
        match input.read(&mut all[n..]) {
            Ok(0) => break,
            Ok(read) => n += read,
            Err(error) if error.kind() == std::io::ErrorKind::Interrupted => {}
            Err(_) => return Err(Error::Unavailable),
        }
    }
    parse(&all[..n])
}

fn parse(bytes: &[u8]) -> Result<Keys, Error> {
    if bytes.len() != LENGTH || bytes[..5] != *b"LE2K\x01" {
        return Err(Error::Unavailable);
    }
    let mut keys = Keys { account: [0; 16], game: Zeroizing::new([0; 32]), trust: Zeroizing::new([0; 32]) };
    keys.account.copy_from_slice(&bytes[5..21]);
    keys.game.copy_from_slice(&bytes[21..53]);
    keys.trust.copy_from_slice(&bytes[53..]);
    Ok(keys)
}

/// The standard input without the buffer of `std::io::Stdin`, which would keep a copy of the keys. It is not ours, so it
/// is never closed here.
fn input() -> ManuallyDrop<File> {
    #[cfg(windows)]
    {
        use std::os::windows::io::{AsRawHandle, FromRawHandle};
        // SAFETY: the handle of this process; File is never dropped
        ManuallyDrop::new(unsafe { File::from_raw_handle(std::io::stdin().as_raw_handle()) })
    }
    #[cfg(unix)]
    {
        use std::os::fd::{AsRawFd, FromRawFd};
        // SAFETY: the standard input of this process; File is never dropped
        ManuallyDrop::new(unsafe { File::from_raw_fd(std::io::stdin().as_raw_fd()) })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::prelude::{Engine, BASE64_STANDARD};

    #[test]
    fn only_the_agreed_bytes_are_keys() {
        let all: serde_json::Value = serde_json::from_str(include_str!("../../../../../docs/social-e2ee/cases.json")).unwrap();
        let case = |name: &str| BASE64_STANDARD.decode(all["gameKeys"][name].as_str().unwrap()).unwrap();
        let bytes = case("stdin");
        let keys = parse(&bytes).ok().unwrap();
        let account: String = keys.account.iter().map(|byte| format!("{byte:02x}")).collect();
        assert_eq!(account, all["gameKeys"]["account"].as_str().unwrap());
        assert!(keys.game.as_slice() == case("game") && keys.trust.as_slice() == case("trust"));

        for n in 0..bytes.len() {
            assert_eq!(parse(&bytes[..n]).err(), Some(Error::Unavailable));
        }
        assert_eq!(parse(&[bytes.as_slice(), &[0]].concat()).err(), Some(Error::Unavailable));
        for i in 0..5 {
            let mut other = bytes.clone();
            other[i] ^= 1;
            assert_eq!(parse(&other).err(), Some(Error::Unavailable));
        }
    }
}
