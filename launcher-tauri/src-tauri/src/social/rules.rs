//! Limits and input rules of the Lumora Social protocol, as in `dev.lumora.social.Rules` and `Conv`. The server enforces
//! them; the client applies them before sending and to everything it receives.

use std::sync::LazyLock;

use regex::Regex;

/// Protocol version; a server rejects clients with another major version.
pub const PROTOCOL: u32 = 1;
/// What this client understands beyond the first version of the protocol (`hello.caps`).
pub const CAPS: &[&str] = &["account", PRIVACY, FRIEND_META, STATUS, REPORT, PROFILE, NOTIFY, DISCOVER, WORLDS, KEYS, CHAT, GROUPS, FILES];
pub const PRIVACY: &str = "privacy";
/// Files in encrypted chats.
pub const FILES: &str = "files";
pub const FRIEND_META: &str = "friend.meta";
pub const STATUS: &str = "status";
pub const REPORT: &str = "report";
pub const PROFILE: &str = "profile";
/// The history of requests, invitations and friendships.
pub const NOTIFY: &str = "notify";
/// Finding and following players, activities, levels of friendships.
pub const DISCOVER: &str = "discover";
/// Worlds of friends; the launcher only shows them, joining happens in the game.
pub const WORLDS: &str = "worlds";
/// Devices and keys; only said where this computer can store keys safely.
pub const KEYS: &str = "e2ee.keys";
/// Encrypted direct chats, only together with [`KEYS`].
pub const CHAT: &str = "e2ee.chat";
/// Encrypted groups, only together with [`CHAT`].
pub const GROUPS: &str = "e2ee.groups";
/// The highest limits a server may set; texts it sends are cut there, whatever its limits are.
pub const MESSAGE_CAP: usize = 4000;
pub const GROUP_NAME_CAP: usize = 64;
pub const GROUP_DESCRIPTION_CAP: usize = 2000;
pub const ROLE_NAME_MAX: usize = 20;
pub const PRESENCE_DETAIL_MAX: usize = 64;
pub const WORLD_NAME_MAX: usize = 64;
pub const WORLD_VERSION_MAX: usize = 32;
pub const HISTORY_PAGE: u32 = 50;
pub const FRIENDS_CAP: usize = 2000;
pub const STATUS_TEXT_MAX: usize = 80;
pub const FOLDERS_MAX: usize = 50;
pub const MUTUAL_MAX: usize = 100;
/// Gap between the positions of two friends, so that moving one of them changes only that one.
pub const POSITION_STEP: i64 = 1024;
const POSITION_LIMIT: i64 = 1_000_000_000;
pub const REPORT_TEXT_MAX: usize = 1000;
/// Messages of an encrypted chat in one report.
pub const REPORT_MESSAGES_MAX: usize = 20;
pub const REPORT_REASONS: &[&str] = &["spam", "insult", "cheating", "name", "skin", "profile", "other"];
/// The profile, as in `dev.lumora.social.model.ProfileInfo`.
pub const PROFILE_ABOUT_MAX: usize = 300;
pub const PROFILE_SERVERS_MAX: usize = 3;
/// What a player likes to play; the texts are in the language files.
const INTERESTS: &[&str] = &[
    "survival", "hardcore", "building", "creative", "redstone", "technical", "exploring", "farming", "modded", "pvp", "bedwars", "skywars",
    "skyblock", "minigames", "parkour", "speedrun", "roleplay", "economy", "events", "streaming",
];
pub const INTERESTS_MAX: usize = 5;
/// What a player can let friends and followers know (`dev.lumora.social.model.Activity.Kind`).
pub const DEEDS: &[&str] = &["rank", "cosmetic", "server", "milestone"];
/// The same numbers as in Java: players in one list of suggestions, activities in one page, servers kept of two friends.
pub const SUGGESTIONS_MAX: usize = 30;
pub const ACTIVITY_PAGE: usize = 50;
pub const SHARED_SERVERS_MAX: usize = 10;
pub const FRIENDSHIP_MAX: i64 = 10;
/// Patterns behind the head of a profile; the first one is the standard.
const BANNERS: &[&str] = &["plain", "gradient", "waves", "blocks", "stars", "stripes"];
pub const NOTICES_MAX: usize = 100;
/// What stays on this computer (see `notes`), in characters.
pub const NOTE_MAX: usize = 500;
pub const TAGS_MAX: usize = 10;
pub const TAG_MAX: usize = 24;
pub const FOLDER_NAME_MAX: usize = 32;

