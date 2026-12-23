//! The runtime profiles (one per Minecraft version), the same lockfile the Java launcher ships.

use std::collections::{HashMap, HashSet, VecDeque};
use std::path::Path;
use std::sync::LazyLock;

use serde::{Deserialize, Serialize};

use super::hashing::Expected;

const PROFILES_JSON: &str = include_str!("../../../resources/profiles.json");

#[derive(Deserialize, Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Profile {
    pub id: String,
    pub display_name: String,
    #[serde(default)]
    pub description: String,
    pub minecraft_version: String,
    #[serde(default)]
    pub java_component: Option<String>,
    #[serde(default)]
    pub mods: Vec<String>,
    #[serde(default)]
    pub extensions: Vec<String>,
    #[serde(default)]
    pub resource_packs: Vec<String>,
}

#[derive(Deserialize, Serialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct Artifact {
    pub id: String,
    #[serde(default)]
    pub key: Option<String>,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub version: String,
    #[serde(default)]
    pub license: Option<String>,
    pub source: String,
    #[serde(default)]
    pub modrinth_project_id: Option<String>,
    pub file_name: String,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub size: u64,
    #[serde(default)]
    pub sha512: Option<String>,
    #[serde(default)]
    pub optional: bool,
    /// "resourcepack", else a mod.
    #[serde(default, rename = "type")]
    pub kind: Option<String>,
    #[serde(default)]
    pub requires: Vec<String>,
    /// Prefix of older, manually installed files of the same pack; their options.txt entries are replaced.
    #[serde(default)]
    pub replaces: Option<String>,
}

impl Artifact {
    pub fn key(&self) -> &str {
        self.key.as_deref().unwrap_or(&self.id)
    }

    /// A resource pack on Modrinth with a plain file name and a full checksum.
    pub fn valid(&self) -> bool {
        static NAME: LazyLock<regex::Regex> = LazyLock::new(|| regex::Regex::new(r"^[A-Za-z0-9][A-Za-z0-9_.+-]{0,127}\.zip$").expect("valid regex"));
        self.source == "MODRINTH"
            && self.kind.as_deref() == Some("resourcepack")
            && NAME.is_match(&self.file_name)
            && self.url.as_deref().is_some_and(|u| u.starts_with("https://cdn.modrinth.com/"))
            && Expected::sha512(self.sha512.as_deref().unwrap_or("")).is_ok()
            && self.size > 0
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Document {
    default_profile: String,
    profiles: Vec<Profile>,
    artifacts: Vec<Artifact>,
}

/// Ids of the shipped profiles.
pub fn profile_ids() -> Vec<String> {
    let doc: Document = serde_json::from_str(PROFILES_JSON).expect("profiles.json shipped with the launcher is valid");
    doc.profiles.into_iter().map(|p| p.id).collect()
}

pub struct Catalog {
    pub default_profile: String,
    pub profiles: Vec<Profile>,
    artifacts: HashMap<String, Artifact>,
}

impl Catalog {
    /// The shipped catalog with the updates the player accepted (`changes`, written by `components`); an entry that is
    /// not valid is left out.
    pub fn load(changes: Option<&Path>) -> Self {
        let doc: Document = serde_json::from_str(PROFILES_JSON).expect("profiles.json shipped with the launcher is valid");
        let mut artifacts: HashMap<String, Artifact> = doc.artifacts.into_iter().map(|a| (a.id.clone(), a)).collect();
        let text = changes.and_then(|f| std::fs::read_to_string(f).ok()).unwrap_or_default();
        let list: serde_json::Value = serde_json::from_str(&text).unwrap_or_default();
        for v in list["artifacts"].as_array().into_iter().flatten() {
            let Ok(a) = serde_json::from_value::<Artifact>(v.clone()) else { continue };
            let Some(base) = artifacts.get(&a.id).cloned() else { continue };
            // grouping and what it needs always come from the shipped catalog
            let a = Artifact { key: base.key, optional: base.optional, kind: base.kind, requires: base.requires, replaces: base.replaces, ..a };
            if a.valid() {
                artifacts.insert(a.id.clone(), a);
            } else {
                log::warn!("Ignoring the invalid update entry {}", a.id);
            }
        }
        Self { default_profile: doc.default_profile, profiles: doc.profiles, artifacts }
    }

    /// The profile's resource packs without the ones that are switched off (by key) or need a mod.
    pub fn packs(&self, p: &Profile, disabled: &[String]) -> Vec<Artifact> {
        let packs = p.resource_packs.iter().filter_map(|id| self.artifacts.get(id));
        packs.filter(|a| a.requires.is_empty() && !disabled.iter().any(|d| d == a.key())).cloned().collect()
    }

    pub fn profile(&self, id: &str) -> Option<&Profile> {
        self.profiles.iter().find(|p| p.id == id)
    }

    pub(crate) fn profile_artifacts(&self, p: &Profile) -> Vec<&Artifact> {
        p.mods.iter().chain(&p.extensions).filter_map(|id| self.artifacts.get(id)).collect()
    }

    /// The profile's required mods and what they require (enabled extensions follow with the mod settings).
    pub fn resolve_mods(&self, p: &Profile) -> Vec<Artifact> {
        let mut wanted = HashSet::new();
        let mut todo: VecDeque<&Artifact> = p.mods.iter().filter_map(|id| self.artifacts.get(id)).collect();
        let all = self.profile_artifacts(p);
        while let Some(a) = todo.pop_front() {
            if !wanted.insert(a.key().to_string()) {
                continue;
            }
            for req in &a.requires {
                if let Some(r) = all.iter().find(|x| x.key() == req) {
                    todo.push_back(r);
                }
            }
        }
        all.into_iter().filter(|a| wanted.contains(a.key())).cloned().collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_profile_has_its_bundled_client() {
        let c = Catalog::load(None);
        assert!(c.profile(&c.default_profile).is_some());
        assert!(c.profiles.len() >= 18);
        for p in &c.profiles {
            let mods = c.resolve_mods(p);
            assert_eq!(mods.len(), 1, "{}", p.id);
            assert_eq!(mods[0].source, "BUNDLED");
            assert!(mods[0].file_name.starts_with("lumora-client-mc"));
        }
        assert_eq!(c.packs(c.profile("26.1.2").unwrap(), &["icons".into()]).len(), 5);
        assert_eq!(c.profile("1.8.9").unwrap().java_component.as_deref(), Some("java-runtime-delta"));
    }
}
