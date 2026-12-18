//! Version lists of a Maven `maven-metadata.xml` and version ordering, as the Java launcher's `MavenMetadata`. Only the
//! `<version>` elements are needed, so no XML parser (and no entity handling) is involved; values that are not plain
//! version strings are skipped.

use std::cmp::Ordering;
use std::sync::LazyLock;

use regex::Regex;

static VERSION: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"<version>\s*([A-Za-z0-9._+-]{1,80})\s*</version>").expect("valid regex"));
static DIGITS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\d{1,18}").expect("valid regex"));

pub fn versions(xml: &str) -> Vec<String> {
    VERSION.captures_iter(xml).map(|c| c[1].to_string()).collect()
}

/// Newest first by numeric parts ("47.4.10" > "47.4.9"); pre-releases sort below the matching release.
pub fn sort_newest_first(v: &mut [String]) {
    v.sort_by(|a, b| compare(b, a));
}

pub fn compare(a: &str, b: &str) -> Ordering {
    let (x, y) = (numbers(a), numbers(b));
    for i in 0..x.len().max(y.len()) {
        let (p, q) = (x.get(i).copied().unwrap_or(0), y.get(i).copied().unwrap_or(0));
        if p != q {
            return p.cmp(&q);
        }
    }
    let (pre_a, pre_b) = (is_pre_release(a), is_pre_release(b));
    if pre_a != pre_b {
        return if pre_a { Ordering::Less } else { Ordering::Greater };
    }
    // "beta.10" after "beta.9": compare the numbers in the suffix as numbers
    let split = |s: &str| s.split_once(['-', '+']).map(|(_, rest)| rest.to_string());
    if let (Some(sa), Some(sb)) = (split(a), split(b)) {
        if DIGITS.replace_all(&sa, "") == DIGITS.replace_all(&sb, "") {
            for (ma, mb) in DIGITS.find_iter(&sa).zip(DIGITS.find_iter(&sb)) {
                let (na, nb) = (ma.as_str().parse::<u64>().unwrap_or(0), mb.as_str().parse::<u64>().unwrap_or(0));
                if na != nb {
                    return na.cmp(&nb);
                }
            }
        }
    }
    a.cmp(b)
}

/// Beta, alpha, snapshot, pre-release or release candidate.
pub fn is_pre_release(v: &str) -> bool {
    let s = v.to_lowercase();
    ["beta", "alpha", "snapshot", "-pre", "+pre", "-rc", "+rc", "craftmine"].iter().any(|k| s.contains(k))
}

fn numbers(v: &str) -> Vec<u32> {
    // only the release part counts: "21.1.0-beta" -> 21.1.0, "0.20.0-beta.9" -> 0.20.0
    let release = v.split(['-', '+']).next().unwrap_or("");
    release
        .split('.')
        .map(|p| if !p.is_empty() && p.len() <= 9 && p.bytes().all(|b| b.is_ascii_digit()) { p.parse().unwrap_or(0) } else { 0 })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_and_orders_versions() {
        let xml = "<metadata><versioning><versions><version>21.1.9</version><version>21.1.10</version>\
                   <version>21.1.10-beta</version><version>bad version</version><version> 0.20.0-beta.9 </version>\
                   <version>0.20.0-beta.10</version></versions></versioning></metadata>";
        let mut v = versions(xml);
        assert_eq!(v.len(), 5);
        sort_newest_first(&mut v);
        assert_eq!(v, ["21.1.10", "21.1.10-beta", "21.1.9", "0.20.0-beta.10", "0.20.0-beta.9"]);
        assert!(is_pre_release("1.21-rc1") && !is_pre_release("47.4.10"));
    }
}
