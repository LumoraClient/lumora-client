//! Modrinth through its public API v2 (docs.modrinth.com): no key, at most 240 requests a minute, answers cached
//! (search 3 min, project 10 min, versions 5 min, one version 30 min, members 30 min, categories 24 h). Only files with
//! a SHA-512 are offered; source/dev jars are left out. Port of the Java `ModrinthProvider`.

use std::collections::HashMap;
use std::time::Duration;

use regex::Regex;
use serde_json::{json, Value};

use super::api::{enc, parse, Api};
use super::json::*;
use super::model::*;
use crate::game::error::{GResult, GameError};

pub const API: &str = "https://api.modrinth.com/v2";
const REQUESTS_PER_MINUTE: usize = 240;

/// Modrinth tags that are loaders or platforms, not categories.
const LOADERS: &[&str] = &[
    "fabric", "quilt", "forge", "neoforge", "liteloader", "modloader", "rift", "minecraft", "iris", "optifine", "canvas", "vanilla",
    "datapack", "babric", "bta-babric", "legacy-fabric", "ornithe", "nilloader", "java-agent", "bukkit", "paper", "spigot", "purpur",
    "folia", "sponge", "velocity", "bungeecord", "waterfall",
];

fn id_ok(s: &str) -> bool {
    static ID: std::sync::OnceLock<Regex> = std::sync::OnceLock::new();
    ID.get_or_init(|| Regex::new("^[A-Za-z0-9_.-]{1,64}$").unwrap()).is_match(s)
}

fn check_id(s: &str) -> GResult<()> {
    if id_ok(s) {
        Ok(())
    } else {
        Err(GameError::plain(format!("invalid Modrinth id: {s}")))
    }
}

pub struct Modrinth {
    api: Api,
    base: String,
}

impl Modrinth {
    pub fn new(http: reqwest::Client) -> Self {
        Self { api: Api::new(http, 400, REQUESTS_PER_MINUTE), base: API.into() }
    }

    #[cfg(test)]
    pub fn for_tests(base: &str) -> Self {
        Self { api: Api::for_tests(0), base: base.into() }
    }

    pub fn page_url(t: Option<ProjectType>, slug: &str) -> String {
        format!("https://modrinth.com/{}/{}", t.map(ProjectType::id).unwrap_or("project"), slug)
    }

    async fn get(&self, url: &str, ttl: Duration) -> GResult<Value> {
        let body = self.api.get(url, ttl, &[]).await?;
        parse(&body, "Modrinth")
    }

    async fn post(&self, url: &str, body: &Value) -> GResult<Value> {
        let body = self.api.post(url, &body.to_string(), &[]).await?;
        parse(&body, "Modrinth")
    }

    pub async fn search(&self, q: &SearchQuery) -> GResult<SearchPage> {
        let mut url = format!(
            "{}/search?limit={}&offset={}&index={}&facets={}",
            self.base,
            q.limit,
            q.offset,
            index(q.sort),
            enc(&facets(q))
        );
        if !q.text.is_empty() {
            url.push_str(&format!("&query={}", enc(&q.text)));
        }
        parse_search(&self.get(&url, Duration::from_secs(180)).await?)
    }

    pub async fn project(&self, id_or_slug: &str) -> GResult<Project> {
        check_id(id_or_slug)?;
        let p = self.get(&format!("{}/project/{}", self.base, enc(id_or_slug)), Duration::from_secs(600)).await?;
        parse_project(&p)
    }

    pub async fn projects(&self, ids: &[String]) -> GResult<Vec<ProjectSummary>> {
        let mut out = Vec::new();
        for chunk in ids.chunks(100) {
            for id in chunk {
                check_id(id)?;
            }
            let v = self.get(&format!("{}/projects?ids={}", self.base, enc(&json!(chunk).to_string())), Duration::from_secs(600)).await?;
            let arr = v.as_array().ok_or_else(|| GameError::plain("Unexpected projects answer from Modrinth"))?;
            out.extend(arr.iter().filter_map(summary));
        }
        Ok(out)
    }

    /// Team members, the owner first.
    pub async fn authors(&self, project_id: &str) -> GResult<Vec<String>> {
        check_id(project_id)?;
        let v = self.get(&format!("{}/project/{}/members", self.base, enc(project_id)), Duration::from_secs(1800)).await?;
        let mut out = Vec::new();
        for m in v.as_array().map(Vec::as_slice).unwrap_or(&[]) {
            if let Some(name) = m.get("user").and_then(|u| str_of(u, "username")) {
                if str_of(m, "role").is_some_and(|r| r.eq_ignore_ascii_case("owner")) {
                    out.insert(0, name);
                } else {
                    out.push(name);
                }
            }
        }
        Ok(out)
    }

