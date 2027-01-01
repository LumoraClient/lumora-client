//! What the player is told: `dev.lumora.social.alerts` for the launcher. The settings are in a file that the game shares
//! (`social/notifications.json`) and never leave the computer: quiet hours say when somebody sleeps. The history joins
//! what the server keeps with what happened since the start; that second part is only in memory, because it says when
//! friends come and go, and it never holds the text of a message or the address of a server.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};
use std::time::SystemTime;
use std::{fs, io};

use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};

use super::model::{Activity, Friend, Notice, Presence, Profile, StatusText};
use crate::UiError;

pub const FILE: &str = "notifications.json";
const SCHEMA: i64 = 1;
const FILE_MAX: u64 = 64 * 1024;
const DAY: i64 = 24 * 60;
pub const SOUNDS: &[&str] = &["none", "soft", "bright", "short"];

/// Something the player can be told about (`AlertKind`).
#[derive(Debug)]
pub struct Kind {
    pub id: &'static str,
    /// What the history can be filtered by.
    pub category: &'static str,
    on: bool,
    sound: &'static str,
    /// What friends do right now: nobody has to look at it.
    passing: bool,
}

const fn kind(id: &'static str, category: &'static str, on: bool, sound: &'static str, passing: bool) -> Kind {
    Kind { id, category, on, sound, passing }
}

pub const KINDS: &[Kind] = &[
    kind("message", "messages", true, "short", true),
    kind("mention", "messages", true, "bright", false),
    kind("friend_request", "friends", true, "soft", false),
    kind("friend_accepted", "friends", true, "soft", false),
    kind("friend_removed", "friends", true, "none", false),
    kind("follower", "friends", true, "none", false),
    kind("online", "friends", true, "none", true),
    kind("offline", "friends", false, "none", true),
    kind("server", "friends", false, "none", true),
    kind("status", "friends", false, "none", true),
    kind("world_invite", "friends", true, "soft", false),
    kind("party_invite", "groups", true, "soft", false),
    kind("group_invite", "groups", true, "soft", false),
    kind("group", "groups", true, "none", false),
];

pub fn find(id: &str) -> Option<&'static Kind> {
    KINDS.iter().find(|k| k.id == id)
}

// ---- settings

#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Choice {
    kind: &'static str,
    category: &'static str,
    pub desktop: bool,
    game: bool,
    pub sound: &'static str,
}

/// Minutes of the day; the same for both means never.
#[derive(Clone, Copy, Debug, PartialEq, Deserialize, Serialize)]
pub struct Quiet {
    on: bool,
    from: i64,
    to: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Settings {
    mute: bool,
    quiet: Quiet,
    kinds: Vec<Choice>,
}

/// One thing the player changed; the rest stays as the file has it.
#[derive(Deserialize)]
#[serde(tag = "do", rename_all = "camelCase")]
pub enum Change {
    Mute { on: bool },
    Quiet { quiet: Quiet },
    Kind { kind: String, desktop: Option<bool>, game: Option<bool>, sound: Option<String> },
}

impl Settings {
    /// What is missing or makes no sense is as in the beginning.
    fn read(o: &Value) -> Self {
        let flag = |o: &Value, key: &str, standard: bool| o[key].as_bool().unwrap_or(standard);
        let minute = |key: &str, standard: i64| o["quiet"][key].as_i64().filter(|m| (0..DAY).contains(m)).unwrap_or(standard);
        let kinds = KINDS.iter().map(|k| {
            let c = &o["kinds"][k.id];
            let sound = SOUNDS.iter().find(|s| c["sound"].as_str() == Some(**s)).copied().unwrap_or(k.sound);
            Choice { kind: k.id, category: k.category, desktop: flag(c, "desktop", k.on), game: flag(c, "game", k.on), sound }
        });
        Self {
            mute: flag(o, "mute", false),
            quiet: Quiet { on: flag(&o["quiet"], "on", false), from: minute("from", 22 * 60), to: minute("to", 7 * 60) },
            kinds: kinds.collect(),
        }
    }

