//! Notes and tags for friends and the names of folders: one file per account, `social/<uuid>.json` in the data folder of
//! the launcher. The game uses the same file (`dev.lumora.social.LocalNotes`), so both follow `docs/social-notes/README.md`
//! and are checked with the examples there: a lock file while writing, only the own change goes on top of what the file
//! says now, unknown fields stay, a file of a newer version is only read. Nothing of it ever goes to a server, into a log
//! or into a diagnostics package.

use std::collections::{BTreeMap, HashMap};
use std::fs::{self, OpenOptions};
use std::io::{self, ErrorKind, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};
use std::time::{Duration, Instant, SystemTime};

use serde::Serialize;
use serde_json::{json, Map, Value};

use super::model::{num, Deletion};
use super::rules;
use crate::UiError;

const SCHEMA: i64 = 1;
const FILE_MAX: usize = 1 << 20;
const LOCK_WAIT: Duration = Duration::from_secs(2);
const LOCK_RETRY: Duration = Duration::from_millis(25);
/// A lock this old belongs to a program that crashed.
const LOCK_ORPHANED: Duration = Duration::from_secs(10);
/// An account that was to be deleted and never signed in again: after this time its notes go without asking the server.
const FORGET_AFTER: i64 = 30 * 86_400_000;

/// What the server says about the deletion of an account.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Said {
    Due(Deletion),
    /// None is asked for: never was, was taken back, or is done and this is a new account.
    Stays,
    Deleted,
}

/// One change of the player. Only this goes into the file, whatever else happened to it meanwhile.
#[derive(Clone, Debug, PartialEq)]
pub enum Change {
    Note { uuid: String, text: String },
    Tags { uuid: String, tags: Vec<String> },
    Folder { id: u32, name: String },
}

impl Change {
    fn same_place(&self, o: &Change) -> bool {
        match (self, o) {
            (Change::Note { uuid: a, .. }, Change::Note { uuid: b, .. }) => a == b,
            (Change::Tags { uuid: a, .. }, Change::Tags { uuid: b, .. }) => a == b,
            (Change::Folder { id: a, .. }, Change::Folder { id: b, .. }) => a == b,
            _ => false,
        }
    }

    /// Texts as they may be in the file.
    fn cleaned(self) -> Self {
        match self {
            Change::Note { uuid, text } => Change::Note { uuid, text: rules::clean(&text, rules::NOTE_MAX, true) },
            Change::Tags { uuid, tags } => Change::Tags { uuid, tags: clean_tags(tags.iter().map(String::as_str)) },
            Change::Folder { id, name } => Change::Folder { id, name: rules::clean(&name, rules::FOLDER_NAME_MAX, false) },
        }
    }

    fn apply(&self, root: &mut Map<String, Value>) {
        let (list, entry, field, value) = match self {
            Change::Note { uuid, text } => ("friends", uuid.clone(), "note", (!text.is_empty()).then(|| json!(text))),
            Change::Tags { uuid, tags } => ("friends", uuid.clone(), "tags", (!tags.is_empty()).then(|| json!(tags))),
            Change::Folder { id, name } => ("folders", id.to_string(), "name", (!name.is_empty()).then(|| json!(name))),
        };
        if let Some(v) = value {
            object(object(root, list), &entry).insert(field.into(), v);
            return;
        }
        let Some(list) = root.get_mut(list).and_then(Value::as_object_mut) else { return };
        let Some(o) = list.get_mut(&entry).and_then(Value::as_object_mut) else { return };
        if o.remove(field).is_some() && o.is_empty() {
            list.remove(&entry);
        }
    }
}

fn object<'a>(o: &'a mut Map<String, Value>, key: &str) -> &'a mut Map<String, Value> {
    let v = o.entry(key).or_insert_with(|| json!({}));
    if !v.is_object() {
        *v = json!({});
    }
    v.as_object_mut().expect("just made an object")
}

fn clean_tags<'a>(tags: impl Iterator<Item = &'a str>) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for t in tags.map(|t| rules::clean(t, rules::TAG_MAX, false)) {
        if !t.is_empty() && out.len() < rules::TAGS_MAX && !out.iter().any(|o| o.to_lowercase() == t.to_lowercase()) {
            out.push(t);
        }
    }
    out
}

