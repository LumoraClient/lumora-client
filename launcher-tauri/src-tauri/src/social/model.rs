//! What a Lumora Social server tells about players, groups and chats (`dev.lumora.social.model`). Reading is tolerant: a
//! missing or mistyped field gives its default, an entry without its key fields is skipped, so a newer server may add
//! fields. The same structs go to the web view.

use serde::Serialize;
use serde_json::Value;

use super::rules;
use crate::UiError;

pub fn text<'a>(o: &'a Value, key: &str) -> &'a str {
    o.get(key).and_then(Value::as_str).unwrap_or("")
}

pub fn num(o: &Value, key: &str) -> i64 {
    o.get(key).and_then(Value::as_i64).unwrap_or(0)
}

pub fn flag(o: &Value, key: &str) -> bool {
    o.get(key).and_then(Value::as_bool).unwrap_or(false)
}

pub fn list<T>(o: &Value, key: &str, read: impl Fn(&Value) -> Option<T>) -> Vec<T> {
    o.get(key).and_then(Value::as_array).map(|a| a.iter().filter_map(read).collect()).unwrap_or_default()
}

/// Why something failed; `retry_after` (ms) is how long the server wants the player to wait, 0 when it does not say.
#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Failure {
    #[serde(flatten)]
    pub error: UiError,
    #[serde(skip_serializing_if = "none")]
    pub retry_after: i64,
    /// What the server called it, "" if it did not come from there.
    #[serde(skip)]
    pub code: String,
}

fn none(ms: &i64) -> bool {
    *ms == 0
}

impl Failure {
    pub fn new(error: UiError, retry_after: i64) -> Self {
        // more than a day is no waiting time but a mistake
        Self { error, retry_after: if (1..=86_400_000).contains(&retry_after) { retry_after } else { 0 }, code: String::new() }
    }

    pub fn coded(self, code: &str) -> Self {
        Self { code: code.to_string(), ..self }
    }
}

impl From<UiError> for Failure {
    fn from(error: UiError) -> Self {
        Self::new(error, 0)
    }
}

/// How long texts may be on this server; without a word from it (older server) or with nonsense the values from before.
#[derive(Clone, Copy, Debug, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Limits {
    pub message: usize,
    pub group_name: usize,
    pub group_description: usize,
    pub friends: usize,
    /// Megabytes of one file.
    pub file_size: usize,
    /// How long the server keeps files; 0: it did not say.
    pub file_days: usize,
}

impl Default for Limits {
    fn default() -> Self {
        Self { message: 500, group_name: 32, group_description: 300, friends: 300, file_size: lumora_e2ee::MAX_FILE >> 20, file_days: 0 }
    }
}

impl Limits {
    pub fn read(o: Option<&Value>) -> Self {
        let old = Self::default();
        let limit = |key: &str, cap: usize, old: usize| {
            let n = o.and_then(|o| o.get(key)).and_then(Value::as_u64).and_then(|n| usize::try_from(n).ok());
            n.filter(|n| (1..=cap).contains(n)).unwrap_or(old)
        };
        Self {
            message: limit("message", rules::MESSAGE_CAP, old.message),
            group_name: limit("groupName", rules::GROUP_NAME_CAP, old.group_name),
            group_description: limit("groupDescription", rules::GROUP_DESCRIPTION_CAP, old.group_description),
            friends: limit("friends", rules::FRIENDS_CAP, old.friends),
            file_size: limit("fileSize", old.file_size, old.file_size),
            file_days: limit("fileDays", 36_500, old.file_days),
        }
    }
}

/// The deletion of the own account that was asked for; until `due` the player can keep it.
#[derive(Clone, Copy, Debug, PartialEq, Serialize)]
pub struct Deletion {
    pub requested: i64,
    pub due: i64,
}

impl Deletion {
    pub fn read(o: Option<&Value>) -> Option<Self> {
        let o = o?;
        Some(Self { requested: num(o, "requested").max(0), due: num(o, "due") }).filter(|d| d.due > 0)
    }
}

/// What the server says about the own account while connected.
#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Account {
    pub deletion: Option<Deletion>,
    /// End of a mute (ms), 0 = none, -1 = for good.
    pub muted_until: i64,
}

impl Account {
    pub fn read(o: &Value) -> Self {
        Self { deletion: Deletion::read(o.get("deletion")), muted_until: num(o, "mutedUntil").max(-1) }
    }
}

