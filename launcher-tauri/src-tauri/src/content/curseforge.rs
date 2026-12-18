//! CurseForge through the official CurseForge for Studios API (api.curseforge.com). It needs an API key: Lumora ships
//! none (no built-in credentials), the player enters their own under Optionen › Integrationen; without a key the
//! provider is not available and is never asked. The key travels only in the `x-api-key` header and is never logged.
//! Files whose author does not allow third-party downloads come without a download URL; they are shown with the reason
//! and a link to their page, never fetched another way. Files are verified with the SHA-1 CurseForge publishes.
//! Port of the Java `CurseForgeProvider` and `CurseForgeFingerprint`.

use std::collections::HashMap;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::{Arc, RwLock};
use std::time::Duration;

use serde_json::{json, Value};
use zeroize::Zeroizing;

use super::api::{enc, parse, Api, ApiError};
use super::json::*;
use super::model::*;
use crate::game::error::{GResult, GameError};

pub const API: &str = "https://api.curseforge.com";
pub const MINECRAFT: u32 = 432;

/// The player's key, shared with the settings page; None = CurseForge off.
pub type KeySource = Arc<RwLock<Option<Zeroizing<String>>>>;

pub struct CurseForge {
    api: Api,
    base: String,
    key: KeySource,
    categories: tokio::sync::Mutex<HashMap<u32, Vec<Category>>>,
}

pub fn class_id(t: ProjectType) -> u32 {
    match t {
        ProjectType::Mod => 6,
        ProjectType::Modpack => 4471,
        ProjectType::Resourcepack => 12,
        ProjectType::Shader => 6552,
        ProjectType::Datapack => 6945,
    }
}

fn type_of(class_id: i64) -> ProjectType {
    match class_id {
        4471 => ProjectType::Modpack,
        12 => ProjectType::Resourcepack,
        6552 => ProjectType::Shader,
        6945 => ProjectType::Datapack,
        _ => ProjectType::Mod,
    }
}

/// Mod loader type ids (1 Forge, 4 Fabric, 5 Quilt, 6 NeoForge); 0 = any.
fn loader_type(loader: &str) -> u32 {
    match loader {
        "forge" => 1,
        "fabric" => 4,
        "quilt" => 5,
        "neoforge" => 6,
        _ => 0,
    }
}

fn loader_name(t: i64) -> Option<&'static str> {
    match t {
        1 => Some("forge"),
        4 => Some("fabric"),
        5 => Some("quilt"),
        6 => Some("neoforge"),
        _ => None,
    }
}

fn number_ok(s: &str) -> bool {
    !s.is_empty() && s.len() <= 10 && s.bytes().all(|b| b.is_ascii_digit())
}

fn slug_ok(s: &str) -> bool {
    !s.is_empty() && s.len() <= 80 && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
}

fn version_ok(s: &str) -> bool {
    !s.is_empty() && s.len() <= 32 && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'_' || b == b'-')
}

pub fn page_url(t: Option<ProjectType>, id_or_slug: &str) -> String {
    let section = match t.unwrap_or(ProjectType::Mod) {
        ProjectType::Modpack => "modpacks",
        ProjectType::Resourcepack => "texture-packs",
        ProjectType::Shader => "shaders",
        ProjectType::Datapack => "data-packs",
        ProjectType::Mod => "mc-mods",
    };
    format!("https://www.curseforge.com/minecraft/{section}/{id_or_slug}")
}

impl CurseForge {
    pub fn new(http: reqwest::Client, key: KeySource) -> Self {
        Self { api: Api::new(http, 300, 0), base: API.into(), key, categories: Default::default() }
    }

    #[cfg(test)]
    pub fn for_tests(base: &str, key: &str) -> Self {
        Self { api: Api::for_tests(0), base: base.into(), key: Arc::new(RwLock::new(Some(Zeroizing::new(key.into())))), categories: Default::default() }
    }

    pub fn available(&self) -> bool {
        self.key.read().unwrap().as_ref().is_some_and(|k| !k.trim().is_empty())
    }