#[derive(Clone, Debug, Default, PartialEq, Serialize)]
pub struct Note {
    pub note: String,
    pub tags: Vec<String>,
}

/// What the page shows.
#[derive(Clone, Debug, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct View {
    pub revision: u64,
    pub friends: BTreeMap<String, Note>,
    pub folders: BTreeMap<String, String>,
    /// Changes that are not in the file yet: another program holds it, or it cannot be written.
    pub waiting: bool,
    /// Written by a newer version, or too large: nothing here may change it.
    pub read_only: bool,
    /// The file is there but cannot be read right now.
    pub unreadable: bool,
}

type Stamp = Option<(SystemTime, u64)>;

#[derive(Default)]
struct Book {
    data: Map<String, Value>,
    stamp: Stamp,
    read: bool,
    revision: u64,
    pending: Vec<Change>,
    read_only: bool,
    unreadable: bool,
}

impl Book {
    /// What is pending together with `changes`, if the file has room for it.
    fn with(&self, changes: Vec<Change>) -> Result<Vec<Change>, UiError> {
        let mut pending = self.pending.clone();
        for change in changes.into_iter().map(Change::cleaned) {
            pending.retain(|p| !p.same_place(&change));
            pending.push(change);
        }
        let mut all = self.data.clone();
        pending.iter().for_each(|c| c.apply(&mut all));
        if serde_json::to_vec(&all).map_or(0, |v| v.len()) + 64 > FILE_MAX {
            return Err(UiError { key: "social.notes.full".into(), args: Vec::new() });
        }
        Ok(pending)
    }
}

pub struct Notes {
    dir: PathBuf,
    books: Mutex<HashMap<String, Book>>,
}

enum Content {
    Good(Map<String, Value>),
    ReadOnly(Map<String, Value>),
    Corrupt,
}

fn stamp(file: &Path) -> io::Result<Stamp> {
    match fs::metadata(file) {
        Ok(m) => Ok(Some((m.modified()?, m.len()))),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e),
    }
}

fn read(file: &Path) -> io::Result<Content> {
    let mut raw = Vec::new();
    match fs::File::open(file) {
        Ok(f) => f.take(FILE_MAX as u64 + 1).read_to_end(&mut raw)?,
        Err(e) if e.kind() == ErrorKind::NotFound => return Ok(Content::Good(Map::new())),
        Err(e) => return Err(e),
    };
    if raw.len() > FILE_MAX {
        return Ok(Content::ReadOnly(Map::new()));
    }
    let json = raw.strip_prefix(b"\xEF\xBB\xBF").unwrap_or(&raw);
    let Ok(Value::Object(o)) = serde_json::from_slice(json) else { return Ok(Content::Corrupt) };
    // anything else than a number is from a version nobody knows here
    let ours = o.get("schema").is_none_or(|s| s.as_f64().is_some_and(|n| n.trunc() <= SCHEMA as f64));
    Ok(if ours { Content::Good(o) } else { Content::ReadOnly(o) })
}

fn random() -> String {
    format!("{:032x}", rand::random::<u128>())
}

/// The lock file: whoever creates it may write. Its content says who that is. No lock of the operating system, as Java
/// and Rust use different ones on Linux and macOS.
struct Lock {
    file: PathBuf,
    mine: String,
}

impl Lock {
    /// None when somebody else holds it for too long.
    fn take(file: PathBuf) -> io::Result<Option<Self>> {
        let mine = random();
        let end = Instant::now() + LOCK_WAIT;
        loop {
            match OpenOptions::new().write(true).create_new(true).open(&file) {
                Ok(mut f) => {
                    let lock = Self { file, mine };
                    if let Err(e) = f.write_all(lock.mine.as_bytes()).and_then(|()| f.sync_all()) {
                        drop(f);
                        let _ = fs::remove_file(&lock.file);
                        return Err(e);
                    }
                    return Ok(Some(lock));
                }
                Err(e) if e.kind() == ErrorKind::AlreadyExists => Self::free_orphaned(&file, &mine),
                // Windows: the lock is just being deleted
                Err(e) if e.kind() == ErrorKind::PermissionDenied && Instant::now() < end => {}
                Err(e) => return Err(e),
            }
            if Instant::now() >= end {
                return Ok(None);
            }
            std::thread::sleep(LOCK_RETRY);
        }
    }

