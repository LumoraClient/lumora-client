//! The process ends in the middle of writing, at every single place where SQLite writes, syncs, cuts or deletes a file.
//! Afterwards everything is as before or as after, never in between. Power failures that lose already written data are
//! not covered, for them SQLite syncs.
//!
//! The process that dies is this test program again, running only [`child`].

use std::collections::BTreeSet;
use std::ffi::{c_char, c_int, c_void};
use std::path::Path;
use std::process::{Command, Stdio};
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicPtr, Ordering};

use rusqlite::ffi;

use super::storage::{dump, open};
use super::*;
use crate::wire::now_ms;

const KILLED: i32 = 42;
const OPERATION: &str = "LUMORA_E2EE_TEST_OPERATION";
const FOLDER: &str = "LUMORA_E2EE_TEST_FOLDER";
const KILL_AT: &str = "LUMORA_E2EE_TEST_KILL_AT";
const TORN: &str = "LUMORA_E2EE_TEST_TORN";

const STORE: [&str; 4] = ["create", "packages", "last resort", "expire"];
const CHAT: [&str; 7] = ["chat write", "chat seal", "chat receive", "chat sent", "chat commit", "chat committed", "chat refused"];
const TRUST: [&str; 7] =
    ["trust create", "trust first", "trust change", "trust accept", "trust keep", "trust verify", "trust restore"];

/// One operation of the launcher or the game, from opening the database to closing it.
fn operation(name: &str, dir: &Path) -> Result<()> {
    let (store, trust) = (dir.join("store.db"), dir.join("trust.db"));
    let open_store = || Store::open(&store, &db_key(), &ALICE);
    let open_trust = || Trust::open(&trust, &db_key(), &ALICE);
    match name {
        "create" => drop(Store::create(&dir.join("new.db"), &db_key(), &ALICE)?),
        "packages" => drop(open_store()?.key_packages(2)?),
        "last resort" => drop(open_store()?.last_resort()?),
        // prepared: all of them were already expired 31 days before
        "expire" => drop(open_store()?.drop_expired(now_ms() + 71 * 24 * 60 * 60 * 1000)?),
        "chat write" => drop(open_store()?.write(&BOB, words())?),
        "chat seal" => drop(with_lists(dir, |lists| open_store()?.seal(&BOB, lists))?),
        "chat receive" | "chat sent" | "chat commit" | "chat committed" => {
            let (kind, id) = (if name.contains("commit") { EntryKind::Commit } else { EntryKind::Message }, read_id(dir));
            let data = std::fs::read(dir.join("entry.bin")).ok();
            let proof = std::fs::read(dir.join("proof.bin")).ok().map(|proof| proof.try_into().unwrap());
            let entry = Entry { n: 100, partner: BOB, grouped: false, group: group(&open(&store)?), kind, id, at: 5, data, proof };
            let out = with_lists(dir, |lists| open_store()?.receive(&[entry], &|account| {
                Some(if *account == ALICE { lists.mine } else { &lists.others[0] }.clone())
            }))?;
            assert!(out.ack == 100 && out.lost.is_empty() && out.unknown.is_empty());
        }
        "chat refused" => open_store()?.refused(&BOB, &read_id(dir))?,
        "trust create" => drop(Trust::create(&dir.join("new.db"), &db_key(), &ALICE)?),
        "trust first" => drop(open_trust()?.check(&[3; 16], &data([3; 16], &identity(3), 1, 1, &[3]))?),
        "trust change" => drop(open_trust()?.check(&BOB, &data(BOB, &identity(4), 2, 1, &[4]))?),
        "trust accept" => {
            // prepared: BOB has a new identity
            open_trust()?.accept(&BOB)?;
        }
        "trust keep" => open_trust()?.keep(&BOB)?,
        // prepared: replaced by another one
        "trust restore" => open_trust()?.restore(&identity(1), &data(ALICE, &identity(1), 1, 2, &[1]))?,
        "trust verify" => {
            let mut trust = open_trust()?;
            let number = trust.safety_number(&BOB)?;
            trust.set_verified(&BOB, &number)?;
        }
        "locked" => {
            assert_eq!(open_store().err(), Some(Error::Locked));
            assert_eq!(open_trust()?.check(&BOB, &data(BOB, &identity(2), 1, 2, &[2]))?, Verdict::Same);
        }
        _ => panic!("unknown operation"),
    }
    Ok(())
}