/// A punishment in force; `expires` 0 = for good.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Sanction {
    pub kind: &'static str,
    pub reason: String,
    pub issued: i64,
    pub expires: i64,
}

impl Sanction {
    fn read(o: &Value) -> Option<Self> {
        let kind = ["warning", "mute", "ban"].into_iter().find(|k| *k == text(o, "kind"))?;
        let reason = rules::clean(text(o, "reason"), 500, false);
        Some(Self { kind, reason, issued: num(o, "issued").max(0), expires: num(o, "expires").max(0) })
    }
}

/// The own account as `/api/v1/me` tells it.
#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Overview {
    #[serde(flatten)]
    pub profile: Profile,
    /// 0 when the server does not say.
    pub first_seen: i64,
    pub deletion: Option<Deletion>,
    pub sanctions: Vec<Sanction>,
}

impl Overview {
    pub fn read(o: &Value) -> Option<Self> {
        Some(Self {
            profile: Profile::read(o)?,
            first_seen: num(o, "firstSeen").max(0),
            deletion: Deletion::read(o.get("deletion")),
            sanctions: list(o, "sanctions", Sanction::read),
        })
    }
}

/// A Minecraft profile: UUID (32 hex digits, no dashes) and current name. `rank` is the Lumora rank where the server
/// tells it (oneself, friends, members of a shared group), else empty.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Profile {
    pub uuid: String,
    pub name: String,
    pub rank: &'static str,
}

impl Profile {
    /// An own account before the server said more about it.
    pub fn new(uuid: String, name: String) -> Self {
        Self { uuid, name, rank: "" }
    }

    pub fn read(o: &Value) -> Option<Self> {
        let name = text(o, "name");
        Some(Self { uuid: rules::uuid(text(o, "uuid"))?, name: rules::valid_name(name).then(|| name.to_string())?, rank: rules::rank(text(o, "rank")) })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Activity {
    Offline,
    Launcher,
    Menu,
    Singleplayer,
    Multiplayer,
}

/// What a friend is doing; `detail` is the server address (only if the friend shares it), `mode` the chosen status.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Presence {
    pub state: Activity,
    pub detail: String,
    pub version: String,
    pub mode: &'static str,
    /// Since when nobody has touched the running game (ms), 0 if somebody does.
    pub afk: i64,
    /// False if the friend does not say what he is doing: then the state is `Menu`, which means nothing.
    pub activity: bool,
}

impl Presence {
    pub fn read(o: Option<&Value>) -> Self {
        let empty = Value::Null;
        let o = o.unwrap_or(&empty);
        Self {
            state: match text(o, "state") {
                "LAUNCHER" => Activity::Launcher,
                "MENU" => Activity::Menu,
                "SINGLEPLAYER" => Activity::Singleplayer,
                "MULTIPLAYER" => Activity::Multiplayer,
                _ => Activity::Offline,
            },
            detail: rules::clean(text(o, "detail"), rules::PRESENCE_DETAIL_MAX, false),
            version: rules::clean(text(o, "version"), 16, false),
            mode: match text(o, "mode") {
                "busy" => "busy",
                "away" => "away",
                _ => "online",
            },
            afk: num(o, "afk").max(0),
            activity: o.get("activity").and_then(Value::as_bool).unwrap_or(true),
        }
    }
}

/// What a player wrote about himself. `emoji` is a gemoji name or empty, `until` the end (ms), 0 if it stays.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct StatusText {
    pub text: String,
    pub emoji: String,
    pub until: i64,
}

impl StatusText {
    pub fn read(o: Option<&Value>) -> Option<Self> {
        let o = o?;
        let written = rules::clean(text(o, "text"), rules::STATUS_TEXT_MAX, false);
        let s = Self { text: written, emoji: rules::emoji(text(o, "emoji")).to_string(), until: num(o, "until").max(0) };
        (!s.text.is_empty() || !s.emoji.is_empty()).then_some(s)
    }
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Friend {
    #[serde(flatten)]
    pub profile: Profile,
    pub presence: Presence,
    pub since: i64,
    pub status_text: Option<StatusText>,
    /// When the friend was last seen online (ms), 0 if that is unknown or not to be told.
    pub last_seen: i64,
}

impl Friend {
    pub fn read(o: &Value) -> Option<Self> {
        Some(Self {
            profile: Profile::read(o.get("profile")?)?,
            presence: Presence::read(o.get("presence")),
            since: num(o, "since"),
            status_text: StatusText::read(o.get("statusText")),
            last_seen: num(o, "lastSeen").max(0),
        })
    }

