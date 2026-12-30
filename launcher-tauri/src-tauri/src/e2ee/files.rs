//! The files of the end-to-end encryption of one account on this PC, in `e2ee/<account>/`:
//! `identity.bin` (only on a PC that manages the devices) and `keys.bin` are sealed by the system ([`crate::secret`]), the
//! databases `launcher.db`, `game.db` and `trust.db` are encrypted with the keys from `keys.bin`.
//!
//! What the server has not confirmed yet is made in `next/` and only counts after that. The change renames `next/` to
//! `apply/` and then moves file by file; after a crash [`Folder::recover`] finishes it, whichever step was the last.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};

use serde::{Deserialize, Serialize};
use zeroize::Zeroizing;

use crate::fsutil::write_atomically;
use crate::secret::{self, E2EE_IDENTITY, E2EE_KEYS};

pub type Id = [u8; 16];
pub type Key = Zeroizing<[u8; 32]>;

pub const LAUNCHER_DB: &str = "launcher.db";
pub const GAME_DB: &str = "game.db";
pub const TRUST_DB: &str = "trust.db";
const IDENTITY: &str = "identity.bin";
const KEYS: &str = "keys.bin";
const PLAN: &str = "plan.json";
/// The owner of the account removed this PC from the devices.
const REMOVED: &str = "removed";
/// In this order they take their place: a game may still hold its database, then nothing has changed yet. The keys come
/// last.
const PARTS: [&str; 5] = [GAME_DB, LAUNCHER_DB, TRUST_DB, IDENTITY, KEYS];
const VERSION: u8 = 1;

/// One change of the files at a time, and none while a game starts with them.
static CHANGE: Mutex<()> = Mutex::new(());

pub fn lock() -> MutexGuard<'static, ()> {
    CHANGE.lock().unwrap_or_else(|e| e.into_inner())
}

/// The keys of the three databases and the id of this PC in the device list.
pub struct Keys {
    pub pc: Id,
    pub launcher: Key,
    pub game: Key,
    pub trust: Key,
}

impl Keys {
    /// New ones; the key of an existing `trust.db` stays.
    pub fn create(trust: Option<Key>) -> Self {
        let key = || Zeroizing::new(rand::random::<[u8; 32]>());
        Self { pc: rand::random(), launcher: key(), game: key(), trust: trust.unwrap_or_else(key) }
    }
}

/// What the files in `next/` are for.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Goal {
    /// The first identity of the account.
    Create,
    /// A further PC of an existing identity.
    Join,
    /// A new identity instead of the old one.
    Reset,
}

/// Nothing secret: which identity `next/` belongs to and how this PC is called.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Plan {
    pub goal: Goal,
    /// The public key, in hex.
    pub identity: String,
    pub name: String,
}

#[derive(Clone)]
pub struct Folder {
    dir: PathBuf,
    account: Id,
}

fn bad(what: &'static str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, what)
}

fn gone(r: io::Result<()>) -> io::Result<()> {
    match r {
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(()),
        r => r,
    }
}

impl Folder {
    /// The folder of the account; it need not exist. None: `uuid` is none.
    pub fn of(data: &Path, uuid: &str) -> Option<Self> {
        let account = id(&uuid.replace('-', ""))?;
        Some(Self { dir: data.join("e2ee").join(hex::encode(account)), account })
    }

    pub fn account(&self) -> Id {
        self.account
    }

    #[cfg(test)]
    pub fn dir(&self) -> &Path {
        &self.dir
    }

    pub fn file(&self, name: &str) -> PathBuf {
        self.dir.join(name)
    }

    fn sub(&self, name: &str) -> Self {
        Self { dir: self.dir.join(name), account: self.account }
    }

    /// The files that wait for the server.
    pub fn next(&self) -> Self {
        self.sub("next")
    }

    /// This PC has its own devices.
    pub fn is_set_up(&self) -> bool {
        self.file(KEYS).is_file()
    }

    pub fn is_removed(&self) -> bool {
        self.file(REMOVED).is_file()
    }

    /// A new, empty `next/`. The old one is lost: only for files that nobody needs any more.
    pub fn fresh_next(&self) -> io::Result<Self> {
        let next = self.next();
        gone(fs::remove_dir_all(&next.dir))?;
        fs::create_dir_all(&next.dir)?;
        owner_only(&self.dir)?;
        Ok(next)
    }