fn words() -> Content {
    Content::Text(Text { text: "Hallo".into(), ..Text::default() })
}

fn read_id(dir: &Path) -> MessageId {
    std::fs::read(dir.join("id.bin")).unwrap().try_into().unwrap()
}

fn group(db: &rusqlite::Connection) -> GroupId {
    db.query_row("SELECT group_id FROM lumora_chats", [], |row| row.get(0)).unwrap()
}

/// The device lists of ALICE and BOB, whose stores are in this folder.
fn with_lists<T>(dir: &Path, run: impl FnOnce(Lists) -> T) -> T {
    let list = |account: Account| {
        let key = std::fs::read(dir.join(format!("{:x}.key", account[0]))).unwrap().try_into().unwrap();
        DeviceList::first(account, 1, identity(1).public(), 1, vec![Device::new([1; 16], DeviceKind::Game, key, 1)]).unwrap()
    };
    run(Lists { mine: &list(ALICE), others: &[list(BOB)] })
}

/// A chat of ALICE with BOB in the middle of what the operation is about.
fn prepare_chat(name: &str, dir: &Path, alice: &mut Store) {
    let mut bob = Store::create(&dir.join("bob.db"), &db_key(), &BOB).unwrap();
    for store in [&*alice, &bob] {
        std::fs::write(dir.join(format!("{:x}.key", store.device().account[0])), store.device().public).unwrap();
    }
    let ids = [alice.device().id, bob.device().id];
    with_lists(dir, |lists| {
        let both = |account: &Account| Some(if *account == ALICE { lists.mine } else { &lists.others[0] }.clone());
        let others = [lists.mine.clone()];
        let turned = Lists { mine: &lists.others[0], others: &others };
        let missing = ServerGroup { missing: vec![ids[1]], ..ServerGroup::default() };
        let package = bob.key_packages(1).unwrap();
        let new = alice.chat_change(&BOB, lists, &missing, &package, None).unwrap().unwrap();
        let entry = |partner, kind, id, n, data| Entry { n, partner, grouped: false, group: new.group, kind, id, at: 1, data, proof: None };
        alice.receive(&[entry(BOB, EntryKind::Welcome, new.id, 1, None)], &both).unwrap();
        bob.receive(&[entry(ALICE, EntryKind::Welcome, new.id, 1, new.welcome.clone())], &both).unwrap();
        // a reason for a commit: the server lost the own device, or so it says
        let renew = |path: &Path| open(path).unwrap().execute("UPDATE lumora_chats SET sent = 100", []).unwrap();
        let server = ServerGroup { group: Some(new.group), epoch: 1, members: ids.to_vec(), missing: vec![], ..ServerGroup::default() };
        let keep = |id: MessageId, data: Option<Vec<u8>>| {
            std::fs::write(dir.join("id.bin"), id).unwrap();
            if let Some(data) = data {
                std::fs::write(dir.join("entry.bin"), data).unwrap();
            }
        };
        match name {
            "chat seal" => drop(alice.write(&BOB, words()).unwrap()),
            "chat sent" => {
                keep(alice.write(&BOB, words()).unwrap(), None);
                alice.seal(&BOB, lists).unwrap().unwrap();
            }
            "chat receive" => {
                bob.write(&ALICE, words()).unwrap();
                let sealed = bob.seal(&ALICE, turned).unwrap().unwrap();
                std::fs::write(dir.join("proof.bin"), proof(&sealed).unwrap()).unwrap();
                keep(sealed.id, Some(sealed.data));
            }
            "chat commit" => {
                drop(bob);
                renew(&dir.join("bob.db"));
                let mut bob = Store::open(&dir.join("bob.db"), &db_key(), &BOB).unwrap();
                let change = bob.chat_change(&ALICE, turned, &server, &[], None).unwrap().unwrap();
                keep(change.id, change.commit);
            }
            _ => {}
        }
    });
}

