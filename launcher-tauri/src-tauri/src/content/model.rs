//! The shared data model of all content platforms (Java `PlatformModel`, `Platform`, `ProjectType`). Providers map
//! their API answers onto these types, so the interface, the installer and the dependency resolver never see a
//! platform-specific format. Times are milliseconds since 1970 (UTC).

use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Platform {
    Modrinth,
    Curseforge,
}

impl Platform {
    pub fn id(self) -> &'static str {
        match self {
            Platform::Modrinth => "modrinth",
            Platform::Curseforge => "curseforge",
        }
    }
}

/// What a project is; `folder` is where it goes in the game folder (modpacks become instances).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ProjectType {
    Mod,
    Modpack,
    Resourcepack,
    Shader,
    Datapack,
}

impl ProjectType {
    pub const ALL: [ProjectType; 5] =
        [ProjectType::Mod, ProjectType::Modpack, ProjectType::Resourcepack, ProjectType::Shader, ProjectType::Datapack];

    pub fn id(self) -> &'static str {
        match self {
            ProjectType::Mod => "mod",
            ProjectType::Modpack => "modpack",
            ProjectType::Resourcepack => "resourcepack",
            ProjectType::Shader => "shader",
            ProjectType::Datapack => "datapack",
        }
    }

    pub fn folder(self) -> Option<&'static str> {
        match self {
            ProjectType::Mod => Some("mods"),
            ProjectType::Modpack => None,
            ProjectType::Resourcepack => Some("resourcepacks"),
            ProjectType::Shader => Some("shaderpacks"),
            ProjectType::Datapack => Some("datapacks"),
        }
    }

    pub fn of(id: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|t| t.id() == id)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum Side {
    Required,
    Optional,
    Unsupported,
    #[default]
    Unknown,
}

impl Side {
    pub fn of(s: Option<&str>) -> Self {
        match s {
            Some("required") => Side::Required,
            Some("optional") => Side::Optional,
            Some("unsupported") => Side::Unsupported,
            _ => Side::Unknown,
        }
    }
}

/// Release channel, best first.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum Channel {
    #[default]
    Release,
    Beta,
    Alpha,
}

impl Channel {
    pub const ALL: [Channel; 3] = [Channel::Release, Channel::Beta, Channel::Alpha];

    pub fn of(s: Option<&str>) -> Self {
        match s {
            Some("beta") => Channel::Beta,
            Some("alpha") => Channel::Alpha,
            _ => Channel::Release,
        }
    }
}

/// One search hit or the short form of a project; `key()` is `platform:id`.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectSummary {
    pub platform: Platform,
    pub id: String,
    pub slug: Option<String>,
    pub title: String,
    pub description: Option<String>,
    pub author: Option<String>,
    pub downloads: i64,
    pub follows: i64,
    pub icon_url: Option<String>,
    pub categories: Vec<String>,
    pub loaders: Vec<String>,
    pub game_versions: Vec<String>,
    pub updated: Option<i64>,
    pub created: Option<i64>,
    pub license: Option<String>,
    #[serde(rename = "type")]
    pub project_type: Option<ProjectType>,
    pub featured_image: Option<String>,
    pub client: Side,
    pub server: Side,
}

impl ProjectSummary {
    pub fn key(&self) -> String {
        format!("{}:{}", self.platform.id(), self.id)
    }
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct GalleryImage {
    pub url: Option<String>,
    pub raw_url: Option<String>,
    pub title: Option<String>,
    pub description: Option<String>,
    pub featured: bool,
}

/// The detail page of a project.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Project {
    pub summary: ProjectSummary,
    pub body: Option<String>,
    pub gallery: Vec<GalleryImage>,
    /// source, issues, wiki, discord: only https links
    pub links: Vec<(String, String)>,
    pub donations: Vec<String>,
    pub license_name: Option<String>,
    pub license_url: Option<String>,
    pub page_url: String,
}

/// A downloadable file; `url` is None when the author does not allow downloads through other apps (CurseForge).
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ProjectFile {
    pub url: Option<String>,
    pub file_name: String,
    pub size: i64,
    pub sha1: Option<String>,
    pub sha512: Option<String>,
    pub primary: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum DependencyKind {
    Required,
    Optional,
    Incompatible,
    Embedded,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Dependency {
    pub project_id: Option<String>,
    pub version_id: Option<String>,
    pub file_name: Option<String>,
    pub kind: DependencyKind,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ProjectVersion {
    pub platform: Platform,
    pub project_id: String,
    pub id: String,
    pub name: Option<String>,
    pub number: String,
    pub channel: Channel,
    pub published: Option<i64>,
    pub game_versions: Vec<String>,
    pub loaders: Vec<String>,
    pub files: Vec<ProjectFile>,
    pub dependencies: Vec<Dependency>,
    pub downloads: i64,
    pub changelog: Option<String>,
}

impl ProjectVersion {
    /// The primary file, else the first.
    pub fn primary_file(&self) -> Option<&ProjectFile> {
        self.files.iter().find(|f| f.primary).or_else(|| self.files.first())
    }

    pub fn display_name(&self) -> &str {
        self.name.as_deref().filter(|n| !n.is_empty()).unwrap_or(&self.number)
    }
}

/// Newest first; versions without a date keep their place relative to each other.
pub fn sort_newest_first(list: &mut [ProjectVersion]) {
    list.sort_by(|a, b| match (a.published, b.published) {
        (Some(x), Some(y)) => y.cmp(&x),
        _ => std::cmp::Ordering::Equal,
    });
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum Sort {
    #[default]
    Relevance,
    Downloads,
    Follows,
    Newest,
    Updated,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum Environment {
    #[default]
    Any,
    Client,
    Server,
    Both,
}

/// A search; `limit` is clamped to 1..=100.
#[derive(Clone, Debug, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct SearchQuery {
    pub text: String,
    #[serde(rename = "type")]
    pub project_type: Option<ProjectType>,
    pub game_version: Option<String>,
    pub loaders: Vec<String>,
    pub categories: Vec<String>,
    pub environment: Environment,
    pub open_source_only: bool,
    pub sort: Sort,
    pub offset: u32,
    pub limit: u32,
}

impl SearchQuery {
    pub fn normalized(mut self) -> Self {
        self.text = self.text.trim().chars().take(200).collect();
        self.limit = self.limit.clamp(1, 100);
        self.offset = self.offset.min(100_000);
        self
    }
}

#[derive(Clone, Debug, Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct SearchPage {
    pub hits: Vec<ProjectSummary>,
    pub offset: u32,
    pub total: u32,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Category {
    pub id: String,
    pub name: String,
    #[serde(rename = "type")]
    pub project_type: Option<ProjectType>,
    pub header: Option<String>,
}