    pub fn drop_next(&self) -> io::Result<()> {
        gone(fs::remove_dir_all(self.next().dir))
    }

    /// None as well for a `next/` that a crash left half made: it was never announced to the server.
    pub fn plan(&self) -> io::Result<Option<Plan>> {
        match fs::read(self.next().file(PLAN)) {
            Ok(raw) => serde_json::from_slice(&raw).map(Some).map_err(|_| bad("unreadable plan")),
            Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(None),
            Err(e) => Err(e),
        }
    }

    /// Written last, when everything in `next/` is on the disk.
    pub fn save_plan(&self, plan: &Plan) -> io::Result<()> {
        write_atomically(&self.next().file(PLAN), &serde_json::to_vec(plan)?)
    }

    pub fn save_keys(&self, k: &Keys) -> io::Result<()> {
        let mut out = Zeroizing::new(Vec::with_capacity(129));
        out.push(VERSION);
        out.extend_from_slice(&self.account);
        out.extend_from_slice(&k.pc);
        for key in [&k.launcher, &k.game, &k.trust] {
            out.extend_from_slice(&key[..]);
        }
        secret::save(&self.file(KEYS), &E2EE_KEYS, &out)
    }

    pub fn keys(&self) -> io::Result<Option<Keys>> {
        let Some(raw) = secret::load(&self.file(KEYS), &E2EE_KEYS)? else { return Ok(None) };
        let rest = self.own(&raw)?;
        let (pc, keys) = rest.split_first_chunk::<16>().ok_or_else(|| bad("wrong length"))?;
        let (keys, []) = keys.as_chunks::<32>() else { return Err(bad("wrong length")) };
        let [launcher, game, trust] = keys else { return Err(bad("wrong length")) };
        let key = |k: &[u8; 32]| Zeroizing::new(*k);
        Ok(Some(Keys { pc: *pc, launcher: key(launcher), game: key(game), trust: key(trust) }))
    }

    /// `seed`: the private key of the identity.
    pub fn save_identity(&self, seed: &Key) -> io::Result<()> {
        let mut out = Zeroizing::new(Vec::with_capacity(49));
        out.push(VERSION);
        out.extend_from_slice(&self.account);
        out.extend_from_slice(&seed[..]);
        secret::save(&self.file(IDENTITY), &E2EE_IDENTITY, &out)
    }

    pub fn identity(&self) -> io::Result<Option<Key>> {
        let Some(raw) = secret::load(&self.file(IDENTITY), &E2EE_IDENTITY)? else { return Ok(None) };
        let seed = self.own(&raw)?.try_into().map_err(|_| bad("wrong length"))?;
        Ok(Some(Zeroizing::new(seed)))
    }

    /// The content after version and account: files of another account would be taken for the own ones otherwise.
    fn own<'a>(&self, raw: &'a [u8]) -> io::Result<&'a [u8]> {
        match raw.split_first() {
            Some((&VERSION, rest)) => rest.strip_prefix(&self.account[..]).ok_or_else(|| bad("another account")),
            _ => Err(bad("unknown version")),
        }
    }

    /// Makes `next/` the files of this PC. The caller has opened its databases before (a journal of a crash belongs to
    /// the old name) and knows that no program has the present ones open.
    pub fn apply(&self) -> io::Result<()> {
        fs::rename(self.next().dir, self.sub("apply").dir)?;
        self.recover()
    }

    /// Finishes a change that a crash interrupted. Comes before any other use of the files.
    pub fn recover(&self) -> io::Result<()> {
        let from = self.sub("apply");
        if !from.dir.is_dir() {
            return Ok(());
        }
        for name in PARTS {
            if from.file(name).exists() {
                // the journal of the old database would be played into the new one
                gone(fs::remove_file(self.file(&format!("{name}-journal"))))?;
                fs::rename(from.file(name), self.file(name))?;
            }
        }
        gone(fs::remove_file(self.file(REMOVED)))?;
        fs::remove_dir_all(from.dir)
    }

    /// The owner removed this PC: it must not manage the devices any more, and a game gets no keys.
    pub fn removed(&self) -> io::Result<()> {
        write_atomically(&self.file(REMOVED), b"")?;
        gone(fs::remove_file(self.file(IDENTITY)))
    }
}

