use std::path::Path;

use rusqlite::Connection;

use super::*;
use crate::db::{self, Access};
use crate::store::STEPS;
use crate::wire::now_ms;

const DAY: u64 = 24 * 60 * 60 * 1000;

/// Everything in all tables.
pub fn dump(db: &Connection) -> Result<Vec<String>> {
    let tables: Vec<String> = db
        .prepare("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")?
        .query_map([], |row| row.get(0))?
        .collect::<rusqlite::Result<_>>()?;
    let mut out = vec![];
    for table in tables {
        let mut rows = db.prepare(&format!("SELECT * FROM \"{table}\""))?;
        let columns = rows.column_count();
        let mut rows = rows.query([])?;
        while let Some(row) = rows.next()? {
            let values: Vec<_> = (0..columns).map(|i| row.get::<_, rusqlite::types::Value>(i)).collect::<rusqlite::Result<_>>()?;
            out.push(format!("{table} {values:?}"));
        }
    }
    Ok(out)
}

pub fn open(path: &Path) -> Result<Connection> {
    db::open(path, &db_key(), Access::Exclusive, &STEPS)
}

#[test]
fn what_was_stored_is_there_again() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    let mut store = Store::create(&path, &db_key(), &ALICE).unwrap();
    let device = store.device().clone();
    let owner = Device::new([1; 16], DeviceKind::Game, device.public, 1);
    let list = DeviceList::first(ALICE, 1, identity(1).public(), 1, vec![owner]).unwrap();
    let packages = store.key_packages(3).unwrap();
    for package in &packages {
        assert!(!verify_key_package(package, &list, &[]).unwrap().last_resort);
    }
    assert!(packages[0] != packages[1] && packages[1] != packages[2]);
    let last = store.last_resort().unwrap();
    assert!(verify_key_package(&last, &list, &[]).unwrap().last_resort);
    drop(store);

    let mut store = Store::open(&path, &db_key(), &ALICE).unwrap();
    assert_eq!(*store.device(), device);
    assert_eq!(store.package_count().unwrap(), 3);
    assert_eq!(store.last_resort().unwrap(), last);
    for n in [0, 51, usize::MAX] {
        assert_eq!(store.key_packages(n), Err(Error::Invalid));
    }
    assert_eq!(store.key_packages(50).unwrap().len(), 50);
    assert_eq!(store.package_count().unwrap(), 53);
}

fn private_parts(path: &Path) -> i64 {
    open(path).unwrap().query_row("SELECT count(*) FROM openmls_key_packages", [], |row| row.get(0)).unwrap()
}

#[test]
fn packages_go_when_they_expire() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    let mut store = Store::create(&path, &db_key(), &ALICE).unwrap();
    store.key_packages(3).unwrap();
    drop(store);
    open(&path).unwrap().execute("UPDATE lumora_packages SET expires = ?1 WHERE rowid <= 2", [now_ms() as i64 - 1]).unwrap();
    let mut store = Store::open(&path, &db_key(), &ALICE).unwrap();
    assert_eq!(store.package_count(), Ok(1));
    assert_eq!(store.drop_expired(now_ms()), Ok(2));
    assert_eq!(store.package_count(), Ok(1));
    assert_eq!(store.drop_expired(u64::MAX), Err(Error::Invalid));
    drop(store);
    assert_eq!(private_parts(&path), 1);
}

#[test]
fn a_clock_far_ahead_deletes_nothing_the_server_still_has() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    let mut store = Store::create(&path, &db_key(), &ALICE).unwrap();
    let now = now_ms();
    store.key_packages(2).unwrap();
    store.last_resort().unwrap();
    assert_eq!(store.drop_expired(now + 29 * DAY), Ok(0));
    // wrong for a while, then right again
    assert_eq!(store.drop_expired(now + 100 * DAY), Ok(0));
    assert_eq!(store.drop_expired(now + 129 * DAY), Ok(0));
    assert_eq!(store.drop_expired(now), Ok(0));
    assert_eq!(store.package_count(), Ok(2));
    // really away for so long: 30 days later at the latest
    assert_eq!(store.drop_expired(now + 40 * DAY), Ok(0));
    assert_eq!(store.drop_expired(now + 69 * DAY), Ok(0));
    assert_eq!(store.drop_expired(now + 70 * DAY), Ok(3));
    drop(store);
    assert_eq!(private_parts(&path), 0);
}

/// Everyone who may have a package can read its times.
#[test]
fn packages_do_not_say_when_they_were_made() {
    use openmls::prelude::{tls_codec::DeserializeBytes, KeyPackageIn, ProtocolVersion};
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::create(&dir.path().join("game.db"), &db_key(), &ALICE).unwrap();
    let mut packages = store.key_packages(2).unwrap();
    packages.push(store.last_resort().unwrap());
    let crypto = openmls_rust_crypto::RustCrypto::default();
    let day = DAY / 1000;
    for bytes in packages {
        let package = KeyPackageIn::tls_deserialize_exact_bytes(&bytes).unwrap().validate(&crypto, ProtocolVersion::Mls10).unwrap();
        let (from, until) = (package.life_time().not_before(), package.life_time().not_after());
        assert_eq!((from % day, until % day, until - from), (0, 0, 31 * day));
    }
}

