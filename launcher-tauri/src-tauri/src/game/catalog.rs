//! The runtime profiles (one per Minecraft version), the same lockfile the Java launcher ships.

use std::collections::{HashMap, HashSet, VecDeque};

use serde::{Deserialize, Serialize};

const PROFILES_JSON: &str = include_str!("../../../../launcher-core/src/main/resources/lumora/profiles.json");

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
}

#[derive(Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Artifact {
    pub id: String,
    #[serde(default)]
    pub key: Option<String>,
    pub source: String,
    pub file_name: String,
    #[serde(default)]
    pub requires: Vec<String>,
}

impl Artifact {
    pub fn key(&self) -> &str {
        self.key.as_deref().unwrap_or(&self.id)
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Document {
    default_profile: String,
    profiles: Vec<Profile>,
    artifacts: Vec<Artifact>,
}

pub struct Catalog {
    pub default_profile: String,
    pub profiles: Vec<Profile>,
    artifacts: HashMap<String, Artifact>,
}

impl Catalog {
    pub fn load() -> Self {
        let doc: Document = serde_json::from_str(PROFILES_JSON).expect("profiles.json shipped with the launcher is valid");
        Self {
            default_profile: doc.default_profile,
            profiles: doc.profiles,
            artifacts: doc.artifacts.into_iter().map(|a| (a.id.clone(), a)).collect(),
        }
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
        let c = Catalog::load();
        assert!(c.profile(&c.default_profile).is_some());
        assert!(c.profiles.len() >= 18);
        for p in &c.profiles {
            let mods = c.resolve_mods(p);
            assert_eq!(mods.len(), 1, "{}", p.id);
            assert_eq!(mods[0].source, "BUNDLED");
            assert!(mods[0].file_name.starts_with("lumora-client-mc"));
        }
        assert_eq!(c.profile("1.8.9").unwrap().java_component.as_deref(), Some("java-runtime-delta"));
    }
}