    /// Moves an old lock away; of several programs only one can. One that is not the old lock any more goes back.
    fn free_orphaned(file: &Path, mine: &str) {
        let old = || {
            let at = fs::metadata(file).and_then(|m| m.modified()).ok()?;
            let age = SystemTime::now().duration_since(at).unwrap_or_else(|e| e.duration());
            (age > LOCK_ORPHANED).then(|| fs::read(file).ok())?
        };
        let Some(owner) = old() else { return };
        let aside = file.with_extension(format!("{mine}.tmp"));
        if fs::rename(file, &aside).is_err() {
            return;
        }
        if fs::read(&aside).is_ok_and(|now| now != owner) {
            let _ = fs::hard_link(&aside, file);
        }
        let _ = fs::remove_file(&aside);
    }

    fn held(&self) -> bool {
        fs::read(&self.file).is_ok_and(|c| c == self.mine.as_bytes())
    }
}

impl Drop for Lock {
    fn drop(&mut self) {
        if self.held() {
            let _ = fs::remove_file(&self.file);
        }
    }
}

/// A file somebody else is just reading (a virus scanner) cannot be replaced for a moment on Windows.
fn replace(from: &Path, to: &Path) -> io::Result<()> {
    let mut tries = 0;
    loop {
        match fs::rename(from, to) {
            Err(e) if e.kind() == ErrorKind::PermissionDenied && tries < 10 => tries += 1,
            r => return r,
        }
        std::thread::sleep(LOCK_RETRY);
    }
}

impl Notes {
    pub fn new(dir: PathBuf) -> Self {
        Self { dir, books: Mutex::default() }
    }

    fn books(&self) -> MutexGuard<'_, HashMap<String, Book>> {
        self.books.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn file(&self, uuid: &str) -> PathBuf {
        self.dir.join(format!("{uuid}.json"))
    }

    /// What is known about the friends of `uuid`; None if that is still `seen`. Looks for changes of the game and tries
    /// again to write what is waiting. May take two seconds.
    pub fn view(&self, uuid: &str, seen: Option<u64>) -> Option<View> {
        let mut books = self.books();
        let book = books.entry(uuid.into()).or_default();
        self.refresh(uuid, book);
        if !book.pending.is_empty() {
            self.write(uuid, book);
        }
        (seen != Some(book.revision)).then(|| book.view())
    }

    /// Whether there is room for the changes; changes nothing.
    pub fn fits(&self, uuid: &str, changes: Vec<Change>) -> Result<(), UiError> {
        let mut books = self.books();
        let book = books.entry(uuid.into()).or_default();
        self.refresh(uuid, book);
        book.with(changes).map(|_| ())
    }

    /// Changes the file, or remembers the changes until that is possible.
    pub fn change(&self, uuid: &str, changes: Vec<Change>) -> Result<View, UiError> {
        let mut books = self.books();
        let book = books.entry(uuid.into()).or_default();
        self.refresh(uuid, book);
        book.pending = book.with(changes)?;
        book.revision += 1;
        self.write(uuid, book);
        Ok(book.view())
    }

    fn refresh(&self, uuid: &str, book: &mut Book) {
        let file = self.file(uuid);
        // first: a change right after it is noticed the next time
        let found = stamp(&file).and_then(|now| {
            let same = book.read && now == book.stamp && !book.unreadable;
            Ok((now, if same { None } else { Some(read(&file)?) }))
        });
        match found {
            Ok((_, None)) => {}
            Ok((now, Some(content))) => {
                let (data, read_only) = match content {
                    Content::Good(o) => (o, false),
                    Content::ReadOnly(o) => (o, true),
                    // moved away only when something is written; until then nothing is lost
                    Content::Corrupt => (std::mem::take(&mut book.data), false),
                };
                book.revision += 1;
                (book.data, book.read_only, book.stamp, book.read, book.unreadable) = (data, read_only, now, true, false);
            }
            Err(e) => {
                if !book.unreadable {
                    log::warn!("Notes for friends: not readable: {}", e.kind());
                    book.unreadable = true;
                    book.revision += 1;
                }
            }
        }
    }