    /// The push `presence`: without `statusText` or `lastSeen` the old one stays, null or 0 clears it.
    pub fn update(&mut self, o: &Value) {
        self.presence = Presence::read(o.get("presence"));
        if o.get("statusText").is_some() {
            self.status_text = StatusText::read(o.get("statusText"));
        }
        if o.get("lastSeen").is_some() {
            self.last_seen = num(o, "lastSeen").max(0);
        }
    }
}

/// The world of a friend that this player can join through the Lumora server.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct FriendWorld {
    /// The Minecraft version, which has to be the same.
    pub version: String,
    /// Everybody in it, the host included.
    pub players: i64,
    /// Guests it has room for.
    pub max: i64,
    /// Empty unless the host shows it.
    pub name: String,
    pub invited: bool,
}

impl FriendWorld {
    pub fn read(o: &Value) -> Option<Self> {
        o.is_object().then(|| Self {
            version: rules::clean(text(o, "version"), rules::WORLD_VERSION_MAX, false),
            players: num(o, "players").max(1),
            max: num(o, "max").max(1),
            name: rules::clean(text(o, "name"), rules::WORLD_NAME_MAX, false),
            invited: o.get("invited").and_then(Value::as_bool).unwrap_or(false),
        })
    }
}

/// How the player sorted one friend; nobody else sees it. The position counts for every view, `color` 0 = none.
#[derive(Clone, Debug, Default, PartialEq, Serialize)]
pub struct FriendMeta {
    pub favorite: bool,
    pub pinned: bool,
    pub position: i64,
    pub color: u32,
    pub folders: Vec<u32>,
}

impl FriendMeta {
    /// This with the fields of `o`; a missing or mistyped one stays as it is.
    pub fn with(mut self, o: &Value) -> Self {
        let switch = |key: &str, old: bool| o.get(key).and_then(Value::as_bool).unwrap_or(old);
        self.favorite = switch("favorite", self.favorite);
        self.pinned = switch("pinned", self.pinned);
        if let Some(p) = o.get("position").and_then(Value::as_i64) {
            self.position = rules::position(p);
        }
        if let Some(c) = o.get("color").and_then(Value::as_i64) {
            self.color = rules::mark_color(c);
        }
        if let Some(a) = o.get("folders").and_then(Value::as_array) {
            self.folders.clear();
            for id in a.iter().filter_map(Value::as_i64).filter_map(rules::folder_id) {
                if !self.folders.contains(&id) && self.folders.len() < rules::FOLDERS_MAX {
                    self.folders.push(id);
                }
            }
        }
        self
    }
}

/// A folder for friends, seen only by its owner. Its name stays on this computer (`notes`).
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Folder {
    pub id: u32,
    pub position: i64,
    pub color: u32,
    pub icon: &'static str,
}

impl Folder {
    pub fn read(o: &Value) -> Option<Self> {
        Some(Self {
            id: rules::folder_id(num(o, "id"))?,
            position: rules::position(num(o, "position")),
            color: rules::mark_color(num(o, "color")),
            icon: rules::icon(text(o, "icon")),
        })
    }
}

#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Link {
    pub service: &'static str,
    pub name: String,
}

impl Link {
    fn read(o: &Value) -> Option<Self> {
        rules::link(text(o, "service"), text(o, "name")).map(|(service, name, _)| Self { service, name })
    }
}

/// What a player writes and chooses for the profile (`ProfileInfo`); `count`: the server counts the time in worlds.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct ProfileInfo {
    pub about: String,
    pub color: u32,
    pub banner: &'static str,
    pub links: Vec<Link>,
    pub servers: Vec<String>,
    pub interests: Vec<&'static str>,
    pub count: bool,
}