    pub async fn versions(&self, project_id: &str, loaders: &[String], game_versions: &[String]) -> GResult<Vec<ProjectVersion>> {
        check_id(project_id)?;
        let mut url = format!("{}/project/{}/version?include_changelog=true", self.base, enc(project_id));
        if !loaders.is_empty() {
            for l in loaders {
                check_id(l)?;
            }
            url.push_str(&format!("&loaders={}", enc(&json!(loaders).to_string())));
        }
        if !game_versions.is_empty() {
            for g in game_versions {
                check_id(g)?;
            }
            url.push_str(&format!("&game_versions={}", enc(&json!(game_versions).to_string())));
        }
        let v = self.get(&url, Duration::from_secs(300)).await?;
        let arr = v.as_array().ok_or_else(|| GameError::plain("Unexpected version list from Modrinth"))?;
        let mut out: Vec<ProjectVersion> = arr.iter().filter_map(parse_version).collect();
        sort_newest_first(&mut out);
        Ok(out)
    }

    pub async fn version(&self, version_id: &str) -> GResult<ProjectVersion> {
        check_id(version_id)?;
        let v = self.get(&format!("{}/version/{}", self.base, enc(version_id)), Duration::from_secs(1800)).await?;
        parse_version(&v).ok_or_else(|| GameError::plain(format!("Version {version_id} has no usable file")))
    }

    /// The versions the files with these SHA-1 belong to (lower-case hash → version).
    pub async fn versions_by_hash(&self, sha1: &[String]) -> GResult<HashMap<String, ProjectVersion>> {
        let hashes = valid_hashes(sha1);
        if hashes.is_empty() {
            return Ok(HashMap::new());
        }
        let v = self.post(&format!("{}/version_files", self.base), &json!({"hashes": hashes, "algorithm": "sha1"})).await?;
        Ok(parse_hash_map(&v))
    }

    /// The newest release for these loaders and versions of the projects the files belong to.
    pub async fn latest_by_hash(&self, sha1: &[String], loaders: &[String], game_versions: &[String]) -> GResult<HashMap<String, ProjectVersion>> {
        let hashes = valid_hashes(sha1);
        if hashes.is_empty() {
            return Ok(HashMap::new());
        }
        let body = json!({"hashes": hashes, "algorithm": "sha1", "loaders": loaders, "game_versions": game_versions, "version_types": ["release"]});
        let v = self.post(&format!("{}/version_files/update", self.base), &body).await?;
        Ok(parse_hash_map(&v))
    }

    pub async fn categories(&self) -> GResult<Vec<Category>> {
        let v = self.get(&format!("{}/tag/category", self.base), Duration::from_secs(86_400)).await?;
        Ok(v.as_array()
            .map(Vec::as_slice)
            .unwrap_or(&[])
            .iter()
            .filter_map(|c| {
                let name = str_of(c, "name")?;
                Some(Category {
                    id: name.clone(),
                    name,
                    project_type: str_of(c, "project_type").and_then(|t| ProjectType::of(&t)),
                    header: str_of(c, "header"),
                })
            })
            .collect())
    }
}

fn valid_hashes(sha1: &[String]) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for h in sha1 {
        let l = h.to_ascii_lowercase();
        if l.len() == 40 && l.bytes().all(|b| b.is_ascii_hexdigit()) && !out.contains(&l) {
            out.push(l);
        }
    }
    out
}

fn parse_hash_map(v: &Value) -> HashMap<String, ProjectVersion> {
    v.as_object()
        .map(|o| o.iter().filter_map(|(k, x)| parse_version(x).map(|p| (k.to_ascii_lowercase(), p))).collect())
        .unwrap_or_default()
}

/// The `facets` parameter: an AND of OR-lists.
pub fn facets(q: &SearchQuery) -> String {
    let mut and: Vec<Vec<String>> = Vec::new();
    if let Some(t) = q.project_type {
        and.push(vec![format!("project_type:{}", t.id())]);
    }
    if let Some(v) = q.game_version.as_deref().filter(|v| id_ok(v)) {
        and.push(vec![format!("versions:{v}")]);
    }
    let slugs = |list: &[String]| -> Vec<String> {
        list.iter().map(|s| slug(s)).filter(|s| !s.is_empty()).map(|s| format!("categories:{s}")).collect()
    };
    let loaders = slugs(&q.loaders);
    if !loaders.is_empty() {
        and.push(loaders);
    }
    let cats = slugs(&q.categories);
    if !cats.is_empty() {
        and.push(cats);
    }
    let client = || vec!["client_side:required".to_string(), "client_side:optional".to_string()];
    let server = || vec!["server_side:required".to_string(), "server_side:optional".to_string()];
    match q.environment {
        Environment::Client => and.push(client()),
        Environment::Server => and.push(server()),
        Environment::Both => {
            and.push(client());
            and.push(server());
        }
        Environment::Any => {}
    }
    if q.open_source_only {
        and.push(vec!["open_source:true".into()]);
    }
    serde_json::to_string(&and).unwrap_or_else(|_| "[]".into())
}