    /// Writes what is pending; it stays pending when that does not work now.
    fn write(&self, uuid: &str, book: &mut Book) {
        if book.read_only {
            return;
        }
        match self.try_write(uuid, book) {
            Ok(true) => {
                book.pending.clear();
                book.unreadable = false;
                book.revision += 1;
            }
            Ok(false) => log::info!("Notes for friends: the file is in use or read only"),
            Err(e) => log::warn!("Notes for friends: not saved: {}", e.kind()),
        }
    }

    /// Files of a crash in the middle of writing. Only with the lock.
    fn clean_up(&self, uuid: &str) {
        for e in fs::read_dir(&self.dir).into_iter().flatten().flatten() {
            let name = e.file_name().to_string_lossy().into_owned();
            if name.starts_with(&format!("{uuid}.json.")) && name.ends_with(".tmp") {
                let _ = fs::remove_file(e.path());
            }
        }
    }

    fn try_write(&self, uuid: &str, book: &mut Book) -> io::Result<bool> {
        fs::create_dir_all(&self.dir)?;
        let Some(lock) = Lock::take(self.dir.join(format!("{uuid}.json.lock")))? else { return Ok(false) };
        self.clean_up(uuid);
        let file = self.file(uuid);
        let mut data = match read(&file)? {
            Content::Good(o) => o,
            Content::ReadOnly(o) => {
                // the game was updated meanwhile
                (book.data, book.read_only) = (o, true);
                book.revision += 1;
                return Ok(false);
            }
            Content::Corrupt => {
                let now = crate::game::stats::now_millis();
                fs::rename(&file, self.dir.join(format!("{uuid}.json.corrupt-{now}")))?;
                log::warn!("Notes for friends: the file was damaged and is kept as .corrupt-{now}");
                Map::new()
            }
        };
        let before = data.clone();
        book.pending.iter().for_each(|c| c.apply(&mut data));
        if data == before {
            (book.data, book.read, book.stamp) = (data, true, stamp(&file)?);
            return Ok(true);
        }
        data.insert("schema".into(), json!(SCHEMA));
        let raw = serde_json::to_vec(&data)?;
        if raw.len() > FILE_MAX {
            return Err(io::Error::from(ErrorKind::FileTooLarge));
        }
        let tmp = self.dir.join(format!("{uuid}.json.{}.tmp", random()));
        let written = (|| {
            let mut f = OpenOptions::new().write(true).create_new(true).open(&tmp)?;
            f.write_all(&raw)?;
            f.sync_all()?;
            drop(f);
            if !lock.held() {
                return Ok(false); // it took so long that somebody else took over
            }
            replace(&tmp, &file)?;
            Ok(true)
        })();
        if !matches!(written, Ok(true)) {
            let _ = fs::remove_file(&tmp);
            return written;
        }
        (book.data, book.read, book.stamp) = (data, true, stamp(&file).unwrap_or(None));
        Ok(true)
    }

    // ---- deletion of the account

    fn due_file(&self, uuid: &str) -> PathBuf {
        self.dir.join(format!("{uuid}.deletion"))
    }

    /// When the account is to be deleted, as far as this computer knows.
    fn due(&self, uuid: &str) -> Option<i64> {
        let raw = fs::read(self.due_file(uuid)).ok()?;
        serde_json::from_slice::<Value>(&raw).ok().map(|o| num(&o, "due")).filter(|d| *d > 0)
    }