    fn key(&self) -> GResult<Zeroizing<String>> {
        self.key
            .read()
            .unwrap()
            .as_ref()
            .filter(|k| !k.trim().is_empty())
            .map(|k| Zeroizing::new(k.trim().to_string()))
            .ok_or_else(|| GameError::new("discover.curseforge.key", &[]))
    }

    fn map_err(e: ApiError) -> GameError {
        if matches!(e.status, Some(401 | 403)) {
            GameError::new("curseforge.error.key", &[])
        } else {
            GameError::plain(e.detail)
        }
    }

    async fn get(&self, url: &str, ttl: Duration) -> GResult<Value> {
        let key = self.key()?;
        let body = self.api.get(url, ttl, &[("x-api-key", key.as_str())]).await.map_err(Self::map_err)?;
        parse(&body, "CurseForge")
    }

    async fn post(&self, url: &str, body: &Value) -> GResult<Value> {
        let key = self.key()?;
        let body = self.api.post(url, &body.to_string(), &[("x-api-key", key.as_str())]).await.map_err(Self::map_err)?;
        parse(&body, "CurseForge")
    }

    pub async fn search(&self, q: &SearchQuery) -> GResult<SearchPage> {
        let t = q.project_type.unwrap_or(ProjectType::Mod);
        let page_size = q.limit.min(50);
        let index = q.offset.min(10_000 - page_size);
        let mut url = format!("{}/v1/mods/search?gameId={MINECRAFT}&classId={}&index={index}&pageSize={page_size}", self.base, class_id(t));
        if !q.text.is_empty() {
            url.push_str(&format!("&searchFilter={}", enc(&q.text)));
        }
        let sort = match q.sort {
            Sort::Downloads => 6,
            Sort::Follows => 2,
            Sort::Newest => 11,
            Sort::Updated => 3,
            Sort::Relevance if q.text.is_empty() => 2,
            Sort::Relevance => 0,
        };
        if sort > 0 {
            url.push_str(&format!("&sortField={sort}&sortOrder=desc"));
        }
        if let Some(v) = q.game_version.as_deref().filter(|v| version_ok(v)) {
            url.push_str(&format!("&gameVersion={}", enc(v)));
            // a loader filter needs a game version (API rule); the best match decides
            let lt = q.loaders.first().map(|l| loader_type(l)).unwrap_or(0);
            if lt > 0 {
                url.push_str(&format!("&modLoaderType={lt}"));
            }
        }
        let cats = self.category_ids(t, &q.categories).await;
        if !cats.is_empty() {
            url.push_str(&format!("&categoryIds={}", enc(&json!(cats.iter().take(10).collect::<Vec<_>>()).to_string())));
        }
        let o = self.get(&url, Duration::from_secs(180)).await?;
        let data = o.get("data").and_then(Value::as_array).ok_or_else(|| GameError::plain("Unexpected search answer from CurseForge"))?;
        let hits: Vec<ProjectSummary> = data.iter().filter_map(summary).collect();
        let total = o.get("pagination").map(|p| num_of(p, "totalCount").min(10_000)).unwrap_or(hits.len() as i64);
        Ok(SearchPage { hits, offset: q.offset, total: total.max(0) as u32 })
    }

    /// Category ids for CurseForge category names the query names (Lumora maps its categories to names).
    async fn category_ids(&self, t: ProjectType, wanted: &[String]) -> Vec<u32> {
        if wanted.is_empty() {
            return Vec::new();
        }
        let Ok(list) = self.categories_of(class_id(t)).await else { return Vec::new() };
        let mut out = Vec::new();
        for c in &list {
            let name = norm(&c.name);
            let header = norm(c.header.as_deref().unwrap_or(""));
            for w in wanted {
                let n = norm(w);
                if !n.is_empty() && (name == n || header == n || name.starts_with(&n)) {
                    if let Ok(id) = c.id.parse::<u32>() {
                        if !out.contains(&id) {
                            out.push(id);
                        }
                    }
                }
            }
        }
        out
    }

