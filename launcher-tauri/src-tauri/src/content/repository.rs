//! All content platforms behind one entry point (Java `ModRepository`): the interface asks the repository, the
//! repository asks the platforms. Lumora's own categories are translated into each platform's categories here, so the
//! filter list looks the same whatever the platform.

use std::collections::HashMap;
use std::path::PathBuf;

use super::curseforge::{self, CurseForge, KeySource};
use super::model::*;
use super::modrinth::Modrinth;
use crate::game::error::{GResult, GameError};

/// Lumora's category list: id, Modrinth category slugs (any may match), a keyword added to the search text where a
/// platform has no matching category, CurseForge category names.
/// (id, Modrinth slugs, keyword, CurseForge names)
pub type LumoraCategory = (&'static str, &'static [&'static str], Option<&'static str>, &'static [&'static str]);

pub const LUMORA_CATEGORIES: &[LumoraCategory] = &[
    ("adventure", &["adventure"], None, &["Adventure and RPG"]),
    ("library", &["library"], None, &["API and Library"]),
    ("equipment", &["equipment"], None, &["Armor, Tools, and Weapons"]),
    ("automation", &["technology"], Some("automation"), &["Automation", "Processing"]),
    ("biomes", &["worldgen"], Some("biome"), &["Biomes"]),
    ("blocks", &["decoration"], Some("blocks"), &["Cosmetic"]),
    ("building", &["decoration", "utility"], Some("building"), &["Cosmetic", "Utility & QoL"]),
    ("cosmetics", &["decoration"], Some("cosmetic"), &["Cosmetic"]),
    ("decoration", &["decoration"], None, &["Cosmetic"]),
    ("economy", &["economy"], None, &["Server Utility"]),
    ("gear", &["equipment"], None, &["Armor, Tools, and Weapons"]),
    ("exploration", &["adventure", "worldgen"], None, &["Adventure and RPG", "Structures", "Dimensions"]),
    ("food", &["food"], None, &["Food"]),
    ("magic", &["magic"], None, &["Magic"]),
    ("maps", &["utility"], Some("map"), &["Map and Information"]),
    ("mobs", &["mobs"], None, &["Mobs"]),
    ("optimization", &["optimization"], None, &["Performance"]),
    ("qol", &["utility", "game-mechanics"], None, &["Utility & QoL"]),
    ("storage", &["storage"], None, &["Storage"]),
    ("technology", &["technology"], None, &["Technology"]),
    ("transport", &["transportation"], None, &["Player Transport", "Energy, Fluid, and Item Transport"]),
    ("utility", &["utility"], None, &["Utility & QoL"]),
    ("worldgen", &["worldgen"], None, &["World Gen"]),
];

pub struct Repository {
    pub modrinth: Modrinth,
    pub curseforge: CurseForge,
}

impl Repository {
    pub fn new(http: reqwest::Client, curseforge_key: KeySource) -> Self {
        Self { modrinth: Modrinth::new(http.clone()), curseforge: CurseForge::new(http, curseforge_key) }
    }

    pub fn available(&self, p: Platform) -> bool {
        match p {
            Platform::Modrinth => true,
            Platform::Curseforge => self.curseforge.available(),
        }
    }

    fn require(&self, p: Platform) -> GResult<()> {
        if self.available(p) {
            Ok(())
        } else {
            Err(GameError::new("discover.curseforge.key", &[]))
        }
    }

    pub fn page_url(p: Platform, t: Option<ProjectType>, id_or_slug: &str) -> String {
        match p {
            Platform::Modrinth => Modrinth::page_url(t, id_or_slug),
            Platform::Curseforge => curseforge::page_url(t, id_or_slug),
        }
    }

    /// Searches one platform, or all available ones (`platform` None): then the pages are interleaved and the total
    /// is the sum. `categories` are Lumora category ids.
    pub async fn search(&self, platform: Option<Platform>, q: &SearchQuery, categories: &[String]) -> GResult<SearchPage> {
        let targets: Vec<Platform> = match platform {
            Some(p) => {
                self.require(p)?;
                vec![p]
            }
            None => [Platform::Modrinth, Platform::Curseforge].into_iter().filter(|p| self.available(*p)).collect(),
        };
        let searches = targets.iter().map(|p| {
            let tq = translate(*p, q, categories);
            async move {
                match p {
                    Platform::Modrinth => self.modrinth.search(&tq).await,
                    Platform::Curseforge => self.curseforge.search(&tq).await,
                }
            }
        });
        let results = futures_util::future::join_all(searches).await;
        let mut pages = Vec::new();
        let mut total = 0u32;
        let mut failure = None;
        for r in results {
            match r {
                Ok(page) => {
                    total = total.saturating_add(page.total);
                    pages.push(page.hits);
                }
                Err(e) => failure = Some(e),
            }
        }
        if pages.is_empty() {
            if let Some(e) = failure {
                return Err(e);
            }
        }
        let mut merged = Vec::new();
        let longest = pages.iter().map(Vec::len).max().unwrap_or(0);
        for i in 0..longest {
            for page in &pages {
                if let Some(h) = page.get(i) {
                    merged.push(h.clone());
                }
            }
        }
        Ok(SearchPage { hits: merged, offset: q.offset, total })
    }