impl ProfileInfo {
    /// What is wrong is left out; one of each service and each server only once.
    pub fn read(o: &Value) -> Self {
        let mut links: Vec<Link> = Vec::new();
        for l in list(o, "links", Link::read) {
            if links.iter().all(|x| x.service != l.service) {
                links.push(l);
            }
        }
        let mut servers: Vec<String> = Vec::new();
        for s in list(o, "servers", |s| rules::server(s.as_str()?)) {
            if !servers.contains(&s) && servers.len() < rules::PROFILE_SERVERS_MAX {
                servers.push(s);
            }
        }
        Self {
            about: rules::clean(text(o, "about"), rules::PROFILE_ABOUT_MAX, true),
            color: rules::mark_color(num(o, "color")),
            banner: rules::banner(text(o, "banner")),
            links,
            servers,
            interests: interests(o),
            count: o.get("count").and_then(Value::as_bool).unwrap_or(true),
        }
    }
}

/// The known ones, each once.
fn interests(o: &Value) -> Vec<&'static str> {
    let mut all: Vec<&'static str> = Vec::new();
    for i in list(o, "interests", |i| rules::interest(i.as_str()?)) {
        if !all.contains(&i) && all.len() < rules::INTERESTS_MAX {
            all.push(i);
        }
    }
    all
}

/// How far a friendship has come (`dev.lumora.social.model.Friendship`); the server counts.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Friendship {
    pub level: i64,
    /// Of the way to the next level.
    pub percent: i64,
    pub badges: Vec<String>,
}

impl Friendship {
    fn read(o: &Value) -> Self {
        Self {
            level: num(o, "level").clamp(1, rules::FRIENDSHIP_MAX),
            percent: num(o, "percent").clamp(0, 100),
            badges: list(o, "badges", |b| b.as_str().filter(|b| rules::badge(b)).map(str::to_string)),
        }
    }
}

/// A server two friends were on together; only kept while both want that.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct SharedServer {
    pub address: String,
    pub minutes: i64,
    pub first: i64,
}

impl SharedServer {
    fn read(o: &Value) -> Option<Self> {
        Some(Self { address: rules::server(text(o, "address"))?, minutes: num(o, "minutes").max(0), first: num(o, "first").max(0) })
    }
}

/// Minutes and the number of times in worlds.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Stats {
    pub multiplayer: i64,
    pub sessions: i64,
    pub longest: i64,
}

/// The profile of a player as this one may see it (`ProfileCard`). A part that is not to be seen looks like an empty one.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct ProfileCard {
    #[serde(flatten)]
    pub info: ProfileInfo,
    /// 0 if that is not to be seen, as `together` and `playing`.
    pub joined: i64,
    /// Minutes in worlds, None if they are not to be seen.
    pub total: Option<i64>,
    pub stats: Option<Stats>,
    /// Minutes on the same server as this player.
    pub together: i64,
    /// Since when the player is in the game.
    pub playing: i64,
    /// None unless this player wants to see it.
    pub friendship: Option<Friendship>,
    /// Most time first.
    pub shared: Vec<SharedServer>,
}

impl ProfileCard {
    pub fn read(o: &Value) -> Self {
        let mut shared = list(o, "shared", SharedServer::read);
        shared.truncate(rules::SHARED_SERVERS_MAX);
        let stats = |s: &Value| Stats { multiplayer: num(s, "multiplayer").max(0), sessions: num(s, "sessions").max(0), longest: num(s, "longest").max(0) };
        Self {
            info: ProfileInfo::read(o),
            joined: num(o, "joined").max(0),
            total: o.get("total").and_then(Value::as_i64).filter(|t| *t >= 0),
            stats: o.get("stats").filter(|s| s.is_object()).map(stats),
            together: num(o, "together").max(0),
            playing: num(o, "playing").max(0),
            friendship: o.get("friendship").filter(|f| f.is_object()).map(Friendship::read),
            shared,
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize)]
pub struct Follow {
    pub following: bool,
    /// The player follows this one.
    pub follower: bool,
    /// The player lets this one follow.
    pub offered: bool,
}

/// What a player shares beyond the privacy settings, and who follows whom (the push `discover`).
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Discover {
    /// Kinds of activities others are told about.
    pub feed: Vec<&'static str>,
    pub levels: bool,
    pub history: bool,
    pub following: Vec<Profile>,
    pub followers: Vec<Profile>,
    /// How many players are not suggested any more.
    pub hidden: i64,
}

impl Discover {
    pub fn read(o: &Value) -> Self {
        Self {
            feed: list(o, "feed", |k| rules::deed(k.as_str()?)),
            levels: flag(o, "levels"),
            history: flag(o, "history"),
            following: list(o, "following", Profile::read),
            followers: list(o, "followers", Profile::read),
            hidden: num(o, "hidden").max(0),
        }
    }
}

/// A player who wants to be discovered, with what both have in common as far as it is to be seen.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Suggestion {
    #[serde(flatten)]
    pub profile: Profile,
    pub color: u32,
    pub banner: &'static str,
    pub mutual: i64,
    pub interests: Vec<&'static str>,
    pub servers: Vec<String>,
}