    pub async fn project(&self, id_or_slug: &str) -> GResult<Project> {
        let id = self.resolve_id(id_or_slug).await?;
        let m = self.get(&format!("{}/v1/mods/{id}", self.base), Duration::from_secs(600)).await?;
        let m = m.get("data").ok_or_else(|| GameError::plain("Unexpected project answer from CurseForge"))?;
        let body = match self.get(&format!("{}/v1/mods/{id}/description", self.base), Duration::from_secs(1800)).await {
            Ok(d) => d.get("data").and_then(Value::as_str).map(str::to_string),
            Err(_) => None, // the description is optional
        };
        let s = summary(m).ok_or_else(|| GameError::plain("Unexpected project answer from CurseForge"))?;
        let gallery = array_of(m, "screenshots")
            .iter()
            .map(|g| GalleryImage {
                url: str_of(g, "thumbnailUrl").or_else(|| str_of(g, "url")),
                raw_url: str_of(g, "url"),
                title: str_of(g, "title"),
                description: str_of(g, "description"),
                featured: false,
            })
            .collect();
        let mut links = Vec::new();
        let mut page = page_url(s.project_type, s.slug.as_deref().unwrap_or(&s.id));
        if let Some(l) = m.get("links") {
            for (key, field) in [("source", "sourceUrl"), ("issues", "issuesUrl"), ("wiki", "wikiUrl")] {
                if let Some(u) = str_of(l, field).filter(|u| u.starts_with("https://")) {
                    links.push((key.to_string(), u));
                }
            }
            if let Some(w) = str_of(l, "websiteUrl").filter(|u| u.starts_with("https://")) {
                page = w;
            }
        }
        Ok(Project { summary: s, body, gallery, links, donations: Vec::new(), license_name: None, license_url: None, page_url: page })
    }

    async fn resolve_id(&self, id_or_slug: &str) -> GResult<String> {
        if number_ok(id_or_slug) {
            return Ok(id_or_slug.to_string());
        }
        if !slug_ok(id_or_slug) {
            return Err(GameError::plain(format!("invalid CurseForge id: {id_or_slug}")));
        }
        let found = self.get(&format!("{}/v1/mods/search?gameId={MINECRAFT}&slug={}", self.base, enc(id_or_slug)), Duration::from_secs(600)).await?;
        array_of(&found, "data")
            .first()
            .map(|d| num_of(d, "id").to_string())
            .ok_or_else(|| GameError::plain(format!("CurseForge project {id_or_slug} not found")))
    }

    pub async fn projects(&self, ids: &[String]) -> GResult<Vec<ProjectSummary>> {
        let numbers: Vec<u64> = ids.iter().filter(|i| number_ok(i)).filter_map(|i| i.parse().ok()).collect();
        if numbers.is_empty() {
            return Ok(Vec::new());
        }
        let o = self.post(&format!("{}/v1/mods", self.base), &json!({"modIds": numbers})).await?;
        Ok(array_of(&o, "data").iter().filter_map(summary).collect())
    }

    pub async fn versions(&self, project_id: &str, loaders: &[String], game_versions: &[String]) -> GResult<Vec<ProjectVersion>> {
        let id = self.resolve_id(project_id).await?;
        let gv = (game_versions.len() == 1 && version_ok(&game_versions[0])).then(|| game_versions[0].clone());
        let mut out = Vec::new();
        let mut index = 0;
        while index < 500 {
            let mut url = format!("{}/v1/mods/{id}/files?pageSize=50&index={index}", self.base);
            if let Some(v) = &gv {
                url.push_str(&format!("&gameVersion={}", enc(v)));
            }
            let o = self.get(&url, Duration::from_secs(300)).await?;
            let data = array_of(&o, "data");
            if data.is_empty() {
                break;
            }
            for f in data {
                let Some(v) = version(f) else { continue };
                let loader_fits = loaders.is_empty() || v.loaders.is_empty() || v.loaders.iter().any(|l| loaders.contains(l));
                let version_fits = game_versions.is_empty() || v.game_versions.iter().any(|g| game_versions.contains(g));
                if loader_fits && version_fits {
                    out.push(v);
                }
            }
            let total = o.get("pagination").map(|p| num_of(p, "totalCount")).unwrap_or(0);
            if index + 50 >= total {
                break;
            }
            index += 50;
        }
        sort_newest_first(&mut out);
        Ok(out)
    }