    pub async fn project(&self, p: Platform, id: &str) -> GResult<Project> {
        self.require(p)?;
        match p {
            Platform::Modrinth => self.modrinth.project(id).await,
            Platform::Curseforge => self.curseforge.project(id).await,
        }
    }

    pub async fn projects(&self, p: Platform, ids: &[String]) -> GResult<Vec<ProjectSummary>> {
        self.require(p)?;
        match p {
            Platform::Modrinth => self.modrinth.projects(ids).await,
            Platform::Curseforge => self.curseforge.projects(ids).await,
        }
    }

    pub async fn versions(&self, p: Platform, project: &str, loaders: &[String], game_versions: &[String]) -> GResult<Vec<ProjectVersion>> {
        self.require(p)?;
        match p {
            Platform::Modrinth => self.modrinth.versions(project, loaders, game_versions).await,
            Platform::Curseforge => self.curseforge.versions(project, loaders, game_versions).await,
        }
    }

    pub async fn version(&self, p: Platform, id: &str) -> GResult<ProjectVersion> {
        self.require(p)?;
        match p {
            Platform::Modrinth => self.modrinth.version(id).await,
            Platform::Curseforge => self.curseforge.version(id).await,
        }
    }

    pub async fn categories(&self, p: Platform) -> GResult<Vec<Category>> {
        self.require(p)?;
        match p {
            Platform::Modrinth => self.modrinth.categories().await,
            Platform::Curseforge => self.curseforge.categories().await,
        }
    }

    /// The platform's versions of local files: Modrinth by SHA-1, CurseForge by fingerprint.
    pub async fn identify(&self, p: Platform, files: &[PathBuf]) -> GResult<HashMap<PathBuf, ProjectVersion>> {
        if files.is_empty() || !self.available(p) {
            return Ok(HashMap::new());
        }
        match p {
            Platform::Curseforge => self.curseforge.identify(files).await,
            Platform::Modrinth => {
                let list = files.to_vec();
                let hashed: Vec<(PathBuf, String)> = tokio::task::spawn_blocking(move || {
                    list.into_iter().filter_map(|f| super::installed::sha1(&f).ok().map(|h| (f, h))).collect()
                })
                .await
                .unwrap_or_default();
                let hashes: Vec<String> = hashed.iter().map(|(_, h)| h.clone()).collect();
                let found = self.modrinth.versions_by_hash(&hashes).await?;
                Ok(hashed.into_iter().filter_map(|(f, h)| found.get(&h).map(|v| (f, v.clone()))).collect())
            }
        }
    }
}

/// Lumora categories to the platform's categories (any may match); keywords of categories without one join the text.
pub fn translate(p: Platform, q: &SearchQuery, categories: &[String]) -> SearchQuery {
    let mut out = q.clone();
    if categories.is_empty() {
        return out;
    }
    let mut text = q.text.clone();
    for id in categories {
        let Some((_, modrinth, keyword, curseforge)) = LUMORA_CATEGORIES.iter().find(|c| c.0 == id) else { continue };
        let list = if p == Platform::Curseforge { curseforge } else { modrinth };
        for s in list.iter() {
            if !out.categories.iter().any(|c| c == s) {
                out.categories.push(s.to_string());
            }
        }
        if let (Some(k), 1) = (keyword, categories.len()) {
            if !text.is_empty() {
                text.push(' ');
            }
            text.push_str(k);
        }
    }
    out.text = text;
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn translates_categories_per_platform() {
        let q = SearchQuery { text: "fast".into(), ..Default::default() };
        let m = translate(Platform::Modrinth, &q, &["automation".into()]);
        assert_eq!((m.categories, m.text.as_str()), (vec!["technology".to_string()], "fast automation"));
        let c = translate(Platform::Curseforge, &q, &["automation".into(), "magic".into()]);
        assert_eq!(c.categories, vec!["Automation", "Processing", "Magic"]);
        assert_eq!(c.text, "fast", "keywords only for a single category");
    }
}