impl Suggestion {
    pub fn read(o: &Value) -> Option<Self> {
        Some(Self {
            profile: Profile::read(o.get("player")?)?,
            color: rules::mark_color(num(o, "color")),
            banner: rules::banner(text(o, "banner")),
            mutual: num(o, "mutual").clamp(0, rules::FRIENDS_CAP as i64),
            interests: interests(o),
            servers: list(o, "servers", |s| rules::server(s.as_str()?)),
        })
    }
}

/// Something a player lets friends and followers know.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Deed {
    pub at: i64,
    pub kind: &'static str,
    pub player: Profile,
    /// rank: its id; cosmetic: its id; server: the address; milestone: the hours.
    pub detail: String,
}

impl Deed {
    /// None for a kind this version does not know, or a detail that is none.
    pub fn read(o: &Value) -> Option<Self> {
        let (kind, detail) = (rules::deed(text(o, "kind"))?, text(o, "detail"));
        let detail = match kind {
            "rank" => Some(rules::rank(detail)).filter(|r| !r.is_empty())?.to_string(),
            "server" => rules::server(detail)?,
            "milestone" => detail.parse::<u32>().ok()?.to_string(),
            _ => String::new(), // the launcher has no names of cosmetics
        };
        Some(Self { at: num(o, "at"), kind, player: Profile::read(o.get("player")?)?, detail })
    }
}

/// What the server tells about any player (`player.card`), each part only as far as this player may see it.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Card {
    uuid: String,
    /// Empty if there is no such account, or it is not to be seen.
    name: String,
    rank: &'static str,
    friend: bool,
    /// "in", "out" or "".
    request: &'static str,
    blocked: bool,
    /// None: offline or not to be seen.
    presence: Option<Presence>,
    status_text: Option<StatusText>,
    last_seen: i64,
    mutual: Vec<Profile>,
    profile: Option<ProfileCard>,
    follow: Follow,
}

impl Card {
    pub fn read(uuid: String, o: &Value) -> Self {
        let name = text(o, "name");
        let follow = |f: &Value| Follow { following: flag(f, "following"), follower: flag(f, "follower"), offered: flag(f, "offered") };
        let mut mutual = list(o, "mutual", Profile::read);
        mutual.truncate(rules::MUTUAL_MAX);
        Self {
            uuid,
            name: if rules::valid_name(name) { name.to_string() } else { String::new() },
            rank: rules::rank(text(o, "rank")),
            friend: flag(o, "friend"),
            request: ["in", "out"].into_iter().find(|r| *r == text(o, "request")).unwrap_or(""),
            blocked: flag(o, "blocked"),
            presence: o.get("presence").filter(|p| p.is_object()).map(|p| Presence::read(Some(p))),
            status_text: StatusText::read(o.get("statusText")),
            last_seen: num(o, "lastSeen").max(0),
            mutual,
            profile: o.get("profile").filter(|p| p.is_object()).map(ProfileCard::read),
            follow: o.get("follow").map(follow).unwrap_or_default(),
        }
    }
}

/// An entry of the history the server keeps; `id` is when it happened (ms).
#[derive(Clone, Debug, PartialEq)]
pub struct Notice {
    pub id: i64,
    pub kind: &'static str,
    pub player: Profile,
    pub read: bool,
}

impl Notice {
    /// None for a kind this version does not know.
    pub fn read(o: &Value) -> Option<Self> {
        let kinds = ["friend_request", "friend_accepted", "friend_removed", "party_invite", "group_invite", "follower"];
        let kind = kinds.into_iter().find(|k| *k == text(o, "kind"))?;
        Some(Self { id: num(o, "id"), kind, player: Profile::read(o.get("player")?)?, read: flag(o, "read") })
    }
}

/// A key of the privacy settings: the chosen level, those that can be chosen, and the standard.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct PrivacySetting {
    pub key: &'static str,
    pub level: &'static str,
    pub levels: &'static [&'static str],
    pub standard: &'static str,
}