fn slug(s: &str) -> String {
    s.to_lowercase().chars().filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_').collect()
}

fn index(s: Sort) -> &'static str {
    match s {
        Sort::Downloads => "downloads",
        Sort::Follows => "follows",
        Sort::Newest => "newest",
        Sort::Updated => "updated",
        Sort::Relevance => "relevance",
    }
}

fn without_loaders(cats: Vec<String>) -> Vec<String> {
    cats.into_iter().filter(|c| !LOADERS.contains(&c.as_str())).collect()
}

pub fn parse_search(o: &Value) -> GResult<SearchPage> {
    let hits = o.get("hits").and_then(Value::as_array).ok_or_else(|| GameError::plain("Unexpected search answer from Modrinth"))?;
    let mut out = Vec::new();
    for h in hits {
        let (Some(id), Some(title)) = (str_of(h, "project_id"), str_of(h, "title")) else { continue };
        let mut cats = strings_of(h, "display_categories");
        if cats.is_empty() {
            cats = strings_of(h, "categories");
        }
        let loaders = strings_of(h, "categories").into_iter().filter(|c| LOADERS.contains(&c.as_str())).collect();
        let gallery = strings_of(h, "gallery");
        out.push(ProjectSummary {
            platform: Platform::Modrinth,
            id,
            slug: str_of(h, "slug"),
            title,
            description: str_of(h, "description"),
            author: str_of(h, "author"),
            downloads: num_of(h, "downloads"),
            follows: num_of(h, "follows"),
            icon_url: str_of(h, "icon_url").filter(|u| !u.is_empty()),
            categories: without_loaders(cats),
            loaders,
            game_versions: strings_of(h, "versions"),
            updated: time_of(h, "date_modified"),
            created: time_of(h, "date_created"),
            license: str_of(h, "license"),
            project_type: str_of(h, "project_type").and_then(|t| ProjectType::of(&t)),
            featured_image: str_of(h, "featured_gallery").filter(|u| !u.is_empty()).or_else(|| gallery.into_iter().next()),
            client: Side::of(str_of(h, "client_side").as_deref()),
            server: Side::of(str_of(h, "server_side").as_deref()),
        });
    }
    Ok(SearchPage { hits: out, offset: num_of(o, "offset").max(0) as u32, total: num_of(o, "total_hits").max(0) as u32 })
}

pub fn summary(p: &Value) -> Option<ProjectSummary> {
    let license = p.get("license").and_then(|l| str_of(l, "id"));
    let mut gallery: Vec<String> = Vec::new();
    for g in array_of(p, "gallery") {
        if let Some(u) = str_of(g, "url") {
            if bool_of(g, "featured") {
                gallery.insert(0, u);
            } else {
                gallery.push(u);
            }
        }
    }
    let mut cats = strings_of(p, "categories");
    cats.extend(strings_of(p, "additional_categories"));
    Some(ProjectSummary {
        platform: Platform::Modrinth,
        id: str_of(p, "id")?,
        slug: str_of(p, "slug"),
        title: str_of(p, "title")?,
        description: str_of(p, "description"),
        author: None,
        downloads: num_of(p, "downloads"),
        follows: num_of(p, "followers"),
        icon_url: str_of(p, "icon_url").filter(|u| !u.is_empty()),
        categories: without_loaders(cats),
        loaders: strings_of(p, "loaders"),
        game_versions: strings_of(p, "game_versions"),
        updated: time_of(p, "updated"),
        created: time_of(p, "published"),
        license,
        project_type: str_of(p, "project_type").and_then(|t| ProjectType::of(&t)),
        featured_image: gallery.into_iter().next(),
        client: Side::of(str_of(p, "client_side").as_deref()),
        server: Side::of(str_of(p, "server_side").as_deref()),
    })
}

fn https(u: Option<String>) -> Option<String> {
    u.filter(|u| u.starts_with("https://"))
}

