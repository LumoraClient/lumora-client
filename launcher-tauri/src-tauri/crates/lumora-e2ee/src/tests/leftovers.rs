//! Private keys that are not needed any more must not be in the database, not even in pages it does not use.

use std::collections::BTreeSet;
use std::path::Path;

use openmls::prelude::*;
use openmls_rust_crypto::RustCrypto;
use openmls_sqlite_storage::SqliteStorageProvider;
use rusqlite::types::Value;
use rusqlite::Connection;
use serde_json::Value as Json;

use super::chat::World;
use super::storage::open;
use super::{db_key, ALICE, BOB};
use crate::package::{credential, SUITE};
use crate::store::{capabilities, signer, Provider};
use crate::wire::now_ms;
use crate::{db, Content, DeviceInfo, Store};

/// Every private key in the tables, in the form OpenMLS writes it: `1,2,3…`
fn private_keys(db: &Connection) -> BTreeSet<String> {
    fn collect(json: &Json, private: bool, out: &mut BTreeSet<String>) {
        match json {
            Json::Object(fields) => fields.iter().for_each(|(name, value)| collect(value, private || name.contains("private"), out)),
            Json::Array(items) if private && items.len() == 32 && items.iter().all(Json::is_u64) => {
                out.insert(items.iter().map(Json::to_string).collect::<Vec<_>>().join(","));
            }
            Json::Array(items) => items.iter().for_each(|item| collect(item, private, out)),
            _ => {}
        }
    }
    let mut out = BTreeSet::new();
    for (table, column) in [
        ("openmls_key_packages", "key_package"),
        ("openmls_encryption_keys", "key_pair"),
        ("openmls_epoch_keys_pairs", "key_pairs"),
        ("openmls_group_data", "group_data"),
    ] {
        let mut rows = db.prepare(&format!("SELECT {column} FROM {table}")).unwrap();
        for value in rows.query_map([], |row| row.get::<_, Value>(0)).unwrap() {
            let Value::Blob(bytes) = value.unwrap() else { panic!("not a blob") };
            collect(&serde_json::from_slice(&bytes).unwrap(), false, &mut out);
        }
    }
    out
}

/// All pages as SQLite sees them, without encryption.
fn assert_gone(db: &mut Connection, gone: &BTreeSet<String>) {
    let image = db.serialize("main").unwrap();
    assert!(image.starts_with(b"SQLite format 3\0"), "not decrypted");
    let contains = |needle: &[u8]| image.windows(needle.len()).any(|part| part == needle);
    for key in gone {
        // half of it is enough: a page may begin in the middle
        let numbers: Vec<&str> = key.split(',').collect();
        for half in numbers.chunks(16) {
            assert!(!contains(half.join(",").as_bytes()), "a private key is still there");
            let raw: Vec<u8> = half.iter().map(|n| n.parse().unwrap()).collect();
            assert!(!contains(&raw), "a private key is still there");
        }
    }
}

#[test]
fn expired_packages_leave_nothing() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    let mut store = Store::create(&path, &db_key(), &ALICE).unwrap();
    store.key_packages(20).unwrap();
    store.last_resort().unwrap();
    drop(store);
    let mut db = open(&path).unwrap();
    let keys = private_keys(&db);
    assert_eq!(keys.len(), 2 * 21);
    // the search itself works
    let image = db.serialize("main").unwrap();
    let one = keys.first().unwrap().split(',').take(8).collect::<Vec<_>>().join(",");
    assert!(image.windows(one.len()).any(|part| part == one.as_bytes()));
    drop(image);
    drop(db);

    let mut store = Store::open(&path, &db_key(), &ALICE).unwrap();
    // all at once: they stay for a while first
    assert_eq!(store.drop_expired(now_ms() + 40 * 24 * 60 * 60 * 1000), Ok(0));
    assert_eq!(store.drop_expired(now_ms() + 71 * 24 * 60 * 60 * 1000), Ok(21));
    drop(store);
    let mut db = open(&path).unwrap();
    assert!(private_keys(&db).is_empty());
    assert_gone(&mut db, &keys);
}

fn step<T>(db: &mut Connection, run: impl FnOnce(&Provider) -> T) -> T {
    let crypto = RustCrypto::default();
    let tx = db::begin(db).unwrap();
    let out = run(&Provider { crypto: &crypto, storage: SqliteStorageProvider::new(&*tx) });
    tx.commit().unwrap();
    out
}

fn member(path: &Path, account: &crate::Account) -> (DeviceInfo, Vec<u8>) {
    let mut store = Store::create(path, &db_key(), account).unwrap();
    (store.device().clone(), store.key_packages(1).unwrap().remove(0))
}

