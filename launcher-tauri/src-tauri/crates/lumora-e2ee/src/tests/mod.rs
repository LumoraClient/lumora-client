mod cases;
#[cfg(feature = "cipher")]
mod chat;
mod content;
#[cfg(feature = "cipher")]
mod commands;
#[cfg(feature = "cipher")]
mod courier;
#[cfg(feature = "cipher")]
mod crash;
mod files;
#[cfg(feature = "cipher")]
mod groups;
#[cfg(feature = "cipher")]
mod leftovers;
mod packages;
mod parsers;
mod roster;
#[cfg(feature = "cipher")]
mod storage;
#[cfg(feature = "cipher")]
mod trust;

use crate::*;

const ALICE: Account = [0xa1; 16];
const BOB: Account = [0xb0; 16];

/// Always the same one, also in another process.
fn identity(n: u8) -> Identity {
    Identity::from_seed(&Zeroizing::new([n; 32]))
}

fn db_key() -> DbKey {
    Zeroizing::new([0x5e; 32])
}

/// A list with one device for each of `devices`, all on their own PC.
fn data(account: Account, by: &Identity, generation: u32, number: u64, devices: &[u8]) -> IdentityData {
    let devices = devices.iter().map(|n| Device::new([*n; 16], DeviceKind::Launcher, identity(*n).public(), 1)).collect();
    let mut list = DeviceList::first(account, generation, by.public(), 1, devices).unwrap();
    list.number = number;
    IdentityData { sig: by.sign_list(&list).unwrap(), list: list.bytes(), blocked: vec![] }
}

/// What the server gives back with a message.
#[cfg(feature = "cipher")]
fn proof(sealed: &Sealed) -> Option<Proof> {
    [sealed.commitment, [0x5a; 32]].concat().try_into().ok()
}

#[test]
fn without_sqlcipher_nothing_is_written() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    let store = Store::create(&path, &db_key(), &ALICE);
    assert!(check::known_answers());
    if cfg!(feature = "cipher") {
        assert!(self_test());
        assert!(store.is_ok());
        assert!(!std::fs::read(&path).unwrap().starts_with(b"SQLite format 3"));
        #[cfg(feature = "cipher")]
        {
            drop(store);
            let wiped = storage::open(&path).unwrap().query_row("PRAGMA cipher_memory_security", [], |row| row.get::<_, String>(0));
            assert_eq!(wiped.unwrap(), "1");
        }
    } else {
        assert!(!self_test());
        assert_eq!(store.err(), Some(Error::Unavailable));
        assert_eq!(Trust::create(&path, &db_key(), &ALICE).err(), Some(Error::Unavailable));
        assert_eq!(std::fs::read_dir(dir.path()).unwrap().count(), 0);
    }
}