pub fn parse_project(p: &Value) -> GResult<Project> {
    let s = summary(p).ok_or_else(|| GameError::plain("Unexpected project answer from Modrinth"))?;
    let mut items: Vec<&Value> = array_of(p, "gallery").iter().collect();
    items.sort_by_key(|g| num_of(g, "ordering"));
    let gallery = items
        .into_iter()
        .map(|g| GalleryImage {
            url: str_of(g, "url"),
            raw_url: str_of(g, "raw_url"),
            title: str_of(g, "title"),
            description: str_of(g, "description"),
            featured: bool_of(g, "featured"),
        })
        .collect();
    let mut links = Vec::new();
    for (key, field) in [("source", "source_url"), ("issues", "issues_url"), ("wiki", "wiki_url"), ("discord", "discord_url")] {
        if let Some(u) = https(str_of(p, field)) {
            links.push((key.to_string(), u));
        }
    }
    let donations = array_of(p, "donation_urls").iter().filter_map(|d| https(str_of(d, "url"))).collect();
    let (license_name, license_url) = match p.get("license") {
        Some(l) if l.is_object() => (str_of(l, "name").filter(|n| !n.trim().is_empty()).or_else(|| str_of(l, "id")), https(str_of(l, "url"))),
        _ => (None, None),
    };
    let page_url = Modrinth::page_url(s.project_type, s.slug.as_deref().unwrap_or(&s.id));
    Ok(Project { summary: s, body: str_of(p, "body"), gallery, links, donations, license_name, license_url, page_url })
}

