//! Where installed files came from, per game folder: `<game>/.lumora/content.json` (format of the Java
//! `ContentManifest`, shared with the Java launcher). Keys are paths relative to the game folder (`mods/sodium.jar`);
//! a switched-off file keeps its key without `.disabled`. The file is a convenience for the interface (names, icons,
//! updates, pins): losing it never breaks the instance, files are then identified again by their hash.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

pub const FILE: &str = ".lumora/content.json";
pub const DISABLED: &str = ".disabled";

/// One installed file. Unknown fields of newer launchers are kept.
#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Entry {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub platform: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub project_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub version_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub version_number: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub title: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub icon_url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sha1: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sha512: Option<String>,
    /// Where the file came from (for exporting modpacks).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
    /// Keep this version: no update offers.
    #[serde(default)]
    pub pinned: bool,
    /// Installed as a dependency of these project ids (empty = chosen by the player).
    #[serde(default)]
    pub required_by: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub installed: Option<String>,
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

impl Entry {
    pub fn explicit(&self) -> bool {
        self.required_by.is_empty()
    }
}

#[derive(Serialize, Deserialize)]
struct Stored {
    #[serde(default = "one")]
    format: u32,
    #[serde(default)]
    files: BTreeMap<String, Value>,
}

fn one() -> u32 {
    1
}

pub struct Manifest {
    file: PathBuf,
    files: BTreeMap<String, Entry>,
}

/// `mods|resourcepacks|shaderpacks|datapacks` / a plain file name.
pub fn valid_key(k: &str) -> bool {
    let Some((folder, name)) = k.split_once('/') else { return false };
    matches!(folder, "mods" | "resourcepacks" | "shaderpacks" | "datapacks")
        && !name.is_empty()
        && name.chars().count() <= 200
        && !name.contains(['/', '\\'])
        && !k.contains("..")
}

/// Key of a file: folder + name without `.disabled`.
pub fn key(folder: &str, file_name: &str) -> String {
    format!("{folder}/{}", file_name.strip_suffix(DISABLED).unwrap_or(file_name))
}

impl Manifest {
    pub fn load(game_dir: &Path) -> Self {
        let file = game_dir.join(FILE);
        let mut files = BTreeMap::new();
        if let Ok(text) = std::fs::read_to_string(&file) {
            match serde_json::from_str::<Stored>(&text) {
                Ok(s) => {
                    for (k, v) in s.files {
                        if valid_key(&k) {
                            if let Ok(e) = serde_json::from_value::<Entry>(v) {
                                files.insert(k, e);
                            }
                        }
                    }
                }
                Err(e) => log::warn!("Content list {} unreadable, files are identified again: {e}", file.display()),
            }
        }
        Self { file, files }
    }

    pub fn get(&self, key: &str) -> Option<&Entry> {
        self.files.get(key)
    }

    pub fn all(&self) -> &BTreeMap<String, Entry> {
        &self.files
    }

    pub fn put(&mut self, key: &str, entry: Entry) -> std::io::Result<()> {
        if !valid_key(key) {
            return Err(std::io::Error::other(format!("invalid content key {key}")));
        }
        self.files.insert(key.to_string(), entry);
        Ok(())
    }

    pub fn remove(&mut self, key: &str) {
        self.files.remove(key);
    }

    /// Drops entries whose file (on or off) no longer exists.
    pub fn prune(&mut self, game_dir: &Path) {
        self.files.retain(|k, _| game_dir.join(k).exists() || game_dir.join(format!("{k}{DISABLED}")).exists());
    }

    pub fn save(&self) -> std::io::Result<()> {
        let files: BTreeMap<String, Value> =
            self.files.iter().map(|(k, v)| (k.clone(), serde_json::to_value(v).unwrap_or(Value::Null))).collect();
        let text = serde_json::to_string_pretty(&Stored { format: 1, files }).map_err(std::io::Error::other)?;
        if let Some(dir) = self.file.parent() {
            std::fs::create_dir_all(dir)?;
        }
        crate::fsutil::write_atomically(&self.file, text.as_bytes())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_are_checked() {
        assert!(valid_key("mods/sodium.jar"));
        assert!(!valid_key("mods/../x.jar") && !valid_key("saves/x") && !valid_key("mods/a/b.jar") && !valid_key("mods/"));
        assert_eq!(key("mods", "x.jar.disabled"), "mods/x.jar");
    }

    #[test]
    fn round_trip_keeps_unknown_fields_and_drops_bad_keys() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::create_dir_all(dir.path().join(".lumora")).unwrap();
        std::fs::write(
            dir.path().join(FILE),
            r#"{"format":1,"files":{"mods/a.jar":{"platform":"modrinth","projectId":"P","pinned":true,"future":7},"../evil":{"title":"x"}}}"#,
        )
        .unwrap();
        let mut m = Manifest::load(dir.path());
        assert_eq!(m.all().len(), 1);
        let e = m.get("mods/a.jar").unwrap();
        assert!(e.pinned && e.explicit());
        assert_eq!(e.project_id.as_deref(), Some("P"));
        m.save().unwrap();
        let text = std::fs::read_to_string(dir.path().join(FILE)).unwrap();
        assert!(text.contains("\"future\": 7"), "{text}");
        m.prune(dir.path());
        assert!(m.all().is_empty(), "the file does not exist");
        assert!(m.put("../x", Entry::default()).is_err());
    }
}
