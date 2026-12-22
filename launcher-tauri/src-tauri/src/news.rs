//! News page (stage 5), ported from the Java launcher's `NewsFeed`, `Changelog` and `Article`:
//! - Lumora: the news shipped with the launcher (`news.json`, with article bodies and screenshots) and the complete
//!   `docs/CHANGELOG.md`, both built into the program;
//! - Minecraft: Java Edition news and patch notes from Mojang's launcher content service
//!   (`launchercontent.mojang.com/v2`), the same public files the official launcher shows. Only that host is contacted,
//!   without redirects and with size limits; the last state is cached in `cache/news`, so the page also works offline.
//!
//! The web view names articles, pictures and links by id or by an address this module handed out; every address is
//! checked again here.

use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex};
use std::time::Duration;

use base64::Engine;
use regex::Regex;
use serde::Serialize;
use serde_json::Value;
use sha1::{Digest, Sha1};
use tauri::State;

use crate::i18n::t;
use crate::{AppState, UiError};

type CmdResult<T> = Result<T, UiError>;

const NEWS_JSON: &str = include_str!("../../../launcher-core/src/main/resources/lumora/news.json");
const CHANGELOG_MD: &str = include_str!("../../../docs/CHANGELOG.md");

const BASE: &str = "https://launchercontent.mojang.com";
const LINK_HOSTS: &[&str] = &["www.minecraft.net", "minecraft.net", "help.minecraft.net", "feedback.minecraft.net"];
const MAX_FILE: usize = 4 * 1024 * 1024;
/// Teasers up to this length are the article's subtitle, longer ones its first paragraph.
const SUBTITLE_MAX: usize = 240;

#[derive(Serialize, Clone, Copy, PartialEq, Eq, Debug)]
#[serde(rename_all = "lowercase")]
pub enum Source {
    Lumora,
    Minecraft,
}

/// One news card. `image` is `bundled:<name>.png` or an https address on the content host; `date` is `yyyy-MM-dd`.
#[derive(Serialize, Clone, Debug)]
pub struct Item {
    source: Source,
    id: String,
    title: String,
    text: String,
    date: Option<String>,
    image: Option<String>,
    author: Option<String>,
    #[serde(skip)]
    link: Option<String>,
}

/// One changelog entry: a Lumora release (short list) or Minecraft patch notes (body loaded when opened).
#[derive(Serialize, Clone, Debug)]
pub struct Change {
    source: Source,
    id: String,
    title: String,
    version: String,
    snapshot: bool,
    date: Option<String>,
    image: Option<String>,
    items: Vec<String>,
    /// There is something to open (patch notes with a content file, every Lumora release).
    article: bool,
    #[serde(skip)]
    content_path: Option<String>,
}