#[cfg(unix)]
fn owner_only(dir: &Path) -> io::Result<()> {
    use std::os::unix::fs::PermissionsExt;
    fs::set_permissions(dir, fs::Permissions::from_mode(0o700))
}

#[cfg(not(unix))]
fn owner_only(_dir: &Path) -> io::Result<()> {
    Ok(()) // the data folder is in the profile of the user
}

pub fn id(hex: &str) -> Option<Id> {
    let mut id = [0; 16];
    (hex::decode_to_slice(hex, &mut id).is_ok() && hex.bytes().all(|b| !b.is_ascii_uppercase())).then_some(id)
}

/// What a game with this account gets.
pub struct ForGame {
    pub dir: PathBuf,
    /// For its standard input: `LE2K`, 1, the account, the keys of `game.db` and `trust.db`.
    pub input: Zeroizing<Vec<u8>>,
    /// Keep until the game counts as running: its files stay in place so long.
    _lock: MutexGuard<'static, ()>,
}

/// None: nothing is set up for the account here, or it cannot be read. The game then starts without encryption.
pub fn for_game(data: &Path, uuid: &str) -> Option<ForGame> {
    let folder = Folder::of(data, uuid)?;
    let lock = lock();
    let keys = folder.recover().and_then(|()| folder.keys()).unwrap_or_else(|e| {
        log::warn!("The game starts without its encryption keys: {}", e.kind());
        None
    })?;
    if folder.is_removed() || !folder.file(GAME_DB).is_file() || !folder.file(TRUST_DB).is_file() {
        return None;
    }
    let input = input(&folder.account, &keys.game, &keys.trust);
    Some(ForGame { dir: folder.dir, input, _lock: lock })
}

fn input(account: &Id, game: &Key, trust: &Key) -> Zeroizing<Vec<u8>> {
    let mut input = Zeroizing::new(Vec::with_capacity(85));
    input.extend_from_slice(b"LE2K\x01");
    input.extend_from_slice(account);
    input.extend_from_slice(&game[..]);
    input.extend_from_slice(&trust[..]);
    input
}

#[cfg(test)]
mod tests {
    use super::*;

    const ALEX: &str = "ec561538-f3fd-461d-aff5-086b22154bce";

    fn put(f: &Folder, name: &str, data: &str) {
        fs::create_dir_all(f.dir()).unwrap();
        fs::write(f.file(name), data).unwrap();
    }

    #[test]
    fn only_a_uuid_names_a_folder() {
        let f = Folder::of(Path::new("data"), ALEX).unwrap();
        assert_eq!(f.dir(), Path::new("data").join("e2ee").join("ec561538f3fd461daff5086b22154bce"));
        assert_eq!(Folder::of(Path::new("data"), &ALEX.replace('-', "")).unwrap().dir(), f.dir());
        for bad in ["", "..", "ec561538f3fd461daff5086b22154bc", "ec561538f3fd461daff5086b22154bcg", "EC561538f3fd461daff5086b22154bce"] {
            assert!(Folder::of(Path::new("data"), bad).is_none(), "{bad}");
        }
    }

    #[test]
    fn keys_belong_to_their_account() {
        if !secret::ENCRYPTS {
            return;
        }
        let d = tempfile::tempdir().unwrap();
        let (a, b) = (Folder::of(d.path(), ALEX).unwrap(), Folder::of(d.path(), &"1".repeat(32)).unwrap());
        assert!(a.keys().unwrap().is_none() && a.identity().unwrap().is_none());
        let keys = Keys::create(None);
        a.save_keys(&keys).unwrap();
        a.save_identity(&keys.trust).unwrap();
        let read = a.keys().unwrap().unwrap();
        assert!(read.pc == keys.pc && read.launcher == keys.launcher && read.game == keys.game && read.trust == keys.trust);
        assert!(a.identity().unwrap().unwrap() == keys.trust);
        fs::create_dir_all(b.dir()).unwrap();
        for f in [KEYS, IDENTITY] {
            fs::copy(a.file(f), b.file(f)).unwrap();
        }
        assert!(b.keys().is_err() && b.identity().is_err(), "copied from another account");
        assert!(Keys::create(Some(keys.trust.clone())).trust == keys.trust);
    }