/// The promise behind the groups depends on OpenMLS: what a commit replaces is deleted. The same
/// for the package that was used to join.
#[test]
fn old_keys_of_a_group_leave_nothing() {
    let dir = tempfile::tempdir().unwrap();
    let (alice_path, bob_path) = (dir.path().join("alice.db"), dir.path().join("bob.db"));
    let (alice, _) = member(&alice_path, &ALICE);
    let (_, package) = member(&bob_path, &BOB);
    let mut db = open(&alice_path).unwrap();
    let sign = signer(&db, &alice).unwrap();
    let id = GroupId::from_slice(b"group");

    let welcome = step(&mut db, |provider| {
        let config = MlsGroupCreateConfig::builder()
            .ciphersuite(SUITE)
            .capabilities(capabilities())
            .max_past_epochs(0)
            .use_ratchet_tree_extension(true)
            .build();
        let owner = CredentialWithKey {
            credential: BasicCredential::new(credential(&ALICE, &alice.id)).into(),
            signature_key: alice.public.to_vec().into(),
        };
        let mut group = MlsGroup::new_with_group_id(provider, &sign, &config, id.clone(), owner).unwrap();
        let package = KeyPackageIn::tls_deserialize_exact_bytes(&package).unwrap();
        let package = package.validate(provider.crypto(), ProtocolVersion::Mls10).unwrap();
        let (_, welcome, _) = group.add_members(provider, &sign, &[package]).unwrap();
        group.merge_pending_commit(provider).unwrap();
        welcome
    });

    let mut seen = private_keys(&db);
    let mut counts = vec![];
    for _ in 0..5 {
        // read again every time, like the real thing
        step(&mut db, |provider| {
            let mut group = MlsGroup::load(provider.storage(), &id).unwrap().unwrap();
            group.self_update(provider, &sign, LeafNodeParameters::default()).unwrap();
        });
        seen.extend(private_keys(&db));
        step(&mut db, |provider| {
            let mut group = MlsGroup::load(provider.storage(), &id).unwrap().unwrap();
            group.merge_pending_commit(provider).unwrap();
        });
        let now = private_keys(&db);
        seen.extend(now.iter().cloned());
        assert_gone(&mut db, &seen.difference(&now).cloned().collect());
        counts.push(now.len());
    }
    assert!(seen.len() > counts[0], "every update has new keys");
    assert!(counts.iter().all(|count| *count == counts[0]), "keys pile up: {counts:?}");

    // the other side: joining uses up the package
    let mut db = open(&bob_path).unwrap();
    let package = {
        let mut rows = db.prepare("SELECT key_package FROM openmls_key_packages").unwrap();
        let bytes: Vec<u8> = rows.query_row([], |row| row.get(0)).unwrap();
        serde_json::from_slice::<Json>(&bytes).unwrap()
    };
    let init = package["private_init_key"].clone();
    assert!(!init.is_null());
    let used = private_keys(&db);
    step(&mut db, |provider| {
        let bytes = welcome.to_bytes().unwrap();
        let MlsMessageBodyIn::Welcome(welcome) = MlsMessageIn::tls_deserialize_exact_bytes(&bytes).unwrap().extract() else {
            panic!("not a welcome")
        };
        let config = MlsGroupJoinConfig::builder().max_past_epochs(0).use_ratchet_tree_extension(true).build();
        StagedWelcome::new_from_welcome(provider, &config, welcome, None).unwrap().into_group(provider).unwrap();
    });
    let now = private_keys(&db);
    let gone: BTreeSet<String> = used.difference(&now).cloned().collect();
    assert!(!gone.is_empty(), "the init key has to go");
    assert_gone(&mut db, &gone);
    let left: i64 = db.query_row("SELECT count(*) FROM openmls_key_packages", [], |row| row.get(0)).unwrap();
    assert_eq!(left, 0);
    drop(db);
    assert_eq!(Store::open(&bob_path, &db_key(), &BOB).unwrap().package_count(), Ok(0));
}

/// Everything of 16 or 32 bytes that OpenMLS keeps about the secrets of the epoch a group is in.
fn epoch_secrets(db: &Connection) -> BTreeSet<String> {
    fn collect(json: &Json, out: &mut BTreeSet<String>) {
        match json {
            Json::Object(fields) => fields.values().for_each(|value| collect(value, out)),
            Json::Array(items) if matches!(items.len(), 16 | 32) && items.iter().all(Json::is_u64) => {
                out.insert(items.iter().map(Json::to_string).collect::<Vec<_>>().join(","));
            }
            Json::Array(items) => items.iter().for_each(|item| collect(item, out)),
            _ => {}
        }
    }
    let mut out = BTreeSet::new();
    let sql = "SELECT group_data FROM openmls_group_data WHERE data_type IN ('message_secrets', 'group_epoch_secrets', 'resumption_psk_store')";
    let mut rows = db.prepare(sql).unwrap();
    for bytes in rows.query_map([], |row| row.get::<_, Vec<u8>>(0)).unwrap() {
        collect(&serde_json::from_slice(&bytes.unwrap()).unwrap(), &mut out);
    }
    out
}

fn with_db<T>(world: &mut World, i: usize, run: impl FnOnce(&mut Connection) -> T) -> T {
    world.machines[i].store = None;
    let out = run(&mut open(&world.machines[i].path).unwrap());
    world.reopen(i);
    out
}

/// Whoever gets the database of today cannot read what was sent before: neither the keys of old messages nor the secrets of
/// old epochs are there any more. The same for texts the player deleted.
#[test]
fn old_secrets_of_a_chat_leave_nothing() {
    let mut world = World::new(&[ALICE, BOB]);
    let secret = world.say(0, "ein sehr geheimer Text");
    let mut before = [BTreeSet::new(), BTreeSet::new()];
    for round in 0..3 {
        // a key of every message, then new ones for the whole group
        world.say(round % 2, "Hallo");
        if round > 0 {
            world.add([ALICE, BOB][round % 2]);
            world.say(1 - round % 2, "ein neues Gerät");
        }
        for (i, before) in before.iter_mut().enumerate() {
            let now = with_db(&mut world, i, |db| {
                let now = epoch_secrets(db);
                assert!(now.len() > 5, "the search does not find anything");
                let gone: BTreeSet<String> = before.difference(&now).cloned().collect();
                assert!(round == 0 || !gone.is_empty(), "nothing has changed");
                assert_gone(db, &gone);
                now
            });
            before.extend(now);
        }
    }
    let there = |world: &mut World, i: usize| {
        with_db(world, i, |db| db.serialize("main").unwrap().windows(14).any(|part| part == b"sehr geheimer "))
    };
    assert!(there(&mut world, 0) && there(&mut world, 1));
    world.write(0, Content::Delete { target: secret });
    world.flush(0);
    assert!(!there(&mut world, 0) && !there(&mut world, 1));
}