    pub fn of(&self, kind: &str) -> Option<&Choice> {
        self.kinds.iter().find(|c| c.kind == kind)
    }

    /// Whether nothing may pop up or sound at this minute of the day.
    pub fn silent(&self, minute: i64) -> bool {
        let Quiet { on, from, to } = self.quiet;
        self.mute || on && if from <= to { (from..to).contains(&minute) } else { minute >= from || minute < to }
    }

    fn change(&mut self, change: Change) -> Option<()> {
        match change {
            Change::Mute { on } => self.mute = on,
            Change::Quiet { quiet } => self.quiet = Quiet { on: quiet.on, from: quiet.from.rem_euclid(DAY), to: quiet.to.rem_euclid(DAY) },
            Change::Kind { kind, desktop, game, sound } => {
                let c = self.kinds.iter_mut().find(|c| c.kind == kind)?;
                c.desktop = desktop.unwrap_or(c.desktop);
                c.game = game.unwrap_or(c.game);
                if let Some(sound) = sound {
                    c.sound = SOUNDS.iter().find(|s| **s == sound)?;
                }
            }
        }
        Some(())
    }

    /// Puts everything into `o`; what this version does not know stays.
    fn write(&self, o: &mut Map<String, Value>) {
        fn child<'a>(o: &'a mut Map<String, Value>, key: &str) -> &'a mut Map<String, Value> {
            let v = o.entry(key).or_insert_with(|| json!({}));
            if !v.is_object() {
                *v = json!({});
            }
            v.as_object_mut().expect("an object")
        }
        o.insert("schema".into(), SCHEMA.into());
        o.insert("mute".into(), self.mute.into());
        let quiet = child(o, "quiet");
        quiet.insert("on".into(), self.quiet.on.into());
        quiet.insert("from".into(), self.quiet.from.into());
        quiet.insert("to".into(), self.quiet.to.into());
        let kinds = child(o, "kinds");
        for c in &self.kinds {
            let k = child(kinds, c.kind);
            k.insert("desktop".into(), c.desktop.into());
            k.insert("game".into(), c.game.into());
            k.insert("sound".into(), c.sound.into());
        }
    }
}

/// The file; every call may touch the disk.
pub struct Store {
    file: PathBuf,
    /// What was read, and when the file was written then.
    known: Mutex<Option<(Option<SystemTime>, Settings)>>,
}

impl Store {
    pub fn new(dir: &Path) -> Self {
        Self { file: dir.join(FILE), known: Mutex::default() }
    }

    fn known(&self) -> MutexGuard<'_, Option<(Option<SystemTime>, Settings)>> {
        self.known.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn get(&self) -> Settings {
        let mut known = self.known();
        let written = fs::metadata(&self.file).and_then(|m| m.modified()).ok();
        if let Some((at, settings)) = known.as_ref() {
            if *at == written {
                return settings.clone();
            }
        }
        // a file that cannot be read right now is looked at again the next time
        let Ok(o) = self.load() else { return known.as_ref().map_or_else(|| Settings::read(&Value::Null), |(_, s)| s.clone()) };
        let settings = Settings::read(&Value::Object(o));
        *known = Some((written, settings.clone()));
        settings
    }

    /// An empty object if there is no file or nothing useful in it.
    fn load(&self) -> io::Result<Map<String, Value>> {
        let raw = match fs::metadata(&self.file) {
            Ok(m) if m.len() <= FILE_MAX => fs::read(&self.file)?,
            Ok(_) => return Ok(Map::new()),
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(Map::new()),
            Err(e) => return Err(e),
        };
        Ok(serde_json::from_slice(&raw).ok().and_then(|v: Value| v.as_object().cloned()).unwrap_or_default())
    }

