//! The files of the end-to-end encryption of one account on this PC, in `e2ee/<account>/`:
//! `identity.bin` (only on a PC that manages the devices) and `keys.bin` are sealed by the system ([`crate::secret`]), the
//! databases `launcher.db`, `game.db` and `trust.db` are encrypted with the keys from `keys.bin`.
//!
//! What the server has not confirmed yet is made in `next/` and only counts after that. The change renames `next/` to
//! `apply/` and then moves file by file; after a crash [`Folder::recover`] finishes it, whichever step was the last.
//!
//! No private key of an identity disappears because of something the server says: one that loses its place stays sealed as
//! `identity.old`, until the player deletes it.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};

use serde::{Deserialize, Serialize};
use zeroize::Zeroizing;

use super::pc::Open;
use crate::fsutil::write_atomically;
use crate::secret::{self, E2EE_IDENTITY, E2EE_KEYS};

pub type Id = [u8; 16];
pub type Key = Zeroizing<[u8; 32]>;

pub const LAUNCHER_DB: &str = "launcher.db";
pub const GAME_DB: &str = "game.db";
pub const TRUST_DB: &str = "trust.db";
const IDENTITY: &str = "identity.bin";
/// Identities from before; a second one gets a number at the end.
const OLD: &str = "identity.old";
/// Folders with files that could not be read any more when new ones took their place.
const UNREADABLE: &str = "unreadable";
const KEYS: &str = "keys.bin";
const PLAN: &str = "plan.json";
/// The signed list does not have this PC any more.
const REMOVED: &str = "removed";
/// Let in with a code, and the player has not said yet that he typed it.
const JOINED: &str = "joined";
const FAMILIAR: &str = "familiar.json";
/// In this order they take their place: a game may still hold its database, then nothing has changed yet. The keys come
/// last.
const PARTS: [&str; 5] = [GAME_DB, LAUNCHER_DB, TRUST_DB, IDENTITY, KEYS];
const VERSION: u8 = 1;

/// One change of the files at a time, and none while a game starts with them. In it: what the chat leaves open between two
/// steps, because it takes many small ones.
static CHANGE: Mutex<Option<Open>> = Mutex::new(None);

/// Closes what the chat left open: from here on the files can be replaced.
pub fn lock() -> MutexGuard<'static, Option<Open>> {
    let mut open = lock_open();
    *open = None;
    open
}

/// For the chat, which goes on with what it left open.
pub fn lock_open() -> MutexGuard<'static, Option<Open>> {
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

/// The devices of the own signed lists that the player knows of, in hex. Nothing secret.
#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
pub struct Familiar {
    /// By the public key of the identity.
    pub seen: BTreeMap<String, BTreeSet<String>>,
    /// Let in by this PC and not in a list so far.
    pub expected: BTreeSet<String>,
    /// The file could not be read: then nobody counts as known just because he is there.
    pub lost: bool,
}