pub fn parse_version(v: &Value) -> Option<ProjectVersion> {
    let mut files = Vec::new();
    for f in array_of(v, "files") {
        let hashes = f.get("hashes");
        let sha512 = hashes.and_then(|h| str_of(h, "sha512"));
        let sha1 = hashes.and_then(|h| str_of(h, "sha1"));
        let kind = str_of(f, "file_type");
        let (Some(url), Some(name), Some(sha512)) = (str_of(f, "url"), str_of(f, "filename"), sha512) else { continue };
        if kind.as_deref().is_some_and(|t| !t.ends_with("resource-pack") && t != "unknown") {
            continue; // sources/dev/javadoc jars are never installed
        }
        files.push(ProjectFile {
            url: Some(url),
            file_name: name,
            size: num_of(f, "size"),
            sha1: sha1.map(|s| s.to_ascii_lowercase()),
            sha512: Some(sha512.to_ascii_lowercase()),
            primary: bool_of(f, "primary"),
        });
    }
    if files.is_empty() {
        return None;
    }
    let dependencies = array_of(v, "dependencies")
        .iter()
        .map(|d| Dependency {
            project_id: str_of(d, "project_id"),
            version_id: str_of(d, "version_id"),
            file_name: str_of(d, "file_name"),
            kind: match str_of(d, "dependency_type").as_deref() {
                Some("required") => DependencyKind::Required,
                Some("incompatible") => DependencyKind::Incompatible,
                Some("embedded") => DependencyKind::Embedded,
                _ => DependencyKind::Optional,
            },
        })
        .collect();
    Some(ProjectVersion {
        platform: Platform::Modrinth,
        project_id: str_of(v, "project_id")?,
        id: str_of(v, "id")?,
        name: str_of(v, "name"),
        number: str_of(v, "version_number").unwrap_or_default(),
        channel: Channel::of(str_of(v, "version_type").as_deref()),
        published: time_of(v, "date_published"),
        game_versions: strings_of(v, "game_versions"),
        loaders: strings_of(v, "loaders"),
        files,
        dependencies,
        downloads: num_of(v, "downloads"),
        changelog: str_of(v, "changelog"),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use wiremock::matchers::{method, path, query_param};
    use wiremock::{Mock, MockServer, ResponseTemplate};

    fn version_json(id: &str, date: &str, kind: &str) -> Value {
        json!({
            "id": id, "project_id": "AANobbMI", "name": format!("Sodium {id}"), "version_number": id, "version_type": kind,
            "date_published": date, "game_versions": ["1.21.1"], "loaders": ["fabric"], "downloads": 5,
            "dependencies": [{"project_id": "P7dR8mSH", "dependency_type": "required"}, {"project_id": "x", "dependency_type": "embedded"}],
            "files": [
                {"url": "https://cdn.modrinth.com/data/AANobbMI/versions/x/sodium-sources.jar", "filename": "sodium-sources.jar", "size": 1,
                 "primary": false, "file_type": "sources-jar", "hashes": {"sha512": "ab", "sha1": "cd"}},
                {"url": "https://cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar", "filename": "sodium.jar", "size": 10, "primary": true,
                 "hashes": {"sha512": "AB12", "sha1": "CD34"}}
            ]
        })
    }

    #[test]
    fn facets_combine_filters() {
        let q = SearchQuery {
            project_type: Some(ProjectType::Mod),
            game_version: Some("1.21.1".into()),
            loaders: vec!["fabric".into(), "quilt".into()],
            categories: vec!["Utility".into()],
            environment: Environment::Client,
            open_source_only: true,
            ..Default::default()
        };
        assert_eq!(
            facets(&q),
            r#"[["project_type:mod"],["versions:1.21.1"],["categories:fabric","categories:quilt"],["categories:utility"],["client_side:required","client_side:optional"],["open_source:true"]]"#
        );
        let bad = SearchQuery { game_version: Some("1.21 OR x".into()), ..Default::default() };
        assert_eq!(facets(&bad), "[]");
    }

    #[test]
    fn versions_keep_only_installable_files() {
        let v = parse_version(&version_json("0.6.0", "2024-01-01T00:00:00Z", "beta")).unwrap();
        assert_eq!(v.files.len(), 1, "sources jar is left out");
        let f = v.primary_file().unwrap();
        assert_eq!((f.file_name.as_str(), f.sha512.as_deref(), f.sha1.as_deref()), ("sodium.jar", Some("ab12"), Some("cd34")));
        assert_eq!(v.channel, Channel::Beta);
        assert_eq!(v.dependencies[0].kind, DependencyKind::Required);
        assert_eq!(v.dependencies[1].kind, DependencyKind::Embedded);
        let no_hash = json!({"id": "a", "project_id": "b", "files": [{"url": "https://cdn.modrinth.com/x.jar", "filename": "x.jar"}]});
        assert!(parse_version(&no_hash).is_none(), "a file without SHA-512 is never offered");
    }

    #[test]
    fn search_hits_split_loaders_from_categories() {
        let page = parse_search(&json!({"offset": 0, "total_hits": 1, "hits": [{
            "project_id": "AANobbMI", "slug": "sodium", "title": "Sodium", "author": "jellysquid3", "downloads": 100,
            "categories": ["fabric", "optimization"], "display_categories": ["optimization", "fabric"], "versions": ["1.21.1"],
            "project_type": "mod", "client_side": "required", "server_side": "unsupported", "gallery": ["https://cdn.modrinth.com/g.png"]
        }]}))
        .unwrap();
        let h = &page.hits[0];
        assert_eq!(h.key(), "modrinth:AANobbMI");
        assert_eq!(h.categories, vec!["optimization"]);
        assert_eq!(h.loaders, vec!["fabric"]);
        assert_eq!(h.server, Side::Unsupported);
        assert_eq!(h.featured_image.as_deref(), Some("https://cdn.modrinth.com/g.png"));
    }

    #[tokio::test]
    async fn versions_are_sorted_newest_first_and_ids_checked() {
        let server = MockServer::start().await;
        Mock::given(method("GET"))
            .and(path("/project/AANobbMI/version"))
            .and(query_param("loaders", r#"["fabric"]"#))
            .respond_with(ResponseTemplate::new(200).set_body_json(json!([
                version_json("0.5.0", "2023-01-01T00:00:00Z", "release"),
                version_json("0.6.0", "2024-01-01T00:00:00.5Z", "release")
            ])))
            .mount(&server)
            .await;
        let m = Modrinth::for_tests(&server.uri());
        let list = m.versions("AANobbMI", &["fabric".into()], &[]).await.unwrap();
        assert_eq!(list.iter().map(|v| v.number.as_str()).collect::<Vec<_>>(), vec!["0.6.0", "0.5.0"]);
        assert!(m.project("../etc").await.is_err());
    }

    #[tokio::test]
    async fn hash_lookups_post_sha1() {
        let server = MockServer::start().await;
        Mock::given(method("POST"))
            .and(path("/version_files/update"))
            .respond_with(ResponseTemplate::new(200).set_body_json(json!({"ABCDEF0123456789ABCDEF0123456789ABCDEF01": version_json("0.6.0", "2024-01-01T00:00:00Z", "release")})))
            .mount(&server)
            .await;
        let m = Modrinth::for_tests(&server.uri());
        let found = m.latest_by_hash(&["abcdef0123456789abcdef0123456789abcdef01".into(), "nothex".into()], &["fabric".into()], &["1.21.1".into()]).await.unwrap();
        assert_eq!(found["abcdef0123456789abcdef0123456789abcdef01"].number, "0.6.0");
        assert!(m.latest_by_hash(&["nothex".into()], &[], &[]).await.unwrap().is_empty());
    }
}
