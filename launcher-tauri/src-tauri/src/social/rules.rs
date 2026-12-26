//! Limits and input rules of the Lumora Social protocol, as in `dev.lumora.social.Rules` and `Conv`. The server enforces
//! them; the client applies them before sending and to everything it receives.

use std::sync::LazyLock;

use regex::Regex;

/// Protocol version; a server rejects clients with another major version.
pub const PROTOCOL: u32 = 1;
pub const MESSAGE_MAX: usize = 500;
pub const GROUP_NAME_MAX: usize = 32;
pub const GROUP_DESCRIPTION_MAX: usize = 300;
pub const ROLE_NAME_MAX: usize = 20;
pub const PRESENCE_DETAIL_MAX: usize = 64;
pub const HISTORY_PAGE: u32 = 50;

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
        if c.is_whitespace() {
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

/// An id the server hands out (group, role): lower case letters and digits.
pub fn id(s: &str, max: usize) -> bool {
    (1..=max).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit())
}

/// Conversation id of a direct chat: both UUIDs sorted, so both sides use the same id.
#[cfg(test)]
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
    }

    #[test]
    fn names_ids_and_palette() {
        assert!(valid_name("Alex_01") && !valid_name("") && !valid_name("seventeen_letters") && !valid_name("a b"));
        assert_eq!(uuid("069A79F4-44E9-4726-A5BE-FCA90E38AAF5").as_deref(), Some("069a79f444e94726a5befca90e38aaf5"));
        assert_eq!(uuid("x69a79f444e94726a5befca90e38aaf5"), None);
        assert_eq!((icon("crown"), icon("../x")), ("crown", "circle"));
        assert_eq!((color(0xF5B342), color(1)), (0xF5B342, 0x18B4CC));
        assert!(id("ab12", 24) && !id("AB", 24) && !id("", 24));
        assert_eq!(dm("b", "a"), dm("a", "b"));
        assert!(server_id(&"0f".repeat(20)));
        assert!(!server_id(&"f0".repeat(20)), "could be the hash of a Minecraft server");
        assert!(!server_id(&"0".repeat(39)) && !server_id(&"0f".repeat(32)) && !server_id(&"0F".repeat(20)) && !server_id(""));
        assert_eq!((group_id("g:x1"), group_id("dm:a:b"), group_id("g:")), (Some("x1"), None, None));
    }
}