/// Texts may use the changelog's inline markup (`**bold**`, `` `code` ``); `Html` is Mojang's patch note body, which
/// the web view reduces to simple text markup before showing it.
#[derive(Serialize, Clone, Debug, PartialEq)]
#[serde(tag = "kind", rename_all = "lowercase")]
pub enum Block {
    Heading { text: String },
    Paragraph { text: String },
    /// An item starting with two spaces is a sub-item of the one before.
    List { items: Vec<String> },
    Image { image: String, caption: Option<String> },
    Section { text: String },
    Html { html: String },
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Article {
    source: Source,
    id: String,
    title: String,
    subtitle: Option<String>,
    date: Option<String>,
    author: String,
    badge: Option<String>,
    hero: Option<String>,
    /// "Open in browser" address (minecraft.net only); opened with `news_open_link` and the article's id.
    link: Option<String>,
    blocks: Vec<Block>,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct Feed {
    items: Vec<Item>,
    changes: Vec<Change>,
}

// ------------------------------------------------------------------------------------------------ helpers

fn s(v: &Value, key: &str) -> String {
    match &v[key] {
        Value::String(s) => s.clone(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

fn filled(s: String) -> Option<String> {
    (!s.trim().is_empty()).then_some(s)
}

fn array<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    v[key].as_array().map(Vec::as_slice).unwrap_or_default()
}

fn strings(v: &Value, key: &str) -> Vec<String> {
    array(v, key).iter().filter_map(|x| x.as_str().map(str::to_string)).collect()
}

/// The day of `2026-09-30` or `2026-09-30T10:00:00.000Z`.
fn date(s: &str) -> Option<String> {
    static DAY: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])(T|$)").unwrap());
    DAY.is_match(s).then(|| s[..10].to_string())
}

/// Newest first, entries without a date last (stable).
fn by_date<T>(list: &mut [T], date: impl Fn(&T) -> Option<String>) {
    list.sort_by_key(|x| std::cmp::Reverse(date(x)));
}

fn bundled_image(name: &str) -> Option<String> {
    static NAME: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[a-z0-9-]+\.png$").unwrap());
    NAME.is_match(name).then(|| format!("bundled:{name}"))
}

// ------------------------------------------------------------------------------------------------ changelog

/// One release of the changelog with its section names and its body.
struct Release {
    version: String,
    date: Option<String>,
    sections: Vec<String>,
    blocks: Vec<Block>,
}

impl Release {
    fn bullets(&self) -> impl Iterator<Item = &String> {
        self.blocks
            .iter()
            .flat_map(|b| match b {
                Block::List { items } => items.as_slice(),
                _ => &[],
            })
            .filter(|i| !i.starts_with("  "))
    }

    /// Short lines for the list: the bold lead of each bullet, else the bullet, shortened to about `max_chars`.
    fn highlights(&self, max: usize, max_chars: usize) -> Vec<String> {
        self.bullets().take(max).map(|i| highlight(i, max_chars)).collect()
    }
}

/// "**Kinobalken:** neue Option …" becomes "Kinobalken"; plain bullets are shortened at a word boundary.
fn highlight(item: &str, max_chars: usize) -> String {
    static LEAD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\*\*(.+?)\*\*\s*(.*)$").unwrap());
    let item = item.trim();
    let text = match LEAD.captures(item) {
        Some(c) => {
            let lead = c[1].trim();
            lead.strip_suffix(':').unwrap_or(lead).to_string()
        }
        None => item.replace("**", "").replace('`', ""),
    };
    let chars: Vec<char> = text.chars().collect();
    if chars.len() <= max_chars {
        return text;
    }
    let cut = chars[..=max_chars].iter().rposition(|c| *c == ' ').filter(|c| *c > max_chars / 2).unwrap_or(max_chars);
    let short: String = chars[..cut].iter().collect();
    format!("{} …", short.trim_end_matches([',', ';', ':', '–', '-']).trim())
}

#[derive(Default)]
struct Body {
    sections: Vec<String>,
    blocks: Vec<Block>,
    items: Vec<String>,
    paragraph: String,
}

impl Body {
    fn line(&mut self, line: &str) {
        let text = line.trim();
        if text.is_empty() {
            self.flush_paragraph();
            return;
        }
        if let Some(h) = line.strip_prefix("### ") {
            self.flush();
            self.sections.push(h.trim().to_string());
            self.blocks.push(Block::Heading { text: h.trim().to_string() });
            return;
        }
        let indent = line.chars().take_while(|c| c.is_whitespace()).count();
        if let Some(bullet) = text.strip_prefix("- ").or_else(|| text.strip_prefix("* ")) {
            self.flush_paragraph();
            let sub = if indent >= 2 && !self.items.is_empty() { "  " } else { "" };
            self.items.push(format!("{sub}{}", bullet.trim()));
            return;
        }
        if indent >= 2 {
            if let Some(last) = self.items.last_mut() {
                last.push(' ');
                last.push_str(text);
                return;
            }
        }
        self.flush_list();
        if !self.paragraph.is_empty() {
            self.paragraph.push(' ');
        }
        self.paragraph.push_str(text);
    }

    fn flush_list(&mut self) {
        if !self.items.is_empty() {
            self.blocks.push(Block::List { items: std::mem::take(&mut self.items) });
        }
    }

    fn flush_paragraph(&mut self) {
        if !self.paragraph.is_empty() {
            self.blocks.push(Block::Paragraph { text: std::mem::take(&mut self.paragraph) });
        }
    }

    fn flush(&mut self) {
        self.flush_list();
        self.flush_paragraph();
    }
}

/// `## 0.3.29 (2026-11-11)` starts a release, `### …` a section, `- ` a bullet (indented: a sub-bullet, further
/// indented lines continue it), other lines are paragraphs.
fn parse_changelog(markdown: &str) -> Vec<Release> {
    static RELEASE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^##\s+(\d[^\s(]*)\s*(?:\((\d{4}-\d{2}-\d{2})\))?\s*$").unwrap());
    let mut out: Vec<Release> = Vec::new();
    let mut body: Option<Body> = None;
    let finish = |out: &mut Vec<Release>, body: Option<Body>| {
        if let (Some(r), Some(mut b)) = (out.last_mut(), body) {
            b.flush();
            r.sections = b.sections;
            r.blocks = b.blocks;
        }
    };
    for raw in markdown.lines() {
        let line = raw.trim_end();
        if let Some(c) = RELEASE.captures(line) {
            finish(&mut out, body.replace(Body::default()));
            out.push(Release { version: c[1].to_string(), date: c.get(2).and_then(|d| date(d.as_str())), sections: vec![], blocks: vec![] });
        } else if let Some(b) = body.as_mut().filter(|_| !line.starts_with("# ")) {
            b.line(line);
        }
    }
    finish(&mut out, body);
    out
}

// ------------------------------------------------------------------------------------------------ Lumora (built in)

static BUNDLED: LazyLock<Value> = LazyLock::new(|| {
    serde_json::from_str(NEWS_JSON).unwrap_or_else(|e| {
        log::warn!("Bundled news.json unreadable: {e}");
        Value::Null
    })
});
static RELEASES: LazyLock<Vec<Release>> = LazyLock::new(|| parse_changelog(CHANGELOG_MD));

/// Releases a news item belongs to (`"version": "0.3.29"` or a list).
fn versions(news: &Value) -> Vec<String> {
    match &news["version"] {
        Value::Array(_) => strings(news, "version"),
        _ => filled(s(news, "version")).into_iter().collect(),
    }
}

fn news_for(version: &str) -> Option<&'static Value> {
    array(&BUNDLED, "news").iter().find(|n| versions(n).iter().any(|v| v == version))
}

fn lumora_item(o: &Value) -> Item {
    Item {
        source: Source::Lumora,
        id: s(o, "id"),
        title: s(o, "title"),
        text: s(o, "text"),
        date: date(&s(o, "date")),
        image: bundled_image(&s(o, "image")),
        author: filled(s(o, "author")),
        link: None,
    }
}

/// Every release of the changelog; its title is the news item about it, else its first two changes.
fn lumora_change(r: &Release) -> Change {
    let news = news_for(&r.version);
    let lead = r.highlights(2, 60);
    let title = match news {
        Some(n) => s(n, "title"),
        None if !lead.is_empty() => lead.join(" · "),
        None if !r.sections.is_empty() => r.sections.join(" · "),
        None => format!("Lumora {}", r.version),
    };
    Change {
        source: Source::Lumora,
        id: format!("lumora-{}", r.version),
        title,
        version: r.version.clone(),
        snapshot: false,
        date: r.date.clone(),
        image: news.and_then(|n| bundled_image(&s(n, "image"))),
        items: r.highlights(4, 90),
        article: true,
        content_path: None,
    }
}

fn lumora_feed() -> Feed {
    Feed { items: array(&BUNDLED, "news").iter().map(lumora_item).collect(), changes: RELEASES.iter().map(lumora_change).collect() }
}

/// The `body` of a bundled news item: `{"h": …}`, `{"p": …}`, `{"list": […]}`, `{"img": "x.png", "caption": …}`.
fn body(news: &Value) -> Vec<Block> {
    array(news, "body")
        .iter()
        .filter_map(|b| {
            if b.get("h").is_some() {
                Some(Block::Heading { text: s(b, "h") })
            } else if b.get("p").is_some() {
                Some(Block::Paragraph { text: s(b, "p") })
            } else if b.get("list").is_some() {
                Some(Block::List { items: strings(b, "list") })
            } else {
                bundled_image(&s(b, "img")).map(|image| Block::Image { image, caption: filled(s(b, "caption")) })
            }
        })
        .collect()
}

fn push_release(blocks: &mut Vec<Block>, r: &Release) {
    blocks.push(Block::Section { text: format!("{} · Lumora {}", t("news.changelog", &[]), r.version) });
    blocks.extend(r.blocks.iter().cloned());
}

/// The text as subtitle, or as the first paragraph when it is long and there is no body.
fn teaser(text: &str, has_body: bool, blocks: &mut Vec<Block>) -> Option<String> {
    if has_body || text.chars().count() <= SUBTITLE_MAX {
        return filled(text.to_string());
    }
    blocks.push(Block::Paragraph { text: text.to_string() });
    None
}

/// A Lumora news article: the text, its body and the complete changelog of the releases it is about.
fn lumora_article(news: &Value) -> Article {
    let it = lumora_item(news);
    let mut blocks = Vec::new();
    let body = body(news);
    let subtitle = teaser(&it.text, !body.is_empty(), &mut blocks);
    blocks.extend(body);
    let versions = versions(news);
    for r in versions.iter().filter_map(|v| RELEASES.iter().find(|r| r.version == *v)) {
        push_release(&mut blocks, r);
    }
    Article {
        source: Source::Lumora,
        id: it.id,
        title: it.title,
        subtitle,
        date: it.date,
        author: it.author.unwrap_or_else(|| "Lumora".into()),
        badge: versions.last().map(|v| format!("Lumora {v}")),
        hero: it.image,
        link: None,
        blocks,
    }
}

/// The article of a release: the news article about it if there is one, else its complete changelog.
fn release_article(r: &Release) -> Article {
    if let Some(n) = news_for(&r.version) {
        return lumora_article(n);
    }
    let c = lumora_change(r);
    let mut blocks = Vec::new();
    push_release(&mut blocks, r);
    let changes = r.bullets().count();
    let key = if changes == 1 { "news.changes.one" } else { "news.changes.other" };
    Article {
        source: Source::Lumora,
        id: c.id,
        title: c.title,
        subtitle: (!r.sections.is_empty()).then(|| t(key, &[&changes.to_string(), &r.sections.join(", ")])),
        date: c.date,
        author: "Lumora".into(),
        badge: Some(format!("Lumora {}", r.version)),
        hero: None,
        link: None,
        blocks,
    }
}

// ------------------------------------------------------------------------------------------------ Minecraft

fn image_url(path: &str) -> Option<String> {
    (path.starts_with("/v2/images/") && !path.contains("..") && !path.contains(['?', '#', '\\'])).then(|| format!("{BASE}{}", path.replace(' ', "%20")))
}

/// Read-more links only to minecraft.net (https).
fn safe_link(link: &str) -> Option<String> {
    let u = url::Url::parse(link).ok()?;
    let plain = u.username().is_empty() && u.password().is_none() && u.port().is_none();
    (u.scheme() == "https" && plain && LINK_HOSTS.contains(&u.host_str()?)).then(|| u.to_string())
}

fn parse_news(json: &Value) -> Vec<Item> {
    let mut out: Vec<Item> = array(json, "entries")
        .iter()
        .filter(|o| strings(o, "newsType").iter().any(|n| n == "Java") || s(o, "category") == "Minecraft: Java Edition")
        .map(|o| {
            let image = if o["newsPageImage"].is_object() { &o["newsPageImage"] } else { &o["playPageImage"] };
            Item {
                source: Source::Minecraft,
                id: filled(s(o, "id")).unwrap_or_else(|| s(o, "title")),
                title: s(o, "title"),
                text: s(o, "text"),
                date: date(&s(o, "date")),
                image: image_url(&s(image, "url")),
                author: filled(s(o, "category")),
                link: safe_link(&s(o, "readMoreLink")),
            }
        })
        .collect();
    by_date(&mut out, |i| i.date.clone());
    out
}

fn parse_patch_notes(json: &Value) -> Vec<Change> {
    static CONTENT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^javaPatchNotes/[A-Za-z0-9._-]+\.json$").unwrap());
    let mut out: Vec<Change> = array(json, "entries")
        .iter()
        .map(|o| {
            let content_path = Some(s(o, "contentPath")).filter(|p| CONTENT.is_match(p)).map(|p| format!("/v2/{p}"));
            Change {
                source: Source::Minecraft,
                id: s(o, "id"),
                title: s(o, "title"),
                version: s(o, "version"),
                snapshot: s(o, "type").eq_ignore_ascii_case("snapshot"),
                date: date(&s(o, "date")),
                image: image_url(&s(&o["image"], "url")),
                items: vec![],
                article: content_path.is_some(),
                content_path,
            }
        })
        .collect();
    by_date(&mut out, |c| c.date.clone());
    out
}

/// Picture and teaser of a Minecraft news item; the full article is on minecraft.net.
fn minecraft_article(it: &Item) -> Article {
    let mut blocks = Vec::new();
    let subtitle = teaser(&it.text, false, &mut blocks);
    Article {
        source: Source::Minecraft,
        id: it.id.clone(),
        title: it.title.clone(),
        subtitle,
        date: it.date.clone(),
        author: it.author.clone().unwrap_or_else(|| "Minecraft".into()),
        badge: None,
        hero: it.image.clone(),
        link: it.link.clone(),
        blocks,
    }
}

/// Patch notes with their HTML body, or a note when they could not be loaded.
fn patch_notes_article(c: &Change, html: Option<String>) -> Article {
    Article {
        source: Source::Minecraft,
        id: c.id.clone(),
        title: c.title.clone(),
        subtitle: Some(format!("Minecraft: Java Edition {}", c.version)),
        date: c.date.clone(),
        author: "Mojang".into(),
        badge: Some(if c.snapshot { "Snapshot" } else { "Release" }.into()),
        hero: c.image.clone(),
        link: None,
        blocks: vec![match html {
            Some(html) => Block::Html { html },
            None => Block::Paragraph { text: t("news.patch_notes_unreachable", &[]) },
        }],
    }
}

// ------------------------------------------------------------------------------------------------ loading

static HTTP: LazyLock<reqwest::Client> = LazyLock::new(|| {
    reqwest::Client::builder()
        .user_agent("LumoraLauncher")
        .connect_timeout(Duration::from_secs(10))
        .timeout(Duration::from_secs(20))
        .redirect(reqwest::redirect::Policy::none())
        .build()
        .expect("HTTP client")
});
/// Pictures load a few at a time.
static PICTURES: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(4);
/// The Minecraft feeds of this launcher run: articles and links are looked up here, never taken from the web view.
static MINECRAFT: Mutex<Option<Feed>> = Mutex::new(None);

struct Loader<'a> {
    base: &'a str,
    cache: PathBuf,
}