    pub fn change(&self, change: Change) -> Result<Settings, UiError> {
        let failed = |key: &str| UiError { key: key.into(), args: Vec::new() };
        let not_saved = |e: io::Error| {
            log::warn!("Settings for notifications not saved: {e}");
            failed("social.alerts.not_saved")
        };
        let mut known = self.known();
        let mut o = self.load().map_err(not_saved)?;
        if o.get("schema").and_then(Value::as_i64).is_some_and(|s| s > SCHEMA) {
            return Err(failed("social.alerts.newer"));
        }
        let mut settings = Settings::read(&Value::Object(o.clone()));
        settings.change(change).ok_or_else(|| failed("common.failed"))?;
        settings.write(&mut o);
        if let Some(dir) = self.file.parent() {
            fs::create_dir_all(dir).map_err(not_saved)?;
        }
        crate::fsutil::write_atomically(&self.file, Value::Object(o).to_string().as_bytes()).map_err(not_saved)?;
        *known = None;
        Ok(settings)
    }
}

// ---- what friends do

/// So long the same is not said again about a friend, who may be starting the game anew.
const AGAIN_MS: i64 = 60_000;

/// Something to tell the player, and an entry of the history.
#[derive(Clone, Debug, PartialEq)]
pub struct Alert {
    pub kind: &'static str,
    /// Whom it is about; None for a group.
    pub player: Option<Profile>,
}

/// Notices what friends do. It sees only what the server tells about them, so it can never say more than they allow.
#[derive(Default)]
pub struct Watch {
    known: HashMap<String, (Presence, Option<StatusText>)>,
    said: HashMap<(String, &'static str, String), i64>,
}

impl Watch {
    /// All friends; `tell` false: only what there is, e.g. right after the login.
    pub fn all(&mut self, friends: &HashMap<String, Friend>, tell: bool, now: i64) -> Vec<Alert> {
        self.known.retain(|uuid, _| friends.contains_key(uuid));
        friends.values().flat_map(|f| self.one(f, tell, now)).collect()
    }

    pub fn one(&mut self, f: &Friend, tell: bool, now: i64) -> Vec<Alert> {
        let before = self.known.insert(f.profile.uuid.clone(), (f.presence.clone(), f.status_text.clone()));
        let Some((a, text)) = before.filter(|_| tell) else { return Vec::new() };
        let b = &f.presence;
        let (was, is) = (a.state != Activity::Offline, b.state != Activity::Offline);
        let mut out = Vec::new();
        if was != is {
            out.push((if is { "online" } else { "offline" }, ""));
        }
        if b.state == Activity::Multiplayer && !b.detail.is_empty() && (a.state != b.state || a.detail != b.detail) {
            out.push(("server", b.detail.as_str()));
        }
        // that nobody is at the computer is no choice of the friend
        let mode = a.afk == 0 && b.afk == 0 && a.mode != b.mode;
        if was && is && (mode || f.status_text.is_some() && f.status_text != text) {
            out.push(("status", ""));
        }
        self.said.retain(|_, at| now - *at < AGAIN_MS);
        out.retain(|(kind, detail)| {
            let key = (f.profile.uuid.clone(), *kind, detail.to_string());
            let new = !self.said.contains_key(&key);
            if new {
                self.said.insert(key, now);
            }
            new
        });
        out.into_iter().map(|(kind, _)| Alert { kind, player: Some(f.profile.clone()) }).collect()
    }
}

// ---- the history

const LOG_MAX: usize = 100;

#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Entry {
    /// The one of the server, or a negative one for what is only here.
    id: i64,
    at: i64,
    kind: &'static str,
    category: &'static str,
    player: Option<Profile>,
    /// Where the message is.
    conv: Option<String>,
    /// The group.
    name: Option<String>,
    /// What the server said about a group.
    notice: Option<UiError>,
    read: bool,
    /// Nobody has to look at it.
    passing: bool,
}

#[derive(Default)]
pub struct Log {
    own: Vec<Entry>,
    ids: i64,
}