const ALL_LEVELS: &[&str] = &["everyone", "friends_of_friends", "friends", NOBODY];
const STRANGERS: &[&str] = &["everyone", "friends_of_friends", NOBODY];
const FRIENDS_ONLY: &[&str] = &["friends", NOBODY];
pub const NOBODY: &str = "nobody";
/// Who may do or see what (`dev.lumora.social.model.Privacy`): the key, the levels that have an effect, the standard.
pub const PRIVACY_KEYS: &[(&str, &[&str], &str)] = &[
    ("online", ALL_LEVELS, "friends"),
    ("last_seen", ALL_LEVELS, "friends"),
    ("activity", ALL_LEVELS, "friends"),
    ("server", ALL_LEVELS, "friends"),
    ("status_text", ALL_LEVELS, "friends"),
    ("profile", ALL_LEVELS, "everyone"),
    ("friend_list", ALL_LEVELS, NOBODY),
    ("requests", STRANGERS, "everyone"),
    ("search", STRANGERS, "everyone"),
    ("messages", FRIENDS_ONLY, "friends"),
    ("groups", FRIENDS_ONLY, "friends"),
    ("party", ALL_LEVELS, "friends"),
    ("about", ALL_LEVELS, "friends"),
    ("links", ALL_LEVELS, "friends"),
    ("favorite_servers", ALL_LEVELS, "friends"),
    ("joined", ALL_LEVELS, "friends"),
    ("playtime", ALL_LEVELS, NOBODY),
    ("stats", ALL_LEVELS, NOBODY),
    ("discover", STRANGERS, NOBODY),
    ("follow", ALL_LEVELS, NOBODY),
    ("feed", ALL_LEVELS, "friends"),
];
/// What an older server does not know.
pub const PRIVACY_LATER: &[&str] = &["about", "links", "favorite_servers", "joined", "playtime", "stats", "discover", "follow", "feed"];

/// Icons a group or role may use; unknown keys fall back to "circle".
const ICONS: &[&str] = &["circle", "crown", "shield", "sword", "star", "bow", "pickaxe", "heart", "flame", "bolt", "gem", "flag"];
/// Colors a group or role may use (RGB).
const COLORS: &[u32] = &[0x18B4CC, 0x4F7CFF, 0x8B5CF6, 0xEC4899, 0xF2555A, 0xF5B342, 0x3DD68C, 0x22C3A6, 0x98A1AD, 0xE8EAED];

/// Control, format (bidi overrides, zero-width), private and unassigned characters.
static UNWANTED: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\p{C}").expect("character class"));

/// Normalises text of a player: control and format characters and Minecraft formatting codes (§x) go, whitespace runs
/// collapse (line breaks become spaces unless `multiline`, then at most one empty line in a row), and the result has at
/// most `max` characters.
pub fn clean(s: &str, max: usize, multiline: bool) -> String {
    let mut out = String::with_capacity(s.len().min(max * 4));
    let mut count = 0;
    let mut space = false;
    let mut chars = s.chars();
    while count < max {
        let Some(c) = chars.next() else { break };
        if c == '§' {
            chars.next(); // the formatting code after it
            continue;
        }
        if c == '\n' && multiline {
            if out.ends_with("\n\n") {
                continue;
            }
            out.truncate(out.trim_end_matches(' ').len());
            out.push('\n');
            count += 1;
            space = false;
            continue;
        }
        // the same characters as in Java: launcher and game clean the same file
        if matches!(c, '\u{1c}'..='\u{1f}') || (c.is_whitespace() && c != '\u{85}') {
            space = true;
            continue;
        }
        if (!c.is_ascii() || c.is_ascii_control()) && UNWANTED.is_match(c.encode_utf8(&mut [0; 4])) {
            continue;
        }
        if space && !out.is_empty() && !out.ends_with('\n') {
            out.push(' ');
            count += 1;
            if count >= max {
                break;
            }
        }
        space = false;
        out.push(c);
        count += 1;
    }
    out.trim().to_string()
}