impl Loader<'_> {
    async fn fetch(&self, path: &str) -> Result<Vec<u8>, String> {
        let mut r = HTTP.get(format!("{}{path}", self.base)).send().await.map_err(|e| e.without_url().to_string())?;
        if r.status().as_u16() != 200 {
            return Err(format!("HTTP {}", r.status().as_u16()));
        }
        let mut out = Vec::new();
        while let Some(chunk) = r.chunk().await.map_err(|e| e.without_url().to_string())? {
            if out.len() + chunk.len() > MAX_FILE {
                return Err("too large".into());
            }
            out.extend_from_slice(&chunk);
        }
        Ok(out)
    }

    /// The current file, else its cached copy; only valid JSON replaces the cache.
    async fn json(&self, path: &str, cache_name: &str) -> Option<Value> {
        let file = self.cache.join(cache_name);
        let fresh = self.fetch(path).await.and_then(|b| serde_json::from_slice::<Value>(&b).map(|v| (b, v)).map_err(|e| e.to_string()));
        match fresh {
            Ok((bytes, v)) => {
                store(&file, &bytes);
                Some(v)
            }
            Err(e) => {
                log::info!("Launcher content {path} not loaded ({e}), using the cache");
                serde_json::from_slice(&std::fs::read(file).ok()?).ok()
            }
        }
    }

    /// A picture of the content host, kept on disk; None for any other address.
    async fn image(&self, url: &str) -> Option<Vec<u8>> {
        let path = url.strip_prefix(BASE)?;
        image_url(path)?;
        let file = self.cache.join(format!("img-{}", hex::encode(Sha1::digest(url.as_bytes()))));
        if let Ok(b) = std::fs::read(&file) {
            return Some(b);
        }
        let _slot = PICTURES.acquire().await.ok()?;
        match self.fetch(path).await {
            Ok(b) if mime(&b).is_some() => {
                store(&file, &b);
                Some(b)
            }
            Ok(_) => None,
            Err(e) => {
                log::info!("News picture not available: {e}");
                None
            }
        }
    }
}