/// A rule for one player, which counts before the level.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct PrivacyException {
    pub profile: Profile,
    pub key: &'static str,
    pub allow: bool,
}

#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Privacy {
    pub settings: Vec<PrivacySetting>,
    pub exceptions: Vec<PrivacyException>,
}

impl Privacy {
    pub fn read(o: &Value) -> Self {
        let chosen = |key: &str| o.get("levels").and_then(|l| l.get(key)).and_then(Value::as_str);
        // an older server says nothing about what came later
        let known = |key: &str| chosen(key).is_some() || !rules::PRIVACY_LATER.contains(&key);
        let settings = rules::PRIVACY_KEYS.iter().filter(|k| known(k.0)).map(|&(key, levels, standard)| {
            // a newer server may know a level this version does not: the narrowest one instead of a wrong promise
            let level = chosen(key).map_or(standard, |c| levels.iter().find(|l| **l == c).copied().unwrap_or(rules::NOBODY));
            PrivacySetting { key, level, levels, standard }
        });
        let exception = |e: &Value| {
            let key = rules::privacy_key(text(e, "key"))?.0;
            Some(PrivacyException { profile: Profile::read(e.get("profile")?)?, key, allow: flag(e, "allow") })
        };
        Self { settings: settings.collect(), exceptions: list(o, "exceptions", exception) }
    }
}

/// A pending friend request; `incoming` = the other player asked.
#[derive(Clone, Debug, Serialize)]
pub struct FriendRequest {
    #[serde(flatten)]
    pub profile: Profile,
    pub incoming: bool,
    pub at: i64,
    /// When the request goes away by itself (ms), 0 if the server does not say.
    pub expires: i64,
}

impl FriendRequest {
    pub fn read(o: &Value) -> Option<Self> {
        let profile = Profile::read(o.get("profile")?)?;
        Some(Self { profile, incoming: flag(o, "incoming"), at: num(o, "at"), expires: num(o, "expires").max(0) })
    }
}

/// What the server knows of an encrypted group: who is in it, with numbers for the roles. What it is called and what the
/// roles look like is only in the database on this computer.
#[derive(Clone, Debug, Serialize)]
pub struct Circle {
    pub id: String,
    pub owner: Option<String>,
    pub created: i64,
    pub members: Vec<CircleMember>,
    pub invites: Vec<Invited>,
    pub links: Vec<CircleLink>,
}

#[derive(Clone, Debug, Serialize)]
pub struct CircleMember {
    #[serde(flatten)]
    pub profile: Profile,
    pub joined: i64,
}

#[derive(Clone, Debug, Serialize)]
pub struct Invited {
    #[serde(flatten)]
    pub profile: Profile,
    pub until: i64,
}

/// `uses`: 0 for any number.
#[derive(Clone, Debug, Serialize)]
pub struct CircleLink {
    pub id: String,
    pub by: String,
    pub uses: i64,
    pub used: i64,
    pub until: i64,
}

impl Circle {
    /// None for a group from before encryption, whose ID is shorter.
    pub fn read(o: &Value) -> Option<Self> {
        let profile = |o: &Value| Profile::read(o.get("profile")?);
        Some(Self {
            id: rules::uuid(text(o, "id"))?,
            owner: rules::uuid(text(o, "owner")),
            created: num(o, "created"),
            members: list(o, "members", |m| Some(CircleMember { profile: profile(m)?, joined: num(m, "joined") })),
            invites: list(o, "invites", |i| Some(Invited { profile: profile(i)?, until: num(i, "until") })),
            links: list(o, "links", |l| {
                let (id, by) = (rules::uuid(text(l, "id"))?, rules::uuid(text(l, "by"))?);
                Some(CircleLink { id, by, uses: num(l, "uses").max(0), used: num(l, "used").max(0), until: num(l, "until") })
            }),
        })
    }
}

/// An invitation of this player. What the group is called came with a message of the one who invites.
#[derive(Clone, Debug, Serialize)]
pub struct GroupInvite {
    pub id: String,
    pub from: Option<Profile>,
    pub until: i64,
    pub members: i64,
}

impl GroupInvite {
    pub fn read(o: &Value) -> Option<Self> {
        let from = o.get("from").and_then(Profile::read);
        Some(Self { id: rules::uuid(text(o, "id"))?, from, until: num(o, "until"), members: num(o, "members").max(0) })
    }
}