pub fn valid_name(name: &str) -> bool {
    (1..=16).contains(&name.len()) && name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

/// Lumora's own ranks (`dev.lumora.social.model.Rank`); a normal user, a missing or an unknown one is "".
pub fn rank(id: &str) -> &'static str {
    ["lac_plus", "gremium", "team", "founder"].into_iter().find(|r| *r == id).unwrap_or("")
}

/// Profile UUIDs travel without dashes, lower case.
pub fn uuid(s: &str) -> Option<String> {
    let u = s.replace('-', "").to_ascii_lowercase();
    (u.len() == 32 && u.bytes().all(|b| b.is_ascii_hexdigit())).then_some(u)
}

/// A server id to join at Mojang, as the Lumora server makes them: 40 characters, the first one "0". The hash of a
/// Minecraft server never starts with a zero; joining one would let someone play there as this account.
pub fn server_id(s: &str) -> bool {
    s.len() == 40 && s.starts_with('0') && s.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

pub fn icon(key: &str) -> &'static str {
    ICONS.iter().find(|i| **i == key).copied().unwrap_or("circle")
}

pub fn color(rgb: i64) -> u32 {
    let c = (rgb & 0xFF_FFFF) as u32;
    if COLORS.contains(&c) {
        c
    } else {
        COLORS[0]
    }
}

/// The color of a friend or folder: one of the palette, 0 (none) for anything else.
pub fn mark_color(rgb: i64) -> u32 {
    u32::try_from(rgb).ok().filter(|c| COLORS.contains(c)).unwrap_or(0)
}

pub fn interest(id: &str) -> Option<&'static str> {
    INTERESTS.iter().find(|i| **i == id).copied()
}

pub fn deed(id: &str) -> Option<&'static str> {
    DEEDS.iter().find(|d| **d == id).copied()
}

/// "days_30" or "hours_100", what a friendship is honoured for.
pub fn badge(id: &str) -> bool {
    let n = id.strip_prefix("days_").or_else(|| id.strip_prefix("hours_")).unwrap_or("");
    (1..=5).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_digit())
}

pub fn banner(id: &str) -> &'static str {
    BANNERS.iter().find(|b| **b == id).unwrap_or(&BANNERS[0])
}

/// Where else a player can be found: the service, what a name looks like there, and the page in front of the name. Never
/// an address from somebody else, so that a profile cannot lead to any page.
static SERVICES: LazyLock<Vec<(&str, Regex, Option<&str>)>> = LazyLock::new(|| {
    let service = |id, name: &str, page| (id, Regex::new(&format!("^(?:{name})$")).expect("names of a service"), page);
    vec![
        service("discord", "[a-z0-9_][a-z0-9_.]{1,31}", None),
        service("youtube", "[A-Za-z0-9_][A-Za-z0-9_.-]{2,29}", Some("https://www.youtube.com/@")),
        service("twitch", "[A-Za-z0-9_]{3,25}", Some("https://www.twitch.tv/")),
        service("tiktok", "[A-Za-z0-9_][A-Za-z0-9_.]{1,23}", Some("https://www.tiktok.com/@")),
        service("instagram", "[A-Za-z0-9_][A-Za-z0-9_.]{0,29}", Some("https://www.instagram.com/")),
        service("x", "[A-Za-z0-9_]{1,15}", Some("https://x.com/")),
        service("github", "[A-Za-z0-9][A-Za-z0-9-]{0,38}", Some("https://github.com/")),
    ]
});

/// The service, the name as it is stored (without the "@" many write in front) and the page; None if that is no name there.
pub fn link(service: &str, name: &str) -> Option<(&'static str, String, Option<String>)> {
    let (id, names, page) = SERVICES.iter().find(|s| s.0 == service)?;
    let name = name.trim();
    let name = name.strip_prefix('@').unwrap_or(name);
    let name = if *id == "discord" { name.to_lowercase() } else { name.to_string() };
    names.is_match(&name).then(|| (*id, page.map(|p| format!("{p}{name}")), name)).map(|(id, page, name)| (id, name, page))
}

/// The address of a server as it is stored, None if it is none.
pub fn server(address: &str) -> Option<String> {
    static SERVER: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+(:[0-9]{1,5})?$").expect("addresses"));
    let a = address.trim().to_lowercase();
    ((4..=70).contains(&a.len()) && SERVER.is_match(&a)).then_some(a)
}