fn store(file: &Path, bytes: &[u8]) {
    if let Err(e) = crate::fsutil::write_atomically(file, bytes) {
        log::warn!("News cache not written: {e}");
    }
}

fn mime(b: &[u8]) -> Option<&'static str> {
    match b {
        [0xFF, 0xD8, 0xFF, ..] => Some("image/jpeg"),
        [0x89, b'P', b'N', b'G', ..] => Some("image/png"),
        [b'G', b'I', b'F', b'8', ..] => Some("image/gif"),
        [b'R', b'I', b'F', b'F', _, _, _, _, b'W', b'E', b'B', b'P', ..] => Some("image/webp"),
        _ => None,
    }
}

fn loader(state: &AppState) -> Loader<'static> {
    Loader { base: BASE, cache: state.paths.root().join("cache").join("news") }
}

fn minecraft<T>(find: impl FnOnce(&Feed) -> Option<T>) -> Option<T> {
    MINECRAFT.lock().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(find)
}

// ------------------------------------------------------------------------------------------------ commands

/// Lumora news and changelog (built in).
#[tauri::command]
pub async fn news_lumora() -> Feed {
    lumora_feed()
}

/// Whether there is Lumora news the player has not opened yet (dot on the bell of the navigation).
#[tauri::command]
pub async fn news_unseen(state: State<'_, AppState>) -> CmdResult<bool> {
    let seen = state.game.config().0.list("seenNews");
    Ok(lumora_feed().items.iter().any(|i| !seen.contains(&i.id)))
}