    #[test]
    fn a_change_is_finished_after_a_crash_at_any_step() {
        for steps in 0..=PARTS.len() {
            let d = tempfile::tempdir().unwrap();
            let f = Folder::of(d.path(), ALEX).unwrap();
            for name in PARTS {
                put(&f, name, "old");
            }
            put(&f, "game.db-journal", "old");
            put(&f, REMOVED, "");
            let next = f.fresh_next().unwrap();
            for name in PARTS.iter().filter(|n| **n != TRUST_DB) {
                put(&next, name, "new");
            }
            f.save_plan(&Plan { goal: Goal::Reset, identity: "00".into(), name: "PC 1".into() }).unwrap();
            // as far as it got before the crash
            fs::rename(next.dir(), f.sub("apply").dir()).unwrap();
            for name in PARTS.iter().take(steps).filter(|n| **n != TRUST_DB) {
                fs::rename(f.sub("apply").file(name), f.file(name)).unwrap();
            }
            f.recover().unwrap();
            for name in PARTS {
                let expected = if name == TRUST_DB { "old" } else { "new" };
                assert_eq!(fs::read_to_string(f.file(name)).unwrap(), expected, "{name} after {steps}");
            }
            assert!(!f.is_removed() && !f.sub("apply").dir().exists() && f.plan().unwrap().is_none());
            f.recover().unwrap();
        }
    }

    #[test]
    fn a_half_made_next_has_no_plan() {
        let d = tempfile::tempdir().unwrap();
        let f = Folder::of(d.path(), ALEX).unwrap();
        let next = f.fresh_next().unwrap();
        put(&next, KEYS, "x");
        assert!(f.plan().unwrap().is_none() && !f.is_set_up());
        let plan = Plan { goal: Goal::Join, identity: "ab".into(), name: "PC 2".into() };
        f.save_plan(&plan).unwrap();
        assert_eq!(f.plan().unwrap(), Some(plan));
        assert!(!f.fresh_next().unwrap().file(KEYS).exists());
        f.drop_next().unwrap();
        f.drop_next().unwrap();
    }

    /// The game checks the same bytes against the same case.
    #[test]
    fn the_input_of_a_game_is_the_shared_case() {
        use base64::{engine::general_purpose::STANDARD as B64, Engine};
        let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../docs/social-e2ee/cases.json");
        let cases: serde_json::Value = serde_json::from_slice(&fs::read(path).unwrap()).unwrap();
        let field = |name: &str| cases["gameKeys"][name].as_str().unwrap();
        let key = |name: &str| Zeroizing::new(<[u8; 32]>::try_from(B64.decode(field(name)).unwrap()).unwrap());
        let made = input(&id(field("account")).unwrap(), &key("game"), &key("trust"));
        assert_eq!((made.len(), B64.encode(&*made).as_str()), (85, field("stdin")));
    }

    #[test]
    fn a_game_gets_the_keys_of_its_account_only() {
        let d = tempfile::tempdir().unwrap();
        assert!(for_game(d.path(), ALEX).is_none());
        if !secret::ENCRYPTS {
            return;
        }
        let f = Folder::of(d.path(), ALEX).unwrap();
        let keys = Keys::create(None);
        f.save_keys(&keys).unwrap();
        f.save_identity(&keys.launcher).unwrap();
        assert!(for_game(d.path(), ALEX).is_none(), "no database");
        put(&f, GAME_DB, "x");
        put(&f, TRUST_DB, "x");
        {
            let g = for_game(d.path(), ALEX).unwrap();
            assert_eq!(g.dir, f.dir());
            assert_eq!(g.input.len(), 85);
            assert_eq!(&g.input[..21], [&b"LE2K\x01"[..], &f.account()].concat());
            assert!(g.input[21..53] == keys.game[..] && g.input[53..] == keys.trust[..]);
        }
        assert!(for_game(d.path(), &"1".repeat(32)).is_none());
        f.removed().unwrap();
        assert!(for_game(d.path(), ALEX).is_none() && !f.file(IDENTITY).is_file());
    }
}