#[derive(Clone, PartialEq, Eq)]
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

    /// Encrypted files of messages, only so that they need not be loaded twice; they go with this folder.
    pub fn cache(&self) -> PathBuf {
        self.dir.join("files")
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

    pub fn is_joined(&self) -> bool {
        self.file(JOINED).is_file()
    }

    pub fn set_joined(&self, joined: bool) -> io::Result<()> {
        if joined { write_atomically(&self.file(JOINED), b"") } else { gone(fs::remove_file(self.file(JOINED))) }
    }

    pub fn familiar(&self) -> Familiar {
        let lost = Familiar { lost: true, ..Default::default() };
        match fs::read(self.file(FAMILIAR)) {
            Ok(raw) => serde_json::from_slice(&raw).unwrap_or(lost),
            Err(e) if e.kind() == io::ErrorKind::NotFound => Familiar::default(),
            Err(_) => lost,
        }
    }

    pub fn save_familiar(&self, f: &Familiar) -> io::Result<()> {
        write_atomically(&self.file(FAMILIAR), &serde_json::to_vec(f)?)
    }

    /// A new, empty `next/`. An identity in the old one stays as an old one.
    pub fn fresh_next(&self) -> io::Result<Self> {
        let next = self.next();
        self.drop_next()?;
        fs::create_dir_all(&next.dir)?;
        owner_only(&self.dir)?;
        Ok(next)
    }

    pub fn drop_next(&self) -> io::Result<()> {
        let next = self.next();
        // without a plan nobody was ever told about it
        if next.file(PLAN).is_file() {
            self.retire(&next.file(IDENTITY))?;
        }
        gone(fs::remove_dir_all(next.dir))
    }

    fn numbered(&self, name: &str) -> io::Result<Vec<PathBuf>> {
        let mut all = Vec::new();
        let entries = match fs::read_dir(&self.dir) {
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(all),
            r => r?,
        };
        for e in entries {
            let e = e?;
            if e.file_name().to_str().and_then(|n| n.strip_prefix(name)).is_some_and(|n| n.bytes().all(|b| b.is_ascii_digit())) {
                all.push(e.path());
            }
        }
        Ok(all)
    }

    fn free(&self, name: &str) -> PathBuf {
        let numbers = std::iter::once(String::new()).chain((2u32..).map(|n| n.to_string()));
        numbers.map(|n| self.file(&format!("{name}{n}"))).find(|f| !f.exists()).expect("endless")
    }

    /// Keeps the identity in `file` as an old one, also when it cannot be read just now. Twice the same is not needed.
    fn retire(&self, file: &Path) -> io::Result<()> {
        if !file.is_file() {
            return Ok(());
        }
        let known = self.seed(file).ok().flatten().is_some_and(|seed| {
            let present = Some(self.file(IDENTITY)).filter(|f| f != file);
            let others = self.numbered(OLD).unwrap_or_default().into_iter().chain(present);
            others.into_iter().any(|f| self.seed(&f).ok().flatten().is_some_and(|other| other == seed))
        });
        if known { fs::remove_file(file) } else { fs::rename(file, self.free(OLD)) }
    }

    /// The present identity becomes an old one, unless `from` has the same.
    fn make_room(&self, from: &Self) -> io::Result<()> {
        let new = from.identity().ok().flatten();
        let same = new.is_some_and(|new| self.identity().ok().flatten().is_some_and(|present| present == new));
        if same { Ok(()) } else { self.retire(&self.file(IDENTITY)) }
    }

    /// The old identities that can be read.
    pub fn old_identities(&self) -> io::Result<Vec<Key>> {
        Ok(self.numbered(OLD)?.iter().filter_map(|f| self.seed(f).ok().flatten()).collect())
    }

    pub fn has_old(&self) -> bool {
        self.numbered(OLD).is_ok_and(|all| !all.is_empty())
    }

    /// Only when the player was told and wants it.
    pub fn forget_old(&self) -> io::Result<()> {
        self.numbered(OLD)?.iter().try_for_each(|f| gone(fs::remove_file(f)))?;
        self.forget_unreadable()
    }

    /// No identity is among them.
    pub fn forget_unreadable(&self) -> io::Result<()> {
        self.numbered(UNREADABLE)?.iter().try_for_each(|d| gone(fs::remove_dir_all(d)))
    }

    /// Before `next/` takes the place of files that cannot be read: they stay under another name. `keys.bin` goes last,
    /// after a crash the rest follows.
    pub fn set_aside(&self) -> io::Result<()> {
        let next = self.next();
        if self.identity().is_err() || next.file(IDENTITY).exists() {
            self.make_room(&next)?;
        }
        let to = self.free(UNREADABLE);
        for name in PARTS.iter().filter(|n| **n != IDENTITY && next.file(n).exists() && self.file(n).exists()) {
            fs::create_dir_all(&to)?;
            gone(fs::rename(self.file(&format!("{name}-journal")), to.join(format!("{name}-journal"))))?;
            fs::rename(self.file(name), to.join(name))?;
        }
        Ok(())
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

    /// `seed`: the private key of the identity. Another one that is here stays as an old one.
    pub fn save_identity(&self, seed: &Key) -> io::Result<()> {
        if self.identity().ok().flatten().is_some_and(|present| present == *seed) {
            return Ok(());
        }
        self.retire(&self.file(IDENTITY))?;
        let mut out = Zeroizing::new(Vec::with_capacity(49));
        out.push(VERSION);
        out.extend_from_slice(&self.account);
        out.extend_from_slice(&seed[..]);
        secret::save(&self.file(IDENTITY), &E2EE_IDENTITY, &out)
    }

    pub fn identity(&self) -> io::Result<Option<Key>> {
        self.seed(&self.file(IDENTITY))
    }

    fn seed(&self, file: &Path) -> io::Result<Option<Key>> {
        let Some(raw) = secret::load(file, &E2EE_IDENTITY)? else { return Ok(None) };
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
                if name == IDENTITY {
                    self.make_room(&from)?;
                }
                // the journal of the old database would be played into the new one
                gone(fs::remove_file(self.file(&format!("{name}-journal"))))?;
                fs::rename(from.file(name), self.file(name))?;
            }
        }
        // back to an old one: it is not an old one any more
        if let Ok(Some(present)) = self.identity() {
            for f in self.numbered(OLD)? {
                if self.seed(&f).ok().flatten().is_some_and(|old| old == present) {
                    gone(fs::remove_file(f))?;
                }
            }
        }
        gone(fs::remove_file(self.file(REMOVED)))?;
        fs::remove_dir_all(from.dir)
    }

    /// This PC is none of the devices any more: it does not manage them, and a game gets no keys. The identity stays,
    /// since whoever signed that may have stolen it from another PC.
    pub fn removed(&self) -> io::Result<()> {
        write_atomically(&self.file(REMOVED), b"")
    }

    /// The player gives this PC up: all identities leave it.
    pub fn leave(&self) -> io::Result<()> {
        self.removed()?;
        self.set_joined(false)?;
        gone(fs::remove_file(self.file(FAMILIAR)))?;
        gone(fs::remove_file(self.file(IDENTITY)))?;
        self.forget_old()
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
    /// For its standard input: `LE2K`, 1, the account, the keys of `game.db` and `trust.db`. None without the library:
    /// nobody would take them from there but some mod.
    pub input: Option<Zeroizing<Vec<u8>>>,
    /// Keep until the game counts as running: its files stay in place so long.
    _lock: MutexGuard<'static, Option<Open>>,
}