impl Log {
    /// Of the same in the same place only the newest stays.
    pub fn add(&mut self, alert: &Alert, conv: Option<String>, name: Option<String>, notice: Option<UiError>, now: i64) {
        let Some(k) = find(alert.kind) else { return };
        self.own.retain(|e| {
            !(e.kind == k.id && e.conv == conv && e.name == name && e.notice == notice && (conv.is_some() || e.player == alert.player))
        });
        self.ids -= 1;
        let player = alert.player.clone();
        self.own.push(Entry { id: self.ids, at: now, kind: k.id, category: k.category, player, conv, name, notice, read: false, passing: k.passing });
        if self.own.len() > LOG_MAX {
            self.own.remove(0);
        }
    }

    /// Everything, newest first.
    pub fn all(&self, server: &[Notice]) -> Vec<Entry> {
        let kept = server.iter().filter_map(|n| {
            let k = find(n.kind)?;
            let player = Some(n.player.clone());
            let (id, read) = (n.id, n.read);
            Some(Entry { id, at: id, kind: k.id, category: k.category, player, conv: None, name: None, notice: None, read, passing: k.passing })
        });
        let mut all: Vec<Entry> = self.own.iter().cloned().chain(kept).collect();
        all.sort_by_key(|e| std::cmp::Reverse(e.at));
        all
    }

    /// `ids` None: all.
    pub fn read(&mut self, ids: Option<&[i64]>) {
        self.own.iter_mut().filter(|e| ids.is_none_or(|l| l.contains(&e.id))).for_each(|e| e.read = true);
    }

    pub fn delete(&mut self, ids: Option<&[i64]>) {
        self.own.retain(|e| ids.is_some_and(|l| !l.contains(&e.id)));
    }

    /// The messages of `conv` are on the screen. False if nothing changed.
    pub fn seen(&mut self, conv: &str) -> bool {
        let mut changed = false;
        for e in self.own.iter_mut().filter(|e| !e.read && e.conv.as_deref() == Some(conv)) {
            e.read = true;
            changed = true;
        }
        changed
    }