    /// File ids are global: the file id alone identifies a version.
    pub async fn version(&self, version_id: &str) -> GResult<ProjectVersion> {
        if !number_ok(version_id) {
            return Err(GameError::plain(format!("invalid CurseForge file id: {version_id}")));
        }
        let id: u64 = version_id.parse().map_err(|_| GameError::plain("invalid file id"))?;
        self.files(&[id]).await?.into_iter().next().ok_or_else(|| GameError::plain(format!("CurseForge file {version_id} not found")))
    }

    /// Several files by id.
    pub async fn files(&self, ids: &[u64]) -> GResult<Vec<ProjectVersion>> {
        let mut out = Vec::new();
        for chunk in ids.chunks(200) {
            let o = self.post(&format!("{}/v1/mods/files", self.base), &json!({"fileIds": chunk})).await?;
            out.extend(array_of(&o, "data").iter().filter_map(version));
        }
        Ok(out)
    }

    /// Release notes of one file (HTML).
    pub async fn changelog(&self, project_id: &str, file_id: &str) -> GResult<Option<String>> {
        if !number_ok(project_id) || !number_ok(file_id) {
            return Ok(None);
        }
        let o = self.get(&format!("{}/v1/mods/{project_id}/files/{file_id}/changelog", self.base), Duration::from_secs(1800)).await?;
        Ok(o.get("data").and_then(Value::as_str).map(str::to_string))
    }

    /// The versions of local files, found by their fingerprint.
    pub async fn identify(&self, files: &[PathBuf]) -> GResult<HashMap<PathBuf, ProjectVersion>> {
        let mut by_print: HashMap<u32, PathBuf> = HashMap::new();
        for f in files {
            let (f2, f3) = (f.clone(), f.clone());
            if let Ok(Ok(p)) = tokio::task::spawn_blocking(move || fingerprint_file(&f2)).await {
                by_print.insert(p, f3);
            }
        }
        let mut out = HashMap::new();
        if by_print.is_empty() {
            return Ok(out);
        }
        let prints: Vec<u32> = by_print.keys().copied().collect();
        let o = self.post(&format!("{}/v1/fingerprints/{MINECRAFT}", self.base), &json!({"fingerprints": prints})).await?;
        for m in o.get("data").map(|d| array_of(d, "exactMatches")).unwrap_or(&[]) {
            let Some(file) = m.get("file") else { continue };
            let print = num_of(file, "fileFingerprint");
            if let (Some(v), Some(p)) = (version(file), u32::try_from(print).ok().and_then(|p| by_print.get(&p))) {
                out.insert(p.clone(), v);
            }
        }
        Ok(out)
    }

    pub async fn categories(&self) -> GResult<Vec<Category>> {
        let mut all = Vec::new();
        for t in ProjectType::ALL {
            all.extend(self.categories_of(class_id(t)).await?);
        }
        Ok(all)
    }

    async fn categories_of(&self, class: u32) -> GResult<Vec<Category>> {
        if let Some(list) = self.categories.lock().await.get(&class) {
            return Ok(list.clone());
        }
        let o = self.get(&format!("{}/v1/categories?gameId={MINECRAFT}&classId={class}", self.base), Duration::from_secs(86_400)).await?;
        let data = array_of(&o, "data");
        let names: HashMap<i64, String> = data.iter().filter_map(|c| Some((num_of(c, "id"), str_of(c, "name")?))).collect();
        let list: Vec<Category> = data
            .iter()
            .filter_map(|c| {
                Some(Category {
                    id: num_of(c, "id").to_string(),
                    name: str_of(c, "name")?,
                    project_type: Some(type_of(class as i64)),
                    header: c.get("parentCategoryId").and_then(Value::as_i64).and_then(|p| names.get(&p).cloned()),
                })
            })
            .collect();
        self.categories.lock().await.insert(class, list.clone());
        Ok(list)
    }
}