    /// Follows what the server says. True: the deletion that was asked for is over, and only the server knows whether
    /// this is a new account ([`Notes::settle`]).
    pub fn said(&self, uuid: &str, said: Said, now: i64) -> bool {
        match (said, self.due(uuid)) {
            (Said::Due(d), known) => {
                if known != Some(d.due) {
                    if let Err(e) = crate::fsutil::write_atomically(&self.due_file(uuid), json!({"due": d.due}).to_string().as_bytes()) {
                        log::warn!("Notes for friends: deletion not remembered: {}", e.kind());
                    }
                }
                false
            }
            (Said::Deleted, _) => {
                self.forget(uuid);
                false
            }
            (Said::Stays, None) => false,
            (Said::Stays, Some(due)) if now < due => {
                let _ = fs::remove_file(self.due_file(uuid));
                false
            }
            (Said::Stays, Some(_)) => true,
        }
    }

    /// `first_seen`: since when the server knows the account; one from after the deletion is a new one.
    pub fn settle(&self, uuid: &str, first_seen: i64) {
        let Some(due) = self.due(uuid).filter(|_| first_seen > 0) else { return };
        if first_seen >= due {
            self.forget(uuid);
        } else {
            let _ = fs::remove_file(self.due_file(uuid));
        }
    }

    /// Accounts deleted long ago that nobody signed in with again. `active` is asked about at the server.
    pub fn sweep(&self, active: Option<&str>, now: i64) {
        for e in fs::read_dir(&self.dir).into_iter().flatten().flatten() {
            let name = e.file_name().to_string_lossy().into_owned();
            let Some(uuid) = name.strip_suffix(".deletion").and_then(rules::uuid) else { continue };
            if active != Some(uuid.as_str()) && self.due(&uuid).is_some_and(|due| now - due > FORGET_AFTER) {
                self.forget(&uuid);
            }
        }
    }

    /// Deletes everything about the account on this computer, also kept damaged files.
    fn forget(&self, uuid: &str) {
        // held to the end: the page must not write in between
        let mut books = self.books();
        books.remove(uuid);
        if !self.dir.is_dir() {
            return;
        }
        let own_lock = format!("{uuid}.json.lock");
        let lock = Lock::take(self.dir.join(&own_lock)).ok().flatten();
        let mut left = usize::from(lock.is_none());
        for e in fs::read_dir(&self.dir).into_iter().flatten().flatten().filter(|_| lock.is_some()) {
            let name = e.file_name().to_string_lossy().into_owned();
            if name.starts_with(&format!("{uuid}.json")) && name != own_lock && fs::remove_file(e.path()).is_err() {
                left += 1;
            }
        }
        // the note of the deletion last: with it the next start tries again
        if left == 0 {
            let _ = fs::remove_file(self.due_file(uuid));
            log::info!("Notes for friends: deleted with the account");
        } else {
            log::warn!("Notes for friends: files of the deleted account stay for now");
        }
    }
}