#[tauri::command]
pub async fn news_mark_seen(state: State<'_, AppState>) -> CmdResult<()> {
    let (mut config, _) = state.game.config();
    let ids: Vec<String> = lumora_feed().items.into_iter().map(|i| i.id).collect();
    let seen = config.list("seenNews");
    if ids.iter().any(|i| !seen.contains(i)) {
        config.set("seenNews", ids);
        config.save().map_err(|e| UiError::io("error.plain", e))?;
    }
    Ok(())
}

/// Minecraft: Java Edition news and patch notes (cached copies when offline, empty if they were never loaded).
#[tauri::command]
pub async fn news_minecraft(state: State<'_, AppState>) -> CmdResult<Feed> {
    let l = loader(&state);
    let (news, notes) = tokio::join!(l.json("/v2/news.json", "news.json"), l.json("/v2/javaPatchNotes.json", "javaPatchNotes.json"));
    let feed = Feed { items: news.map(|j| parse_news(&j)).unwrap_or_default(), changes: notes.map(|j| parse_patch_notes(&j)).unwrap_or_default() };
    *MINECRAFT.lock().unwrap_or_else(|e| e.into_inner()) = Some(feed.clone());
    Ok(feed)
}

/// The article of a news card (`change` false) or of a changelog entry; None when there is no such entry.
#[tauri::command]
pub async fn news_article(state: State<'_, AppState>, change: bool, id: String) -> CmdResult<Option<Article>> {
    if !change {
        let own = array(&BUNDLED, "news").iter().find(|n| s(n, "id") == id).map(lumora_article);
        return Ok(own.or_else(|| minecraft(|f| f.items.iter().find(|i| i.id == id).map(minecraft_article))));
    }
    if let Some(r) = id.strip_prefix("lumora-").and_then(|v| RELEASES.iter().find(|r| r.version == v)) {
        return Ok(Some(release_article(r)));
    }
    let Some(c) = minecraft(|f| f.changes.iter().find(|c| c.id == id).cloned()) else { return Ok(None) };
    let Some(path) = &c.content_path else { return Ok(None) };
    let json = loader(&state).json(path, &format!("pn-{}", path.replace('/', "_"))).await;
    let html = json.and_then(|j| filled(s(&j, "body")));
    Ok(Some(patch_notes_article(&c, html)))
}