/// These need an own commit that waits for its answer.
fn prepare_commit(dir: &Path) {
    let path = dir.join("store.db");
    let group = {
        let db = open(&path).unwrap();
        db.execute("UPDATE lumora_chats SET sent = 100", []).unwrap();
        group(&db)
    };
    let mut alice = Store::open(&path, &db_key(), &ALICE).unwrap();
    with_lists(dir, |lists| {
        let members = vec![lists.mine.devices[0].id, lists.others[0].devices[0].id];
        let server = ServerGroup { group: Some(group), epoch: 1, members, missing: vec![], ..ServerGroup::default() };
        let change = alice.chat_change(&BOB, lists, &server, &[], None).unwrap().unwrap();
        std::fs::write(dir.join("id.bin"), change.id).unwrap();
    });
}

fn prepare(name: &str, dir: &Path) {
    let mut store = Store::create(&dir.join("store.db"), &db_key(), &ALICE).unwrap();
    store.key_packages(3).unwrap();
    if name == "expire" {
        assert_eq!(store.drop_expired(now_ms() + 40 * 24 * 60 * 60 * 1000), Ok(0));
    }
    if name.starts_with("chat") {
        prepare_chat(name, dir, &mut store);
    }
    drop(store);
    if matches!(name, "chat committed" | "chat refused") {
        prepare_commit(dir);
    }
    let mut trust = Trust::create(&dir.join("trust.db"), &db_key(), &ALICE).unwrap();
    trust.check(&ALICE, &data(ALICE, &identity(1), 1, 1, &[1])).unwrap();
    trust.check(&BOB, &data(BOB, &identity(2), 1, 1, &[2])).unwrap();
    if name == "trust restore" {
        trust.check(&ALICE, &data(ALICE, &identity(5), 2, 1, &[5])).unwrap();
        trust.accept(&ALICE).unwrap();
    }
    if matches!(name, "trust accept" | "trust keep" | "trust verify") {
        trust.check(&BOB, &data(BOB, &identity(4), 2, 1, &[4])).unwrap();
    }
}

/// What the player would notice. Panics if the parts of a database do not fit together.
fn state(dir: &Path) -> String {
    let mut out = String::new();
    for name in ["store.db", "new.db"] {
        let path = dir.join(name);
        if !path.exists() {
            out += "nothing; ";
            continue;
        }
        let db = open(&path).unwrap();
        let ok: String = db.query_row("PRAGMA integrity_check", [], |row| row.get(0)).unwrap();
        assert_eq!(ok, "ok");
        let rows = dump(&db).unwrap();
        let count = |table: &str| rows.iter().filter(|row| row.starts_with(&format!("{table} "))).count();
        assert_eq!(count("lumora_packages"), count("openmls_key_packages"));
        assert_eq!(count("lumora_device"), count("openmls_signature_keys"));
        assert_eq!(count("lumora_device") + count("trust_owner"), 1);
        let last: usize = if count("lumora_device") == 1 {
            db.query_row("SELECT count(last_resort) FROM lumora_packages", [], |row| row.get::<_, i64>(0)).unwrap() as usize
        } else {
            0
        };
        out += &format!("{} packages, {last} for emergencies; ", count("lumora_packages"));
        if count("lumora_device") == 1 {
            // what a chat looks like and whether its group belongs to it, without anything random
            for sql in [
                "SELECT count(*) || ' messages ' || coalesce(sum(state * 100 + (n >= 1 << 60)), 0) FROM lumora_messages",
                "SELECT count(*) || ' waiting ' || count(data) FROM lumora_outbox",
                "SELECT count(*) || ' chats ' || count(group_id) || count(next_id) || count(pending) || coalesce(sum(sent), 0) FROM lumora_chats",
                "SELECT 'up to ' || last FROM lumora_sync",
            ] {
                out += &format!("{}; ", db.query_row(sql, [], |row| row.get::<_, String>(0)).unwrap());
            }
            let groups = "SELECT count(DISTINCT group_id) FROM openmls_group_data";
            assert_eq!(db.query_row(groups, [], |row| row.get::<_, i64>(0)).unwrap() as usize, count("lumora_chats"));
            let epoch = "SELECT hex(group_data) FROM openmls_group_data WHERE data_type = 'context'";
            if let Ok(context) = db.query_row(epoch, [], |row| row.get::<_, String>(0)) {
                let old = context.contains(&hex::encode_upper(b"\"epoch\":1,"));
                out += &format!("first epoch {old}; ");
            }
        }
    }
    let trust = Trust::open(&dir.join("trust.db"), &db_key(), &ALICE).unwrap();
    for account in [ALICE, BOB, [3; 16]] {
        let contact = trust.state(&account).unwrap().map(|contact| Contact { since: 0, ..contact });
        out += &format!("{contact:?}; ");
    }
    out
}