/// The gemoji name of an emoji, "" for anything else.
pub fn emoji(name: &str) -> &str {
    let ok = |b: u8| b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'_' | b'+' | b'-');
    if name.len() <= 40 && name.bytes().all(ok) {
        name
    } else {
        ""
    }
}

pub fn position(p: i64) -> i64 {
    p.clamp(-POSITION_LIMIT, POSITION_LIMIT)
}

/// The id of a folder: a small number that counts up per account.
pub fn folder_id(id: i64) -> Option<u32> {
    u32::try_from(id).ok().filter(|i| (1..=i32::MAX as u32).contains(i))
}

pub fn privacy_key(key: &str) -> Option<&'static (&'static str, &'static [&'static str], &'static str)> {
    PRIVACY_KEYS.iter().find(|(k, ..)| *k == key)
}

/// An id the server hands out (group, role): lower case letters and digits.
pub fn id(s: &str, max: usize) -> bool {
    (1..=max).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit())
}

/// Conversation id of a direct chat: both UUIDs sorted, so both sides use the same id.
pub fn dm(a: &str, b: &str) -> String {
    if a <= b {
        format!("dm:{a}:{b}")
    } else {
        format!("dm:{b}:{a}")
    }
}

/// The group id of a group conversation (`g:<id>`).
pub fn group_id(conv: &str) -> Option<&str> {
    conv.strip_prefix("g:").filter(|i| !i.is_empty())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cleans_player_text() {
        assert_eq!(clean("  a \t b  ", 50, false), "a b");
        assert_eq!(clean("§cRot§r und §", 50, false), "Rot und");
        assert_eq!(clean("a\u{202e}b\u{200b}c\u{7}d\u{e000}", 50, false), "abcd");
        assert_eq!(clean("a\nb", 50, false), "a b");
        assert_eq!(clean("a  \n\n\n\nb", 50, true), "a\n\nb");
        assert_eq!(clean("abcdef", 3, false), "abc");
        assert_eq!(clean("äöü🎉x", 4, false), "äöü🎉");
        assert_eq!(clean("\n \n", 50, true), "");
        assert_eq!(clean("a\u{1f}b\u{a0}c\u{85}d", 50, false), "a b cd");
    }

    #[test]
    fn names_ids_and_palette() {
        assert!(valid_name("Alex_01") && !valid_name("") && !valid_name("seventeen_letters") && !valid_name("a b"));
        assert_eq!(uuid("069A79F4-44E9-4726-A5BE-FCA90E38AAF5").as_deref(), Some("069a79f444e94726a5befca90e38aaf5"));
        assert_eq!(uuid("x69a79f444e94726a5befca90e38aaf5"), None);
        assert_eq!((icon("crown"), icon("../x")), ("crown", "circle"));
        assert_eq!((color(0xF5B342), color(1)), (0xF5B342, 0x18B4CC));
        assert!(id("ab12", 24) && !id("AB", 24) && !id("", 24));
        assert_eq!((mark_color(0xF5B342), mark_color(1), mark_color(-1), mark_color(i64::MAX)), (0xF5B342, 0, 0, 0));
        assert_eq!((emoji("+1"), emoji("Heart"), emoji("a:b"), emoji(&"a".repeat(41))), ("+1", "", "", ""));
        assert_eq!((folder_id(3), folder_id(0), folder_id(-1), folder_id(1 << 31)), (Some(3), None, None, None));
        assert_eq!((position(5), position(i64::MIN)), (5, -POSITION_LIMIT));
        assert!(PRIVACY_KEYS.iter().all(|(_, levels, standard)| levels.contains(standard) && levels.contains(&NOBODY)));
        assert_eq!(dm("b", "a"), dm("a", "b"));
        assert!(server_id(&"0f".repeat(20)));
        assert!(!server_id(&"f0".repeat(20)), "could be the hash of a Minecraft server");
        assert!(!server_id(&"0".repeat(39)) && !server_id(&"0f".repeat(32)) && !server_id(&"0F".repeat(20)) && !server_id(""));
        assert_eq!((group_id("g:x1"), group_id("dm:a:b"), group_id("g:")), (Some("x1"), None, None));
    }
}