fn norm(s: &str) -> String {
    s.to_lowercase().chars().filter(|c| c.is_ascii_alphanumeric()).collect()
}

pub fn summary(m: &Value) -> Option<ProjectSummary> {
    let author = array_of(m, "authors").first().and_then(|a| str_of(a, "name"));
    let icon = m.get("logo").and_then(|l| str_of(l, "thumbnailUrl"));
    let categories = array_of(m, "categories").iter().filter_map(|c| str_of(c, "name")).collect();
    let mut loaders: Vec<String> = Vec::new();
    let mut versions: Vec<String> = Vec::new();
    for f in array_of(m, "latestFilesIndexes") {
        if let Some(l) = f.get("modLoader").and_then(Value::as_i64).and_then(loader_name) {
            if !loaders.iter().any(|x| x == l) {
                loaders.push(l.into());
            }
        }
        if let Some(v) = str_of(f, "gameVersion") {
            if !versions.contains(&v) {
                versions.push(v);
            }
        }
    }
    let featured = array_of(m, "screenshots").first().and_then(|s| str_of(s, "url"));
    let class = m.get("classId").and_then(Value::as_i64).unwrap_or(6);
    let id = m.get("id").and_then(Value::as_i64)?;
    Some(ProjectSummary {
        platform: Platform::Curseforge,
        id: id.to_string(),
        slug: str_of(m, "slug"),
        title: str_of(m, "name")?,
        description: str_of(m, "summary"),
        author,
        downloads: num_of(m, "downloadCount"),
        follows: num_of(m, "thumbsUpCount"),
        icon_url: icon,
        categories,
        loaders,
        game_versions: versions,
        updated: time_of(m, "dateModified"),
        created: time_of(m, "dateReleased"),
        license: None,
        project_type: Some(type_of(class)),
        featured_image: featured,
        client: Side::Unknown,
        server: Side::Unknown,
    })
}

/// One file as a version; None without a usable SHA-1 (nothing to verify against).
pub fn version(f: &Value) -> Option<ProjectVersion> {
    let file_name = str_of(f, "fileName")?;
    let sha1 = array_of(f, "hashes")
        .iter()
        .filter(|h| num_of(h, "algo") == 1)
        .filter_map(|h| str_of(h, "value"))
        .next_back()
        .filter(|s| s.len() == 40 && s.bytes().all(|b| b.is_ascii_hexdigit()))?
        .to_ascii_lowercase();
    let mut versions = Vec::new();
    let mut loaders: Vec<String> = Vec::new();
    for g in array_of(f, "gameVersions").iter().filter_map(Value::as_str) {
        let lower = g.to_lowercase();
        if matches!(lower.as_str(), "forge" | "fabric" | "quilt" | "neoforge") {
            if !loaders.contains(&lower) {
                loaders.push(lower);
            }
        } else if is_game_version(g) {
            versions.push(g.to_string());
        }
    }
    if loaders.is_empty() && file_name.to_lowercase().ends_with(".jar") {
        loaders.push("forge".into()); // very old files carry no loader tag; they are Forge mods
    }
    let url = str_of(f, "downloadUrl").filter(|u| u.starts_with("https://"));
    let deps = array_of(f, "dependencies")
        .iter()
        .filter_map(|d| {
            let kind = match num_of(d, "relationType") {
                3 => DependencyKind::Required,
                2 => DependencyKind::Optional,
                5 => DependencyKind::Incompatible,
                1 | 6 => DependencyKind::Embedded,
                _ => return None, // tools (4) are not installed
            };
            let id = d.get("modId").and_then(Value::as_i64)?;
            Some(Dependency { project_id: Some(id.to_string()), version_id: None, file_name: None, kind })
        })
        .collect();
    let channel = match num_of(f, "releaseType") {
        2 => Channel::Beta,
        3 => Channel::Alpha,
        _ => Channel::Release,
    };
    let display = str_of(f, "displayName");
    Some(ProjectVersion {
        platform: Platform::Curseforge,
        project_id: f.get("modId").and_then(Value::as_i64)?.to_string(),
        id: f.get("id").and_then(Value::as_i64)?.to_string(),
        name: display.clone(),
        number: display.unwrap_or_else(|| file_name.clone()),
        channel,
        published: time_of(f, "fileDate"),
        game_versions: versions,
        loaders,
        files: vec![ProjectFile { url, file_name, size: num_of(f, "fileLength"), sha1: Some(sha1), sha512: None, primary: true }],
        dependencies: deps,
        downloads: num_of(f, "downloadCount"),
        changelog: None,
    })
}