#[test]
fn a_new_emergency_package_every_week() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    let first = Store::create(&path, &db_key(), &ALICE).unwrap().last_resort().unwrap();
    let made = |days: i64| {
        let db = open(&path).unwrap();
        db.execute("UPDATE lumora_packages SET created = ?1", [now_ms() as i64 + days * DAY as i64]).unwrap();
        drop(db);
        Store::open(&path, &db_key(), &ALICE).unwrap().last_resort().unwrap()
    };
    assert_eq!(made(-6), first);
    let second = made(-7);
    assert_ne!(second, first);
    // the clock was wrong when it was made
    assert_ne!(made(1), second);
    // the older ones can still be used
    assert_eq!(private_parts(&path), 3);
}

#[test]
fn wrong_files_and_keys() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    let trust = dir.path().join("trust.db");
    let open = |path: &Path, key: &DbKey, account: &Account| Store::open(path, key, account).err();
    assert_eq!(open(&path, &db_key(), &ALICE), Some(Error::Io));
    assert_eq!(Trust::open(&trust, &db_key(), &ALICE).err(), Some(Error::Io));
    assert!(!path.exists() && !trust.exists());

    drop(Store::create(&path, &db_key(), &ALICE).unwrap());
    drop(Trust::create(&trust, &db_key(), &ALICE).unwrap());
    assert_eq!(Store::create(&path, &db_key(), &ALICE).err(), Some(Error::Invalid));
    assert_eq!(open(&path, &random_key().unwrap(), &ALICE), Some(Error::Corrupt));
    assert_eq!(open(&path, &db_key(), &BOB), Some(Error::Invalid));
    assert_eq!(Trust::open(&trust, &db_key(), &BOB).err(), Some(Error::Invalid));
    assert_eq!(open(&trust, &db_key(), &ALICE), Some(Error::Corrupt));
    assert_eq!(open(&path, &db_key(), &ALICE), None);

    for (name, content) in [("empty", &b""[..]), ("text", b"not a database"), ("plain", &[0; 8192])] {
        let path = dir.path().join(name);
        std::fs::write(&path, content).unwrap();
        assert!(open(&path, &db_key(), &ALICE).is_some(), "{name}");
        assert!(Trust::open(&path, &db_key(), &ALICE).is_err(), "{name}");
    }
}

#[test]
fn databases_of_a_newer_build_stay_closed() {
    let dir = tempfile::tempdir().unwrap();
    for (version, error) in [(STEPS.len() as i64 + 2, Error::Newer), (0, Error::Corrupt)] {
        let (path, trust) = (dir.path().join(format!("{version}.db")), dir.path().join(format!("trust{version}.db")));
        drop(Store::create(&path, &db_key(), &ALICE).unwrap());
        drop(Trust::create(&trust, &db_key(), &ALICE).unwrap());
        for path in [&path, &trust] {
            open(path).unwrap().pragma_update(None, "user_version", version).unwrap();
        }
        assert_eq!(Store::open(&path, &db_key(), &ALICE).err(), Some(error));
        assert_eq!(Trust::open(&trust, &db_key(), &ALICE).err(), Some(error));
    }
}

/// Every page has its own check: a changed byte is noticed or lies in a page that nobody reads.
#[test]
fn damaged_pages_are_noticed() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    Store::create(&path, &db_key(), &ALICE).unwrap().key_packages(5).unwrap();
    let good = std::fs::read(&path).unwrap();
    let content = dump(&open(&path).unwrap()).unwrap();
    let mut noticed = 0;
    for page in 0..good.len() / 4096 {
        let mut damaged = good.clone();
        damaged[page * 4096 + 1000] ^= 1;
        std::fs::write(&path, &damaged).unwrap();
        match open(&path).and_then(|db| dump(&db)) {
            Ok(read) => assert_eq!(read, content, "page {page}"),
            Err(error) => {
                assert_eq!(error, Error::Corrupt, "page {page}");
                noticed += 1;
            }
        }
    }
    assert!(noticed > 5, "{noticed} pages");
    // cut off
    std::fs::write(&path, &good[..good.len() / 2]).unwrap();
    assert_eq!(open(&path).and_then(|db| dump(&db)), Err(Error::Corrupt));
}

/// A full disk in the middle of an operation: it did not happen, and the next one works.
#[test]
fn a_full_disk_leaves_everything_as_it_was() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    drop(Store::create(&path, &db_key(), &ALICE).unwrap());
    let mut db = open(&path).unwrap();
    let before = dump(&db).unwrap();
    let pages: i64 = db.query_row("PRAGMA page_count", [], |row| row.get(0)).unwrap();
    db.query_row(&format!("PRAGMA max_page_count = {}", pages + 1), [], |_| Ok(())).unwrap();
    let tx = db::begin(&mut db).unwrap();
    let full = tx.execute("INSERT INTO lumora_packages (ref, created, expires) VALUES (zeroblob(100000), 1, 1)", []);
    assert_eq!(full.map_err(Error::from), Err(Error::Io));
    drop(tx);
    assert_eq!(dump(&db).unwrap(), before);
    drop(db);
    assert_eq!(Store::open(&path, &db_key(), &ALICE).unwrap().key_packages(1).unwrap().len(), 1);
}
