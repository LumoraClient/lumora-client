//! What is behind a link the player is about to send: title and description of the page. Only the sender asks, and only when
//! told to; whoever gets the message sees the words and asks nobody. The page may be anything, so little is believed: only
//! https, only addresses of the open internet (also after a redirect), only the beginning of the page, and only text.

use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::sync::LazyLock;
use std::time::Duration;

use futures_util::StreamExt;
use regex::Regex;
use reqwest::header::{ACCEPT, CONTENT_TYPE, LOCATION};
use serde::{Deserialize, Serialize};
use tauri::State;
use url::{Host, Url};

use super::model::Failure;
use super::rules;
use crate::{AppState, UiError};

type Result<T> = std::result::Result<T, Failure>;

const READ_MAX: usize = 512 << 10;
const REDIRECTS: usize = 4;
const TIME: Duration = Duration::from_secs(10);

/// The card under a message.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Link {
    pub url: String,
    pub title: String,
    #[serde(default)]
    pub description: String,
}

fn none() -> Failure {
    UiError { key: "chat.link.preview.none".into(), args: Vec::new() }.into()
}

/// An address anybody can reach, not one of this computer or its network.
fn open(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => open_v4(ip),
        IpAddr::V6(ip) => open_v6(ip),
    }
}

fn open_v4(ip: Ipv4Addr) -> bool {
    let [a, b, c, _] = ip.octets();
    let shared = a == 100 && (64..128).contains(&b);
    let special = a == 0 || a >= 224 || a == 192 && b == 0 && matches!(c, 0 | 2) || a == 192 && b == 88 && c == 99 || a == 198 && matches!(b, 18 | 19);
    !(ip.is_private() || ip.is_loopback() || ip.is_link_local() || ip.is_documentation() || shared || special)
}

fn open_v6(ip: Ipv6Addr) -> bool {
    let s = ip.segments();
    // an old address inside a new one leads to the old one
    if let Some(old) = ip.to_ipv4_mapped() {
        return open_v4(old);
    }
    let inside = |hi: u16, lo: u16| open_v4(Ipv4Addr::from((u32::from(hi) << 16) | u32::from(lo)));
    match s {
        [0x2002, hi, lo, ..] => inside(hi, lo),
        [0x64, 0xff9b, 0, 0, 0, 0, hi, lo] => inside(hi, lo),
        // Teredo, documentation and the like; everything in use is within 2000::/3
        [0x2001, 0..0x200, ..] | [0x2001, 0xdb8, ..] | [0x3fff, 0..0x1000, ..] => false,
        [first, ..] => first & 0xe000 == 0x2000,
    }
}

/// Where a page is, and that this may be asked.
async fn places(url: &Url) -> Result<Vec<SocketAddr>> {
    let port = url.port().unwrap_or(443);
    if url.scheme() != "https" || port != 443 || !url.username().is_empty() || url.password().is_some() {
        return Err(none());
    }
    let all: Vec<SocketAddr> = match url.host().ok_or_else(none)? {
        Host::Ipv4(ip) => vec![(ip, port).into()],
        Host::Ipv6(ip) => vec![(ip, port).into()],
        Host::Domain(name) => tokio::net::lookup_host((name, port)).await.map_err(|_| none())?.collect(),
    };
    if all.is_empty() || !all.iter().all(|a| open(a.ip())) {
        return Err(none());
    }
    Ok(all)
}

async fn page(mut url: Url) -> Result<String> {
    for _ in 0..=REDIRECTS {
        let places = places(&url).await?;
        // exactly the addresses that were checked: a second look into the DNS could give others
        let http = reqwest::Client::builder()
            .user_agent("Mozilla/5.0 (compatible; LumoraLinkPreview)")
            .redirect(reqwest::redirect::Policy::none())
            .resolve_to_addrs(url.host_str().unwrap_or_default(), &places)
            .https_only(true)
            .no_proxy()
            .build()
            .map_err(|_| none())?;
        let answer = http.get(url.clone()).header(ACCEPT, "text/html").send().await.map_err(|_| none())?;
        if answer.status().is_redirection() {
            let to = answer.headers().get(LOCATION).and_then(|l| l.to_str().ok()).and_then(|l| url.join(l).ok());
            url = to.ok_or_else(none)?;
            continue;
        }
        let kind = answer.headers().get(CONTENT_TYPE).and_then(|k| k.to_str().ok()).unwrap_or_default().to_ascii_lowercase();
        if !answer.status().is_success() || !kind.starts_with("text/html") && !kind.starts_with("application/xhtml") {
            return Err(none());
        }
        let mut data = Vec::new();
        let mut parts = answer.bytes_stream();
        while let Some(Ok(part)) = parts.next().await {
            data.extend_from_slice(&part[..part.len().min(READ_MAX - data.len())]);
            if data.len() >= READ_MAX {
                break;
            }
        }
        let latin = kind.contains("iso-8859-1") || kind.contains("windows-1252");
        return Ok(if latin { data.iter().map(|b| char::from(*b)).collect() } else { String::from_utf8_lossy(&data).into_owned() });
    }
    Err(none())
}

fn unescaped(text: &str) -> String {
    static ENTITY: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});").expect("regex"));
    let one = |c: &regex::Captures| {
        let name = &c[1];
        let number = match name.strip_prefix('#') {
            Some(n) => n.strip_prefix(['x', 'X']).map_or_else(|| n.parse().ok(), |n| u32::from_str_radix(n, 16).ok()),
            None => match name {
                "amp" => Some(38),
                "lt" => Some(60),
                "gt" => Some(62),
                "quot" => Some(34),
                "apos" => Some(39),
                "nbsp" => Some(32),
                "auml" => Some(228),
                "ouml" => Some(246),
                "uuml" => Some(252),
                "Auml" => Some(196),
                "Ouml" => Some(214),
                "Uuml" => Some(220),
                "szlig" => Some(223),
                "ndash" => Some(8211),
                "mdash" => Some(8212),
                "hellip" => Some(8230),
                _ => None,
            },
        };
        number.and_then(char::from_u32).map_or_else(|| c[0].to_string(), String::from)
    };
    ENTITY.replace_all(text, one).into_owned()
}

