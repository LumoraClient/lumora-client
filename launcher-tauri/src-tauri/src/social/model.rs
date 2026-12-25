//! What a Lumora Social server tells about players, groups and chats (`dev.lumora.social.model`). Reading is tolerant: a
//! missing or mistyped field gives its default, an entry without its key fields is skipped, so a newer server may add
//! fields. The same structs go to the web view.

use serde::Serialize;
use serde_json::Value;

use super::rules;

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
        }
    }
}

#[derive(Clone, Debug, Serialize)]
pub struct Friend {
    #[serde(flatten)]
    pub profile: Profile,
    pub presence: Presence,
    pub since: i64,
}

impl Friend {
    pub fn read(o: &Value) -> Option<Self> {
        Some(Self { profile: Profile::read(o.get("profile")?)?, presence: Presence::read(o.get("presence")), since: num(o, "since") })
    }
}

/// A pending friend request; `incoming` = the other player asked.
#[derive(Clone, Debug, Serialize)]
pub struct FriendRequest {
    #[serde(flatten)]
    pub profile: Profile,
    pub incoming: bool,
    pub at: i64,
}

impl FriendRequest {
    pub fn read(o: &Value) -> Option<Self> {
        Some(Self { profile: Profile::read(o.get("profile")?)?, incoming: flag(o, "incoming"), at: num(o, "at") })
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
            name: rules::clean(text(o, "name"), rules::GROUP_NAME_MAX, false),
            description: rules::clean(text(o, "description"), rules::GROUP_DESCRIPTION_MAX, true),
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
            text: if deleted { String::new() } else { rules::clean(text(o, "text"), rules::MESSAGE_MAX, true) },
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
