//! Language texts on the Rust side (e.g. the browser page after sign-in). Same files as the web view and the
//! Java launcher, embedded at compile time.

use std::collections::HashMap;
use std::sync::OnceLock;

const DE: &str = include_str!("../../resources/lang/de_de.json");
const EN: &str = include_str!("../../resources/lang/en_us.json");

struct Tables {
    lang: &'static str,
    main: HashMap<String, String>,
    english: HashMap<String, String>,
}

/// Language chosen in the settings ("de_de" or "en_us"), set once at start before the first text.
static CHOSEN: OnceLock<bool> = OnceLock::new();

/// Uses the settings' interface language (German unless English was chosen, as the Java launcher).
pub fn init(language: &str) {
    let _ = CHOSEN.set(language != "en_us");
}

fn tables() -> &'static Tables {
    static T: OnceLock<Tables> = OnceLock::new();
    T.get_or_init(|| {
        let german = *CHOSEN.get().unwrap_or(&true);
        let english: HashMap<String, String> = serde_json::from_str(EN).unwrap_or_default();
        let main = if german { serde_json::from_str(DE).unwrap_or_default() } else { english.clone() };
        Tables { lang: if german { "de" } else { "en" }, main, english }
    })
}

/// Two-letter language of the texts in use.
pub fn lang() -> &'static str {
    tables().lang
}

/// Whether there is a text for `key` (a key that comes from outside may be unknown).
pub fn known(key: &str) -> bool {
    let t = tables();
    t.main.contains_key(key) || t.english.contains_key(key)
}

/// Text for `key` with `{0}`, `{1}` … replaced; on macOS `key.macos` comes first where it exists. English, then the key
/// itself as fallback.
pub fn t(key: &str, args: &[&str]) -> String {
    let t = tables();
    let own = if cfg!(target_os = "macos") { t.main.get(&format!("{key}.macos")) } else { None };
    let raw = own.or_else(|| t.main.get(key)).or_else(|| t.english.get(key)).map(String::as_str).unwrap_or(key);
    format_args_into(raw, args)
}

fn format_args_into(raw: &str, args: &[&str]) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut rest = raw;
    while let Some(start) = rest.find('{') {
        out.push_str(&rest[..start]);
        let after = &rest[start + 1..];
        match after.find('}').and_then(|end| after[..end].parse::<usize>().ok().map(|i| (i, end))) {
            Some((i, end)) if i < args.len() => {
                out.push_str(args[i]);
                rest = &after[end + 1..];
            }
            _ => {
                out.push('{');
                rest = after;
            }
        }
    }
    out.push_str(rest);
    out
}

/// Escapes text for HTML.
pub fn html(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;").replace('\'', "&#39;")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn placeholders() {
        assert_eq!(format_args_into("a {0} b {1} {2} {x}", &["1", "2"]), "a 1 b 2 {2} {x}");
        assert_eq!(format_args_into("{", &[]), "{");
    }

    #[test]
    fn known_key_and_fallback() {
        assert_ne!(t("auth.page.success", &[]), "auth.page.success");
        assert_eq!(t("no.such.key", &[]), "no.such.key");
    }

    #[test]
    fn escapes() {
        assert_eq!(html("<a href=\"x\">&'"), "&lt;a href=&quot;x&quot;&gt;&amp;&#39;");
    }
}