fn copy(from: &Path) -> tempfile::TempDir {
    let to = tempfile::tempdir().unwrap();
    for file in std::fs::read_dir(from).unwrap() {
        let file = file.unwrap();
        std::fs::copy(file.path(), to.path().join(file.file_name())).unwrap();
    }
    to
}

/// `true`: it died before the write number `kill_at`; `false`: there were not so many.
fn run(name: &str, dir: &Path, kill_at: i64, torn: bool) -> bool {
    let mut command = Command::new(std::env::current_exe().unwrap());
    command.args(["--exact", "tests::crash::child", "--test-threads=1"]).stdout(Stdio::null());
    command.env(OPERATION, name).env(FOLDER, dir).env(KILL_AT, kill_at.to_string());
    if torn {
        command.env(TORN, "1");
    }
    match command.status().unwrap().code() {
        Some(0) => false,
        Some(KILLED) => true,
        other => panic!("{name}, write {kill_at}: {other:?}"),
    }
}

#[test]
fn child() {
    let Ok(name) = std::env::var(OPERATION) else { return };
    let kill_at = std::env::var(KILL_AT).unwrap().parse().unwrap();
    install(kill_at, std::env::var_os(TORN).is_some());
    operation(&name, Path::new(&std::env::var_os(FOLDER).unwrap())).unwrap();
}

fn everywhere(name: &str) {
    let template = tempfile::tempdir().unwrap();
    prepare(name, template.path());
    let before = state(template.path());
    let whole = copy(template.path());
    operation(name, whole.path()).unwrap();
    let after = state(whole.path());
    assert_ne!(before, after, "{name} does nothing");

    for torn in [false, true] {
        let mut seen = BTreeSet::new();
        let mut kill_at = 1;
        loop {
            let dir = copy(template.path());
            let killed = run(name, dir.path(), kill_at, torn);
            let found = state(dir.path());
            assert!(found == before || found == after, "{name}, write {kill_at}, torn {torn}: {found}");
            if !killed {
                assert_eq!(found, after);
                break;
            }
            // and life goes on: the same again works, if it did not happen
            if found == before {
                operation(name, dir.path()).unwrap();
                assert_eq!(state(dir.path()), after, "{name}, write {kill_at}, second try");
            }
            seen.insert(found);
            kill_at += 1;
        }
        assert!(kill_at > 5, "{name}: only {kill_at} writes, the counter does not work");
        assert!(seen.contains(&before));
    }
}

#[test]
fn stores_survive_the_end_of_the_process() {
    STORE.into_iter().for_each(everywhere);
}

#[test]
fn chats_survive_the_end_of_the_process() {
    CHAT.into_iter().for_each(everywhere);
}

#[test]
fn trust_survives_the_end_of_the_process() {
    TRUST.into_iter().for_each(everywhere);
}

#[test]
fn a_second_process_stays_outside() {
    let dir = tempfile::tempdir().unwrap();
    prepare("", dir.path());
    let store = Store::open(&dir.path().join("store.db"), &db_key(), &ALICE).unwrap();
    // also a second time in this process
    assert_eq!(Store::open(&dir.path().join("store.db"), &db_key(), &ALICE).err(), Some(Error::Locked));
    let trust = Trust::open(&dir.path().join("trust.db"), &db_key(), &ALICE).unwrap();
    assert!(!run("locked", dir.path(), i64::MAX, false));
    // what the other process has written
    assert_eq!(trust.state(&BOB).unwrap().unwrap().number, 2);
    drop(store);
    assert!(Store::open(&dir.path().join("store.db"), &db_key(), &ALICE).is_ok());
}