/// A picture of the Minecraft feeds as a data URL (bundled ones are part of the web view).
#[tauri::command]
pub async fn news_image(state: State<'_, AppState>, url: String) -> CmdResult<Option<String>> {
    let bytes = loader(&state).image(&url).await;
    Ok(bytes.and_then(|b| mime(&b).map(|m| format!("data:{m};base64,{}", base64::engine::general_purpose::STANDARD.encode(&b)))))
}

/// Opens the minecraft.net article of a loaded news item.
#[tauri::command]
pub fn news_open_link(id: String) -> CmdResult<()> {
    let failed = || UiError { key: "error.open_link".into(), args: vec![] };
    let link = minecraft(|f| f.items.iter().find(|i| i.id == id).and_then(|i| i.link.clone())).ok_or_else(failed)?;
    crate::open_external(&link).map_err(|e| {
        log::warn!("Open link failed: {e}");
        failed()
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn minecraft_news_keeps_java_entries_and_safe_links_only() {
        let l = parse_news(&json!({"entries": [
            {"title": "Bedrock only", "category": "Minecraft for Windows", "date": "2026-10-26", "newsType": ["News page", "Bedrock"]},
            {"title": "Java Realms news", "category": "Minecraft: Java Edition", "date": "2026-10-20", "text": "Realms!",
             "newsPageImage": {"url": "/v2/images/realms 772x350.jpg"}, "newsType": ["Java"],
             "readMoreLink": "https://www.minecraft.net/en-us/article/realms", "id": "realms-1"},
            {"title": "Evil link", "category": "Minecraft: Java Edition", "date": "2026-10-22", "newsType": ["Java"],
             "playPageImage": {"url": "/v2/images/../../etc"}, "readMoreLink": "https://evil.example/phish"},
        ]}));
        assert_eq!(l.iter().map(|i| i.title.as_str()).collect::<Vec<_>>(), ["Evil link", "Java Realms news"], "newest first");
        assert_eq!((&l[0].link, &l[0].image), (&None, &None));
        assert_eq!(l[1].image.as_deref(), Some("https://launchercontent.mojang.com/v2/images/realms%20772x350.jpg"));
        assert_eq!(l[1].link.as_deref(), Some("https://www.minecraft.net/en-us/article/realms"));
        assert!(safe_link("https://user@www.minecraft.net/").is_none() && safe_link("http://www.minecraft.net/").is_none());
        assert!(safe_link("https://www.minecraft.net.evil.example/").is_none());
    }

    #[test]
    fn patch_notes_are_sorted_and_content_paths_checked() {
        let l = parse_patch_notes(&json!({"entries": [
            {"title": "Minecraft 26.3", "version": "26.3", "type": "release", "contentPath": "javaPatchNotes/26-3.json", "id": "26-3", "date": "2026-09-30T10:00:00.000Z"},
            {"title": "Snapshot", "version": "26.4-snapshot-6", "type": "snapshot", "contentPath": "javaPatchNotes/26-4.json", "id": "26-4", "date": "2026-10-27T13:40:29.000Z"},
            {"title": "Bad path", "type": "release", "contentPath": "../../secret.json", "id": "bad", "date": "nope"},
        ]}));
        assert_eq!(l.iter().map(|c| c.id.as_str()).collect::<Vec<_>>(), ["26-4", "26-3", "bad"], "no date: last");
        assert!(l[0].snapshot && l[0].article && !l[1].snapshot);
        assert_eq!(l[0].content_path.as_deref(), Some("/v2/javaPatchNotes/26-4.json"));
        assert_eq!(l[1].date.as_deref(), Some("2026-09-30"));
        assert!(!l[2].article, "no traversal out of javaPatchNotes/");
    }

    #[test]
    fn changelog_becomes_releases_with_blocks() {
        let l = parse_changelog("# Changelog\nintro\n\n## 0.3.29 (2026-11-11)\r\n\n### Spielermenü\n- **Kinobalken:** neue Option\n  geht weiter\n  - Unterpunkt\n- `Zweiter` Punkt\n\nEin Absatz\nmit zwei Zeilen\n## 0.3.28\n- a\n");
        assert_eq!(l.len(), 2);
        assert_eq!((l[0].version.as_str(), l[0].date.as_deref()), ("0.3.29", Some("2026-11-11")));
        assert_eq!(l[0].sections, ["Spielermenü"]);
        assert_eq!(
            l[0].blocks,
            [
                Block::Heading { text: "Spielermenü".into() },
                Block::List { items: vec!["**Kinobalken:** neue Option geht weiter".into(), "  Unterpunkt".into(), "`Zweiter` Punkt".into()] },
                Block::Paragraph { text: "Ein Absatz mit zwei Zeilen".into() },
            ]
        );
        assert_eq!(l[0].highlights(4, 90), ["Kinobalken", "Zweiter Punkt"]);
        assert_eq!((l[1].date.as_deref(), l[1].bullets().count()), (None, 1));
        assert_eq!(highlight("Eine lange, schöne Änderung am Launcher", 13), "Eine lange …");
    }

    #[test]
    fn bundled_news_and_changelog_load() {
        let f = lumora_feed();
        assert!(!f.items.is_empty() && f.items.iter().all(|i| !i.id.is_empty() && i.date.is_some()));
        assert!(!f.changes.is_empty() && !f.changes[0].items.is_empty());
        let dir = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../launcher-core/src/main/resources/lumora/news");
        for n in array(&BUNDLED, "news") {
            let a = lumora_article(n);
            let pictures = a.blocks.iter().filter_map(|b| if let Block::Image { image, .. } = b { Some(image) } else { None }).chain(&a.hero);
            for p in pictures {
                assert!(dir.join(p.strip_prefix("bundled:").unwrap()).is_file(), "{p}");
            }
        }
        assert!(RELEASES.iter().all(|r| !release_article(r).blocks.is_empty()));
    }

    #[tokio::test]
    async fn loads_with_cache_and_only_from_the_content_host() {
        use wiremock::{matchers::path, Mock, MockServer, ResponseTemplate};
        let d = tempfile::tempdir().unwrap();
        let server = MockServer::start().await;
        Mock::given(path("/v2/news.json")).respond_with(ResponseTemplate::new(200).set_body_string("{\"entries\":[]}")).up_to_n_times(1).mount(&server).await;
        Mock::given(path("/v2/moved.json")).respond_with(ResponseTemplate::new(302).insert_header("Location", "/v2/news.json")).mount(&server).await;
        let uri = server.uri();
        let l = Loader { base: &uri, cache: d.path().join("news") };
        assert!(l.json("/v2/news.json", "news.json").await.is_some());
        assert!(l.json("/v2/news.json", "news.json").await.is_some(), "404 now: cached copy");
        assert!(l.json("/v2/moved.json", "moved.json").await.is_none(), "redirects are not followed");
        for url in ["https://evil.example/x.jpg", "http://launchercontent.mojang.com/v2/images/a.jpg", "https://launchercontent.mojang.com.evil.example/v2/images/a.jpg", "https://launchercontent.mojang.com/v2/images/../x"] {
            assert!(l.image(url).await.is_none(), "{url}");
        }
        assert_eq!(mime(b"<svg onload=alert(1)>"), None);
    }
}