impl Book {
    fn view(&self) -> View {
        let mut data = self.data.clone();
        self.pending.iter().for_each(|c| c.apply(&mut data));
        let entries = |key: &str| data.get(key).and_then(Value::as_object).into_iter().flatten();
        let text = |o: &Value, key: &str, max: usize, lines: bool| {
            rules::clean(o.get(key).and_then(Value::as_str).unwrap_or(""), max, lines)
        };
        let friends = entries("friends").filter_map(|(k, o)| {
            let tags = o.get("tags").and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str);
            let n = Note { note: text(o, "note", rules::NOTE_MAX, true), tags: clean_tags(tags) };
            let uuid = rules::uuid(k).filter(|u| u == k)?;
            (n != Note::default()).then_some((uuid, n))
        });
        let folders = entries("folders").filter_map(|(k, o)| {
            let id = rules::folder_id(k.parse().ok()?)?.to_string();
            let name = text(o, "name", rules::FOLDER_NAME_MAX, false);
            (id == *k && !name.is_empty()).then_some((id, name))
        });
        View {
            revision: self.revision,
            friends: friends.collect(),
            folders: folders.collect(),
            waiting: !self.pending.is_empty(),
            read_only: self.read_only,
            unreadable: self.unreadable,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const ME: &str = "0000000000000000000000000000000a";
    const ALEX: &str = "0123456789abcdef0123456789abcdef";

    fn note(text: &str) -> Vec<Change> {
        vec![Change::Note { uuid: ALEX.into(), text: text.into() }]
    }

    fn files(dir: &Path) -> Vec<String> {
        let mut l: Vec<String> = fs::read_dir(dir).unwrap().map(|e| e.unwrap().file_name().to_string_lossy().into_owned()).collect();
        l.sort();
        l
    }

    /// The same examples as `LocalNotesTest` in Java.
    #[test]
    fn keeps_to_the_rules_shared_with_the_game() {
        let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../docs/social-notes/cases.json");
        let cases: Vec<Value> = serde_json::from_slice(&fs::read(path).unwrap()).unwrap();
        assert!(cases.len() >= 15);
        for case in cases {
            let name = case["name"].as_str().unwrap();
            let d = tempfile::tempdir().unwrap();
            let file = d.path().join(format!("{ME}.json"));
            let before = case["before"].as_str();
            if let Some(b) = before {
                fs::write(&file, b).unwrap();
            }
            let changes = case["changes"].as_array().unwrap().iter().map(|c| {
                let friend = || c["friend"].as_str().unwrap().to_string();
                if let Some(text) = c["note"].as_str() {
                    Change::Note { uuid: friend(), text: text.into() }
                } else if let Some(tags) = c["tags"].as_array() {
                    Change::Tags { uuid: friend(), tags: tags.iter().map(|t| t.as_str().unwrap().into()).collect() }
                } else {
                    Change::Folder { id: c["folder"].as_u64().unwrap() as u32, name: c["name"].as_str().unwrap().into() }
                }
            });
            let view = Notes::new(d.path().into()).change(ME, changes.collect()).unwrap();
            assert_eq!(json!({"friends": view.friends, "folders": view.folders}), case["view"], "{name}: view");
            let read_only = case["result"] == "read_only";
            assert_eq!((view.read_only, view.waiting, view.unreadable), (read_only, read_only, false), "{name}: result");
            match case.get("after") {
                Some(after) => assert_eq!(serde_json::from_slice::<Value>(&fs::read(&file).unwrap()).unwrap(), *after, "{name}: file"),
                None => assert_eq!(fs::read_to_string(&file).ok().as_deref(), before, "{name}: file unchanged"),
            }
            let aside: Vec<String> = files(d.path()).into_iter().filter(|f| f.contains(".corrupt-")).collect();
            assert_eq!(aside.len(), usize::from(case["corrupt"] == true), "{name}: kept aside");
            for a in aside {
                assert_eq!(fs::read_to_string(d.path().join(a)).ok().as_deref(), before, "{name}");
            }
            assert!(!files(d.path()).iter().any(|f| f.ends_with(".lock") || f.ends_with(".tmp")), "{name}: left over");
        }
    }

    #[test]
    fn changes_of_the_game_are_seen_and_kept() {
        let d = tempfile::tempdir().unwrap();
        let (launcher, game) = (Notes::new(d.path().into()), Notes::new(d.path().into()));
        let first = launcher.view(ME, None).unwrap();
        assert!(first.friends.is_empty() && files(d.path()).is_empty(), "looking creates nothing");
        assert!(launcher.view(ME, Some(first.revision)).is_none(), "nothing new");
        game.change(ME, vec![Change::Tags { uuid: ALEX.into(), tags: vec!["PvP".into()] }]).unwrap();
        let seen = launcher.view(ME, Some(first.revision)).unwrap();
        assert_eq!(seen.friends[ALEX].tags, ["PvP"]);
        launcher.change(ME, note("Hallo")).unwrap();
        let both = Notes::new(d.path().into()).view(ME, None).unwrap();
        assert_eq!(both.friends[ALEX], Note { note: "Hallo".into(), tags: vec!["PvP".into()] });
    }

    #[test]
    fn nobody_writes_without_the_lock() {
        let d = tempfile::tempdir().unwrap();
        let lock = d.path().join(format!("{ME}.json.lock"));
        fs::write(&lock, "somebody else").unwrap();
        let n = Notes::new(d.path().into());
        let v = n.change(ME, note("wartet")).unwrap();
        assert_eq!((v.waiting, v.friends[ALEX].note.as_str()), (true, "wartet"));
        assert!(!d.path().join(format!("{ME}.json")).exists());
        assert_eq!(fs::read_to_string(&lock).unwrap(), "somebody else");
        // the other program crashed: an old lock counts no longer
        let long_ago = SystemTime::now() - Duration::from_secs(60);
        fs::File::options().write(true).open(&lock).unwrap().set_modified(long_ago).unwrap();
        let v = n.view(ME, Some(v.revision)).unwrap();
        assert!(!v.waiting);
        assert_eq!(files(d.path()), [format!("{ME}.json")]);
    }

    #[test]
    fn many_programs_at_once_lose_nothing() {
        let d = tempfile::tempdir().unwrap();
        let writers: Vec<_> = (1..=4u32)
            .map(|w| {
                let n = Notes::new(d.path().into());
                std::thread::spawn(move || {
                    for i in 0..5 {
                        let mut v = n.change(ME, vec![Change::Folder { id: w * 10 + i, name: format!("Ordner {w}.{i}") }]).unwrap();
                        while v.waiting {
                            v = n.view(ME, None).unwrap();
                        }
                    }
                })
            })
            .collect();
        writers.into_iter().for_each(|w| w.join().unwrap());
        assert_eq!(Notes::new(d.path().into()).view(ME, None).unwrap().folders.len(), 20);
    }

    #[test]
    fn too_much_is_refused() {
        let d = tempfile::tempdir().unwrap();
        let file = d.path().join(format!("{ME}.json"));
        fs::write(&file, json!({"schema": 1, "newer": "x".repeat(FILE_MAX - 60)}).to_string()).unwrap();
        let n = Notes::new(d.path().into());
        assert_eq!(n.change(ME, note(&"y".repeat(400))).unwrap_err().key, "social.notes.full");
        assert!(!n.view(ME, None).unwrap().waiting);
        let folder = |name: &str| vec![Change::Folder { id: u32::MAX, name: name.into() }];
        assert_eq!(n.fits(ME, folder("Bauen")).unwrap_err().key, "social.notes.full");
        assert!(n.fits(ALEX, folder("Bauen")).is_ok());
        assert!(n.view(ALEX, None).unwrap().folders.is_empty() && files(d.path()).len() == 1, "asking changes nothing");
    }

    #[test]
    fn notes_go_with_the_account_but_not_before() {
        let d = tempfile::tempdir().unwrap();
        let n = Notes::new(d.path().into());
        let name = format!("{ME}.json");
        let other = "0000000000000000000000000000000b";
        n.change(other, note("bleibt")).unwrap();
        n.change(ME, note("x")).unwrap();
        fs::write(d.path().join(format!("{name}.corrupt-5")), "kaputt").unwrap();
        let due = Said::Due(Deletion { requested: 1, due: 100 });
        assert!(!n.said(ME, due, 10) && n.due(ME) == Some(100));
        assert!(!n.said(ME, Said::Stays, 50) && n.due(ME).is_none(), "taken back in time");
        n.said(ME, due, 10);
        assert!(n.said(ME, Said::Stays, 101), "over: only the server knows how it ended");
        n.settle(ME, 0);
        assert_eq!(n.due(ME), Some(100), "no answer");
        n.settle(ME, 5);
        assert!(n.due(ME).is_none() && d.path().join(&name).exists(), "kept from another computer");
        n.said(ME, due, 10);
        n.settle(ME, 100);
        assert_eq!(files(d.path()), [format!("{other}.json")], "a new account");
        n.change(ME, note("x")).unwrap();
        n.said(ME, Said::Deleted, 10);
        n.change(ME, note("x")).unwrap();
        n.said(ME, due, 10);
        n.sweep(None, FORGET_AFTER);
        assert!(d.path().join(&name).exists());
        n.sweep(Some(ME), FORGET_AFTER + 101);
        assert!(d.path().join(&name).exists(), "the active account is asked about at the server");
        n.sweep(None, FORGET_AFTER + 101);
        assert_eq!(files(d.path()), [format!("{other}.json")]);
    }
}