/// Title and description out of the head of a page.
fn read(html: &str) -> (String, String) {
    static META: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"(?is)<meta\s(?:[^>"']|"[^"]*"|'[^']*')*>"#).expect("regex"));
    static PART: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"(?is)\b(name|property|content)\s*=\s*(?:"([^"]*)"|'([^']*)')"#).expect("regex"));
    static TITLE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?is)<title[^>]*>(.*?)</title>").expect("regex"));
    let mut found = std::collections::HashMap::new();
    for tag in META.find_iter(html) {
        let (mut name, mut content) = (String::new(), None);
        for part in PART.captures_iter(tag.as_str()) {
            let value = part.get(2).or_else(|| part.get(3)).map_or("", |v| v.as_str());
            if part[1].eq_ignore_ascii_case("content") {
                content = Some(value);
            } else {
                name = value.to_ascii_lowercase();
            }
        }
        if let Some(content) = content.filter(|c| !c.trim().is_empty()) {
            found.entry(name).or_insert_with(|| content.to_string());
        }
    }
    let mut first = |names: &[&str]| names.iter().find_map(|n| found.remove(*n));
    let title = first(&["og:title", "twitter:title"]).or_else(|| TITLE.captures(html).map(|c| c[1].to_string()));
    let description = first(&["og:description", "twitter:description", "description"]);
    let clean = |text: Option<String>, max| rules::clean(&unescaped(&text.unwrap_or_default()), max, false);
    (clean(title, lumora_e2ee::MAX_TITLE), clean(description, lumora_e2ee::MAX_DESCRIPTION))
}

/// The card for a link in a message that is not sent yet.
#[tauri::command]
pub async fn social_link_look(state: State<'_, AppState>, me: String, url: String) -> Result<Link> {
    state.social.of(&me)?;
    let address = Url::parse(&url).map_err(|_| none())?;
    let url = address.to_string(); // without letters that only look like others
    let html = tokio::time::timeout(TIME, page(address)).await.map_err(|_| none())??;
    let (title, description) = tauri::async_runtime::spawn_blocking(move || read(&html)).await.map_err(|_| none())?;
    if title.is_empty() || url.len() > lumora_e2ee::MAX_ADDRESS {
        return Err(none());
    }
    Ok(Link { url, title, description })
}

/// Opens the link of a message in the browser.
#[tauri::command]
pub fn social_link_open(url: String) -> std::result::Result<(), UiError> {
    let failed = || UiError { key: "error.open_link".into(), args: Vec::new() };
    let address = Url::parse(&url).ok().filter(|u| matches!(u.scheme(), "https" | "http") && u.has_host() && u.username().is_empty());
    tauri_plugin_opener::open_url(address.ok_or_else(failed)?.as_str(), None::<&str>).map_err(|_| failed())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_open_internet() {
        for ip in ["93.184.215.14", "1.1.1.1", "100.63.0.1", "172.32.0.1", "2606:4700::1111", "2a01:4f8::1", "64:ff9b::101:101"] {
            assert!(open(ip.parse().unwrap()), "{ip}");
        }
        for ip in [
            "127.0.0.1", "10.0.0.1", "192.168.1.1", "172.16.0.1", "169.254.169.254", "100.64.0.1", "0.0.0.0", "224.0.0.1", "255.255.255.255",
            "198.18.0.1", "192.0.2.1", "::", "::1", "fe80::1", "fc00::1", "ff02::1", "::ffff:127.0.0.1", "::ffff:10.0.0.1", "2002:7f00:1::",
            "2002:a00:1::", "64:ff9b::7f00:1", "2001::1", "2001:db8::1", "::7f00:1",
        ] {
            assert!(!open(ip.parse().unwrap()), "{ip}");
        }
    }

    #[tokio::test]
    async fn nothing_but_plain_https() {
        for url in ["http://example.com/", "https://127.0.0.1/", "https://[::1]/", "https://localhost/", "https://1.1.1.1:8443/", "https://a:b@1.1.1.1/", "file:///c:/x"] {
            assert!(places(&Url::parse(url).unwrap()).await.is_err(), "{url}");
        }
        assert_eq!(places(&Url::parse("https://1.1.1.1/x").unwrap()).await.map_err(|_| ()).unwrap().len(), 1);
    }

    #[test]
    fn the_words_of_a_page() {
        let page = r#"<html><head><TITLE>Falsch</TITLE><meta content='Ein &quot;Titel&quot; &amp; mehr' property="og:title">
            <META NAME="description" CONTENT="Zeile 1
            Zeile &#50; &uuml; <b>">
            <meta name="x" content="> y"></head></html>"#;
        assert_eq!(read(page), ("Ein \"Titel\" & mehr".into(), "Zeile 1 Zeile 2 ü <b>".into()));
        assert_eq!(read("<title>\n Nur &lt;das&gt; </title>"), ("Nur <das>".into(), String::new()));
        assert_eq!(read("nichts"), (String::new(), String::new()));
        assert_eq!(read(&format!("<title>{}</title>", "x".repeat(5000))).0.chars().count(), lumora_e2ee::MAX_TITLE);
    }
}