pub const OWNER: &str = "owner";
pub const MEMBER: &str = "member";

/// A group role; every group has the fixed roles "owner" and "member".
#[derive(Clone, Debug, Serialize)]
pub struct Role {
    pub id: String,
    pub name: String,
    pub icon: &'static str,
    pub color: u32,
    pub manage: bool,
}

impl Role {
    fn read(o: &Value) -> Option<Self> {
        let (id, name) = (text(o, "id"), rules::clean(text(o, "name"), rules::ROLE_NAME_MAX, false));
        (rules::id(id, 16) && !name.is_empty()).then(|| Self {
            id: id.to_string(),
            name,
            icon: rules::icon(text(o, "icon")),
            color: rules::color(num(o, "color")),
            manage: flag(o, "manage"),
        })
    }
}

#[derive(Clone, Debug, Serialize)]
pub struct Member {
    #[serde(flatten)]
    pub profile: Profile,
    pub role: String,
}

impl Member {
    fn read(o: &Value) -> Option<Self> {
        let role = text(o, "role");
        Some(Self { profile: Profile::read(o.get("profile")?)?, role: if role.is_empty() { MEMBER } else { role }.to_string() })
    }
}

/// A group from before encryption. It can only be read, left and deleted.
#[derive(Clone, Debug, Serialize)]
pub struct Group {
    pub id: String,
    pub conv: String,
    pub name: String,
    pub description: String,
    pub icon: &'static str,
    pub color: u32,
    pub owner: String,
    /// Owner first, then the custom roles in creation order, the plain member role last.
    pub roles: Vec<Role>,
    pub members: Vec<Member>,
    pub created: i64,
}

impl Group {
    pub fn read(o: &Value) -> Option<Self> {
        let id = text(o, "id");
        if !rules::id(id, 24) {
            return None;
        }
        let mut roles = list(o, "roles", Role::read);
        roles.sort_by_key(|r| match r.id.as_str() {
            OWNER => 0,
            MEMBER => 2,
            _ => 1,
        });
        Some(Self {
            id: id.to_string(),
            conv: format!("g:{id}"),
            name: rules::clean(text(o, "name"), rules::GROUP_NAME_CAP, false),
            description: rules::clean(text(o, "description"), rules::GROUP_DESCRIPTION_CAP, true),
            icon: rules::icon(text(o, "icon")),
            color: rules::color(num(o, "color")),
            owner: rules::uuid(text(o, "owner"))?,
            roles,
            members: list(o, "members", Member::read),
            created: num(o, "created"),
        })
    }
}

/// One chat message. Ids grow per server, so they order messages and mark read positions; a deleted message keeps its
/// place with an empty text.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct ChatMessage {
    pub id: i64,
    pub conv: String,
    pub sender: String,
    pub text: String,
    pub at: i64,
    /// When the text was last changed, 0 = never.
    pub edited: i64,
    pub deleted: bool,
}

impl ChatMessage {
    pub fn read(o: &Value) -> Option<Self> {
        let id = o.get("id").and_then(Value::as_i64).filter(|i| *i >= 0)?;
        let conv = o.get("conv").and_then(Value::as_str)?.to_string();
        let deleted = flag(o, "deleted");
        Some(Self {
            id,
            conv,
            sender: rules::uuid(text(o, "sender"))?,
            text: if deleted { String::new() } else { rules::clean(text(o, "text"), rules::MESSAGE_CAP, true) },
            at: num(o, "at"),
            edited: num(o, "edited").max(0),
            deleted,
        })
    }
}

/// Own state of a conversation: unread count, own read position, the highest position any other participant has read,
/// the newest message and whether notifications are muted.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Conversation {
    pub conv: String,
    pub unread: i64,
    pub last_read: i64,
    pub others_read: i64,
    pub last: Option<ChatMessage>,
    pub muted: bool,
}

impl Conversation {
    pub fn read(o: &Value) -> Option<Self> {
        Some(Self {
            conv: o.get("conv").and_then(Value::as_str)?.to_string(),
            unread: num(o, "unread").max(0),
            last_read: num(o, "lastRead"),
            others_read: num(o, "othersRead"),
            last: o.get("last").and_then(ChatMessage::read),
            muted: flag(o, "muted"),
        })
    }
}