    /// Nothing stays about somebody who was blocked.
    pub fn forget(&mut self, players: &[Profile]) {
        self.own.retain(|e| e.player.as_ref().is_none_or(|p| players.iter().all(|x| x.uuid != p.uuid)));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const ALEX: &str = "0123456789abcdef0123456789abcdef";

    fn friend(presence: Value) -> Friend {
        Friend::read(&json!({"profile": {"uuid": ALEX, "name": "Alex"}, "presence": presence, "since": 1})).unwrap()
    }

    fn quiet(on: bool, from: i64, to: i64) -> Settings {
        let mut s = Settings::read(&Value::Null);
        s.change(Change::Quiet { quiet: Quiet { on, from, to } }).unwrap();
        s
    }

    #[test]
    fn quiet_hours_go_over_midnight() {
        let night = quiet(true, 22 * 60, 7 * 60);
        assert!(night.silent(22 * 60) && night.silent(0) && night.silent(7 * 60 - 1));
        assert!(!night.silent(7 * 60) && !night.silent(22 * 60 - 1));
        assert!(!quiet(false, 22 * 60, 7 * 60).silent(0) && !quiet(true, 60, 60).silent(60));
        assert_eq!(quiet(true, -30, DAY + 30), quiet(true, DAY - 30, 30));
    }

    #[test]
    fn the_file_is_shared_with_the_game() {
        let d = tempfile::tempdir().unwrap();
        let store = Store::new(&d.path().join("social"));
        let standard = store.get();
        assert!(!d.path().join("social").exists(), "reading writes nothing");
        let sound = |sound: &str| Change::Kind { kind: "online".into(), desktop: Some(false), game: None, sound: Some(sound.into()) };
        assert!(store.change(sound("loud")).is_err());
        store.change(sound("bright")).unwrap();
        let file = d.path().join("social").join(FILE);
        // as the game writes it, with something this version does not know
        let mut o: Value = serde_json::from_slice(&fs::read(&file).unwrap()).unwrap();
        assert_eq!(o["kinds"]["online"], json!({"desktop": false, "game": true, "sound": "bright"}));
        o["kinds"]["later"] = json!(1);
        o["quiet"]["from"] = json!(9999);
        fs::write(&file, o.to_string()).unwrap();
        let s = store.change(Change::Mute { on: true }).unwrap();
        assert_eq!((s.mute, s.quiet, s.of("online").unwrap().sound), (true, standard.quiet, "bright"));
        assert_eq!(store.get(), s);
        let o: Value = serde_json::from_slice(&fs::read(&file).unwrap()).unwrap();
        assert_eq!(o["kinds"]["later"], 1);
        fs::write(&file, r#"{"schema": 2}"#).unwrap();
        assert_eq!(store.change(Change::Mute { on: true }).unwrap_err().key, "social.alerts.newer");
        fs::write(&file, "no json").unwrap();
        assert_eq!(Store::new(&d.path().join("social")).get(), standard);
    }

    /// The game has the same list, in the same order and with the same standards.
    #[test]
    fn the_kinds_are_those_of_the_game() {
        let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../lumora-social/src/main/java/dev/lumora/social/alerts/AlertKind.java");
        let java = fs::read_to_string(path).unwrap();
        let constant = regex::Regex::new(r#"(?m)^    ([A-Z_]+)\(Category\.([A-Z]+), (true|false), "([a-z]+)"\)"#).unwrap();
        let theirs: Vec<_> = constant.captures_iter(&java).map(|c| (c[1].to_lowercase(), c[2].to_lowercase(), &c[3] == "true", c[4].to_string())).collect();
        let ours: Vec<_> = KINDS.iter().map(|k| (k.id.to_string(), k.category.to_string(), k.on, k.sound.to_string())).collect();
        assert_eq!(ours, theirs);
    }

    #[test]
    fn only_what_friends_let_others_see_is_told() {
        let mut w = Watch::default();
        let mut kinds = |presence: Value, tell: bool, now: i64| -> Vec<&'static str> {
            w.one(&friend(presence), tell, now).into_iter().map(|a| a.kind).collect()
        };
        let none: Vec<&str> = Vec::new();
        assert_eq!(kinds(json!({"state": "MENU"}), true, 0), none, "nobody was known before");
        assert_eq!(kinds(json!({"state": "OFFLINE"}), true, 1000), ["offline"]);
        assert_eq!(kinds(json!({"state": "MENU"}), true, 2000), ["online"]);
        assert_eq!(kinds(json!({"state": "OFFLINE"}), true, 3000), none, "just said");
        assert_eq!(kinds(json!({"state": "MULTIPLAYER"}), true, 4000), none, "the address is not to be seen");
        assert_eq!(kinds(json!({"state": "MULTIPLAYER", "detail": "mc.example.net"}), true, 5000), ["server"]);
        assert_eq!(kinds(json!({"state": "MULTIPLAYER", "detail": "mc.example.net", "afk": 5, "mode": "away"}), true, 6000), none);
        assert_eq!(kinds(json!({"state": "OFFLINE"}), false, 200_000), none, "after a login");
    }

    #[test]
    fn the_history_joins_both_parts() {
        let alex = Profile::new(ALEX.into(), "Alex".into());
        let alert = |kind| Alert { kind, player: Some(alex.clone()) };
        let mut log = Log::default();
        log.add(&alert("message"), Some("dm:a".into()), None, None, 10);
        log.add(&alert("message"), Some("dm:a".into()), None, None, 30);
        log.add(&alert("online"), None, None, None, 20);
        let server = [Notice { id: 25, kind: "friend_request", player: alex.clone(), read: false }];
        let kinds = |log: &Log| log.all(&server).iter().map(|e| e.kind).collect::<Vec<_>>();
        assert_eq!(kinds(&log), ["message", "friend_request", "online"]);
        assert!(log.seen("dm:a") && !log.seen("dm:a"));
        let first = log.all(&server)[0].clone();
        assert!(first.read && first.id < 0);
        log.delete(Some(&[first.id]));
        assert_eq!(kinds(&log), ["friend_request", "online"]);
        log.forget(&[alex.clone()]);
        assert_eq!(kinds(&log), ["friend_request"], "the server takes its part away itself");
    }
}