/// "1.20.1", "1.21", "24w10a" (snapshots), "1.20.1-pre1".
fn is_game_version(s: &str) -> bool {
    let (base, _) = s.split_once('-').unwrap_or((s, ""));
    let parts: Vec<&str> = base.split('.').collect();
    let dotted = parts.len() >= 2 && parts.iter().all(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()));
    let snapshot = s.find('w').is_some_and(|i| {
        let (y, rest) = s.split_at(i);
        !y.is_empty() && y.bytes().all(|b| b.is_ascii_digit()) && rest.len() == 4 && rest[1..3].bytes().all(|b| b.is_ascii_digit()) && rest.as_bytes()[3].is_ascii_lowercase()
    });
    dotted || snapshot
}

// ---------------------------------------------------------------- fingerprint

const MAX_PRINT_BYTES: u64 = 512 * 1024 * 1024;

/// CurseForge's file fingerprint: 32-bit MurmurHash2 (seed 1) over the bytes without 9, 10, 13 and 32.
pub fn fingerprint_file(file: &Path) -> std::io::Result<u32> {
    let len = std::fs::metadata(file)?.len();
    if len > MAX_PRINT_BYTES {
        return Err(std::io::Error::other(format!("file too large for a fingerprint: {}", file.display())));
    }
    let mut normalized = Vec::with_capacity(len as usize);
    let mut buf = vec![0u8; 64 * 1024];
    let mut f = std::fs::File::open(file)?;
    loop {
        let r = f.read(&mut buf)?;
        if r == 0 {
            break;
        }
        normalized.extend(buf[..r].iter().copied().filter(|b| !matches!(b, 9 | 10 | 13 | 32)));
    }
    Ok(murmur2(&normalized))
}

#[cfg(test)]
pub fn fingerprint(data: &[u8]) -> u32 {
    let normalized: Vec<u8> = data.iter().copied().filter(|b| !matches!(b, 9 | 10 | 13 | 32)).collect();
    murmur2(&normalized)
}

/// MurmurHash2, 32 bit, seed 1.
pub fn murmur2(d: &[u8]) -> u32 {
    const M: u32 = 0x5bd1_e995;
    let mut h: u32 = 1 ^ d.len() as u32;
    let (chunks, tail) = d.as_chunks::<4>();
    for c in chunks {
        let mut k = u32::from_le_bytes(*c);
        k = k.wrapping_mul(M);
        k ^= k >> 24;
        k = k.wrapping_mul(M);
        h = h.wrapping_mul(M);
        h ^= k;
    }
    if tail.len() >= 3 {
        h ^= u32::from(tail[2]) << 16;
    }
    if tail.len() >= 2 {
        h ^= u32::from(tail[1]) << 8;
    }
    if !tail.is_empty() {
        h ^= u32::from(tail[0]);
        h = h.wrapping_mul(M);
    }
    h ^= h >> 13;
    h = h.wrapping_mul(M);
    h ^= h >> 15;
    h
}

#[cfg(test)]
mod tests {
    use super::*;
    use wiremock::matchers::{header, method, path, query_param};
    use wiremock::{Mock, MockServer, ResponseTemplate};

    fn file(id: i64, name: &str, url: &str, versions: &[&str]) -> Value {
        json!({"id": id, "modId": 238222, "displayName": format!("JEI {id}"), "fileName": name, "downloadUrl": url, "fileLength": 10,
               "fileDate": "2024-01-01T00:00:00Z", "releaseType": 1, "gameVersions": versions, "fileFingerprint": 1540447798u32,
               "hashes": [{"algo": 2, "value": "abc"}, {"algo": 1, "value": "ABCDEF0123456789ABCDEF0123456789ABCDEF01"}],
               "dependencies": [{"modId": 1, "relationType": 3}, {"modId": 2, "relationType": 4}]})
    }