/// None: nothing is set up for the account here, or it cannot be read. The game then starts without encryption.
/// `library`: the game gets the library that uses the keys.
pub fn for_game(data: &Path, uuid: &str, library: bool) -> Option<ForGame> {
    let folder = Folder::of(data, uuid)?;
    let lock = lock();
    let keys = folder.recover().and_then(|()| folder.keys()).unwrap_or_else(|e| {
        log::warn!("The game starts without its encryption keys: {}", e.kind());
        None
    })?;
    if folder.is_removed() || !folder.file(GAME_DB).is_file() || !folder.file(TRUST_DB).is_file() {
        return None;
    }
    let input = library.then(|| input(&folder.account, &keys.game, &keys.trust));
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
        if !secret::encrypts() {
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
        assert!(for_game(d.path(), ALEX, true).is_none());
        if !secret::encrypts() {
            return;
        }
        let f = Folder::of(d.path(), ALEX).unwrap();
        let keys = Keys::create(None);
        f.save_keys(&keys).unwrap();
        f.save_identity(&keys.launcher).unwrap();
        assert!(for_game(d.path(), ALEX, true).is_none(), "no database");
        put(&f, GAME_DB, "x");
        put(&f, TRUST_DB, "x");
        {
            let g = for_game(d.path(), ALEX, true).unwrap();
            assert_eq!(g.dir, f.dir());
            let input = g.input.as_ref().unwrap();
            assert_eq!(input.len(), 85);
            assert_eq!(&input[..21], [&b"LE2K\x01"[..], &f.account()].concat());
            assert!(input[21..53] == keys.game[..] && input[53..] == keys.trust[..]);
        }
        {
            let g = for_game(d.path(), ALEX, false).unwrap();
            assert!(g.input.is_none() && g.dir == f.dir(), "a build without the library: it can say why, but gets no key");
        }
        assert!(for_game(d.path(), &"1".repeat(32), true).is_none());
        f.removed().unwrap();
        assert!(for_game(d.path(), ALEX, true).is_none() && f.file(IDENTITY).is_file(), "only the player deletes the identity");
        f.leave().unwrap();
        assert!(!f.file(IDENTITY).is_file());
    }

    #[test]
    fn an_identity_that_loses_its_place_stays() {
        if !secret::encrypts() {
            return;
        }
        let d = tempfile::tempdir().unwrap();
        let f = Folder::of(d.path(), ALEX).unwrap();
        let seed = |n: u8| Zeroizing::new([n; 32]);
        let old = || {
            let mut all: Vec<u8> = f.old_identities().unwrap().iter().map(|k| k[0]).collect();
            all.sort_unstable();
            all
        };
        let plan = Plan { goal: Goal::Reset, identity: "00".into(), name: "PC".into() };
        assert!(old().is_empty() && !f.has_old());
        f.save_identity(&seed(1)).unwrap();
        f.save_identity(&seed(1)).unwrap();
        assert!(!f.has_old(), "the same one");
        // taken over
        f.fresh_next().unwrap().save_identity(&seed(2)).unwrap();
        f.save_plan(&plan).unwrap();
        f.apply().unwrap();
        assert!(*f.identity().unwrap().unwrap() == [2; 32] && old() == [1]);
        f.fresh_next().unwrap().save_identity(&seed(2)).unwrap();
        f.save_plan(&plan).unwrap();
        f.apply().unwrap();
        assert!(*f.identity().unwrap().unwrap() == [2; 32] && old() == [1], "the same one, for new devices");
        // back and forth
        for (n, before) in [(1, 2), (2, 1)] {
            f.fresh_next().unwrap().save_identity(&seed(n)).unwrap();
            f.save_plan(&plan).unwrap();
            f.apply().unwrap();
            assert!(*f.identity().unwrap().unwrap() == [n; 32] && old() == [before]);
        }
        // typed in, given up, replaced by another plan
        f.save_identity(&seed(3)).unwrap();
        f.fresh_next().unwrap().save_identity(&seed(4)).unwrap();
        f.save_plan(&plan).unwrap();
        f.drop_next().unwrap();
        f.fresh_next().unwrap().save_identity(&seed(5)).unwrap();
        f.save_plan(&plan).unwrap();
        f.fresh_next().unwrap().save_identity(&seed(6)).unwrap();
        f.drop_next().unwrap();
        assert_eq!(old(), [1, 2, 4, 5], "6 had no plan yet: nobody ever heard of it");
        // the same one again needs no second copy
        f.fresh_next().unwrap().save_identity(&seed(3)).unwrap();
        f.save_plan(&plan).unwrap();
        f.drop_next().unwrap();
        assert_eq!(old(), [1, 2, 4, 5]);
        f.forget_old().unwrap();
        assert!(!f.has_old() && f.identity().unwrap().is_some());
    }

    #[test]
    fn unreadable_files_are_set_aside() {
        let d = tempfile::tempdir().unwrap();
        let f = Folder::of(d.path(), ALEX).unwrap();
        for name in PARTS {
            put(&f, name, "broken");
        }
        let next = f.fresh_next().unwrap();
        for name in [KEYS, LAUNCHER_DB, GAME_DB] {
            put(&next, name, "new");
        }
        f.set_aside().unwrap();
        assert!(!f.is_set_up() && f.file(TRUST_DB).is_file(), "what nothing replaces stays");
        assert_eq!(fs::read_to_string(f.file(OLD)).unwrap(), "broken");
        for name in [KEYS, LAUNCHER_DB, GAME_DB] {
            assert_eq!(fs::read_to_string(f.file(UNREADABLE).join(name)).unwrap(), "broken");
        }
        f.save_plan(&Plan { goal: Goal::Join, identity: "00".into(), name: "PC".into() }).unwrap();
        f.apply().unwrap();
        assert_eq!(fs::read_to_string(f.file(KEYS)).unwrap(), "new");
    }
}