// --- the system calls of SQLite, counted

static LEFT: AtomicI64 = AtomicI64::new(0);
static HALF: AtomicBool = AtomicBool::new(false);
static SYSTEM: AtomicPtr<ffi::sqlite3_vfs> = AtomicPtr::new(null_mut());

unsafe extern "C" {
    /// Ends the process at once: nothing is cleaned up, no destructor runs.
    fn _exit(status: c_int) -> !;
}

/// The methods of one open file, with the real ones behind them.
#[repr(C)]
struct Methods {
    counted: ffi::sqlite3_io_methods,
    system: *const ffi::sqlite3_io_methods,
}

fn install(kill_at: i64, torn: bool) {
    LEFT.store(kill_at, Ordering::SeqCst);
    HALF.store(torn, Ordering::SeqCst);
    // SAFETY: called once, before any connection; the leaked copy lives as long as the process
    unsafe {
        let system = ffi::sqlite3_vfs_find(null());
        SYSTEM.store(system, Ordering::SeqCst);
        let mut counted = *system;
        counted.zName = c"counted".as_ptr();
        counted.pNext = null_mut();
        counted.xOpen = Some(open_file);
        counted.xDelete = Some(delete);
        assert_eq!(ffi::sqlite3_vfs_register(Box::leak(Box::new(counted)), 1), ffi::SQLITE_OK);
    }
}

fn is_the_end() -> bool {
    LEFT.fetch_sub(1, Ordering::SeqCst) == 1
}

unsafe fn system_of(file: *mut ffi::sqlite3_file) -> &'static ffi::sqlite3_io_methods {
    unsafe { &*(*(*file).pMethods.cast::<Methods>()).system }
}

unsafe extern "C" fn open_file(
    _: *mut ffi::sqlite3_vfs,
    name: ffi::sqlite3_filename,
    file: *mut ffi::sqlite3_file,
    flags: c_int,
    out: *mut c_int,
) -> c_int {
    unsafe {
        let system = SYSTEM.load(Ordering::SeqCst);
        let result = (*system).xOpen.unwrap()(system, name, file, flags, out);
        if result == ffi::SQLITE_OK && !(*file).pMethods.is_null() {
            let real = (*file).pMethods;
            let mut counted = *real;
            counted.xWrite = Some(write);
            counted.xTruncate = Some(truncate);
            counted.xSync = Some(sync);
            (*file).pMethods = (Box::leak(Box::new(Methods { counted, system: real })) as *const Methods).cast();
        }
        result
    }
}

unsafe extern "C" fn write(file: *mut ffi::sqlite3_file, data: *const c_void, n: c_int, at: i64) -> c_int {
    unsafe {
        let system = system_of(file).xWrite.unwrap();
        if is_the_end() {
            if HALF.load(Ordering::SeqCst) {
                system(file, data, n / 2, at);
            }
            _exit(KILLED);
        }
        system(file, data, n, at)
    }
}

unsafe extern "C" fn truncate(file: *mut ffi::sqlite3_file, size: i64) -> c_int {
    unsafe {
        if is_the_end() {
            _exit(KILLED);
        }
        system_of(file).xTruncate.unwrap()(file, size)
    }
}

unsafe extern "C" fn sync(file: *mut ffi::sqlite3_file, flags: c_int) -> c_int {
    unsafe {
        if is_the_end() {
            _exit(KILLED);
        }
        system_of(file).xSync.unwrap()(file, flags)
    }
}

unsafe extern "C" fn delete(_: *mut ffi::sqlite3_vfs, name: *const c_char, sync_folder: c_int) -> c_int {
    unsafe {
        if is_the_end() {
            _exit(KILLED);
        }
        let system = SYSTEM.load(Ordering::SeqCst);
        (*system).xDelete.unwrap()(system, name, sync_folder)
    }
}