    #[test]
    fn murmur_matches_curseforge() {
        assert_eq!(murmur2(&[]), 1_540_447_798, "MurmurHash2 seed 1 of nothing");
        assert_eq!(fingerprint(b"a b\r\n\tc"), fingerprint(b"abc"), "whitespace bytes do not count");
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path().join("x.jar");
        std::fs::write(&p, b"hello world").unwrap();
        assert_eq!(fingerprint_file(&p).unwrap(), fingerprint(b"hello world"));
    }

    #[test]
    fn files_become_versions() {
        let v = version(&file(7, "jei.jar", "https://edge.forgecdn.net/files/jei.jar", &["1.20.1", "Forge", "Client", "NeoForge"])).unwrap();
        assert_eq!(v.loaders, vec!["forge", "neoforge"]);
        assert_eq!(v.game_versions, vec!["1.20.1"]);
        assert_eq!(v.files[0].sha1.as_deref(), Some("abcdef0123456789abcdef0123456789abcdef01"));
        assert_eq!(v.dependencies.len(), 1, "tools are not dependencies");
        let blocked = version(&file(8, "x.jar", "http://insecure/x.jar", &["1.20.1"])).unwrap();
        assert!(blocked.files[0].url.is_none(), "only https downloads");
        assert_eq!(blocked.loaders, vec!["forge"], "untagged jars are Forge mods");
        assert!(is_game_version("24w10a") && is_game_version("1.21") && is_game_version("1.20.1-pre1") && !is_game_version("Client"));
    }

    #[tokio::test]
    async fn sends_the_key_and_reports_a_refused_one() {
        let server = MockServer::start().await;
        Mock::given(method("GET"))
            .and(path("/v1/mods/search"))
            .and(header("x-api-key", "player-key"))
            .and(query_param("classId", "6"))
            .respond_with(ResponseTemplate::new(200).set_body_json(json!({"data": [{"id": 238222, "name": "JEI", "slug": "jei", "classId": 6,
                "authors": [{"name": "mezz"}], "latestFilesIndexes": [{"modLoader": 1, "gameVersion": "1.20.1"}]}], "pagination": {"totalCount": 1}})))
            .mount(&server)
            .await;
        let cf = CurseForge::for_tests(&server.uri(), "player-key");
        let page = cf.search(&SearchQuery { limit: 20, ..Default::default() }).await.unwrap();
        assert_eq!(page.hits[0].key(), "curseforge:238222");
        assert_eq!(page.hits[0].loaders, vec!["forge"]);
        let wrong = CurseForge::for_tests(&server.uri(), "other");
        Mock::given(method("GET")).and(path("/v1/mods/search")).respond_with(ResponseTemplate::new(403)).mount(&server).await;
        assert_eq!(wrong.search(&SearchQuery { limit: 20, ..Default::default() }).await.unwrap_err().key, "curseforge.error.key");
        let none = CurseForge::new(reqwest::Client::new(), Arc::new(RwLock::new(None)));
        assert!(!none.available());
    }

    #[tokio::test]
    async fn identifies_files_by_fingerprint() {
        let server = MockServer::start().await;
        Mock::given(method("POST"))
            .and(path("/v1/fingerprints/432"))
            .respond_with(ResponseTemplate::new(200).set_body_json(json!({"data": {"exactMatches": [{"id": 238222,
                "file": file(7, "x.jar", "https://edge.forgecdn.net/x.jar", &["1.20.1", "Forge"])}]}})))
            .mount(&server)
            .await;
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path().join("x.jar");
        std::fs::write(&p, b"").unwrap(); // fingerprint of nothing = 1540447798, as in the answer
        let cf = CurseForge::for_tests(&server.uri(), "k");
        let found = cf.identify(std::slice::from_ref(&p)).await.unwrap();
        assert_eq!(found[&p].id, "7");
    }
}
