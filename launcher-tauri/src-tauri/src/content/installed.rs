//! The content of one game folder (Java `InstalledContent`): mods, resource packs, shader packs and data packs, each
//! with what the file says about itself and where it came from ([`Manifest`]). Switching off renames `x.jar` to
//! `x.jar.disabled`, which no loader reads; removing deletes the file. Only regular files directly in the folder count.

use std::path::{Path, PathBuf};

use serde::Serialize;

use super::manifest::{self, Entry, Manifest, DISABLED};
use super::metadata::{ModMetadata, PackMeta};
use super::model::ProjectType;
use crate::game::error::{GResult, GameError};

#[derive(Clone, Debug)]
pub struct Item {
    pub project_type: ProjectType,
    pub key: String,
    pub file: PathBuf,
    pub file_name: String,
    pub enabled: bool,
    pub size: u64,
    pub meta: Option<ModMetadata>,
    pub pack: Option<PackMeta>,
    pub origin: Option<Entry>,
}

impl Item {
    /// Platform title, mod name, pack name, else the file name without extension.
    pub fn display_name(&self) -> String {
        if let Some(t) = self.origin.as_ref().and_then(|o| o.title.clone()) {
            return t;
        }
        if let Some(n) = self.meta.as_ref().and_then(|m| m.name.clone()).filter(|n| !n.trim().is_empty()) {
            return n;
        }
        let n = self.file_name.strip_suffix(DISABLED).unwrap_or(&self.file_name);
        match n.rfind('.') {
            Some(dot) if dot > 0 => n[..dot].to_string(),
            _ => n.to_string(),
        }
    }

    pub fn version(&self) -> Option<String> {
        self.origin.as_ref().and_then(|o| o.version_number.clone()).or_else(|| self.meta.as_ref().and_then(|m| m.version.clone()))
    }

    pub fn view(&self) -> ItemView {
        let icon = self.meta.as_ref().and_then(|m| m.icon.as_deref()).or_else(|| self.pack.as_ref().and_then(|p| p.icon.as_deref())).and_then(png_url);
        ItemView {
            project_type: self.project_type,
            key: self.key.clone(),
            file_name: self.file_name.clone(),
            enabled: self.enabled,
            size: self.size,
            name: self.display_name(),
            version: self.version(),
            description: self.meta.as_ref().and_then(|m| m.description.clone()).or_else(|| self.pack.as_ref().and_then(|p| p.description.clone())),
            icon,
            icon_url: self.origin.as_ref().and_then(|o| o.icon_url.clone()),
            platform: self.origin.as_ref().and_then(|o| o.platform.clone()),
            project_id: self.origin.as_ref().and_then(|o| o.project_id.clone()),
            dependency: self.origin.as_ref().is_some_and(|o| !o.explicit()),
            pinned: self.origin.as_ref().is_some_and(|o| o.pinned),
            depends: self.meta.as_ref().map(|m| m.depends.iter().map(|d| d.0.clone()).collect()).unwrap_or_default(),
            authors: self.meta.as_ref().map(|m| m.authors.clone()).unwrap_or_default(),
        }
    }
}

/// One file for the interface.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ItemView {
    #[serde(rename = "type")]
    pub project_type: ProjectType,
    pub key: String,
    pub file_name: String,
    pub enabled: bool,
    pub size: u64,
    pub name: String,
    pub version: Option<String>,
    pub description: Option<String>,
    /// The icon inside the file, as a PNG data URL.
    pub icon: Option<String>,
    /// The platform's icon (loaded through the launcher, trusted hosts only).
    pub icon_url: Option<String>,
    pub platform: Option<String>,
    pub project_id: Option<String>,
    /// Installed as a dependency of another project.
    pub dependency: bool,
    pub pinned: bool,
    pub depends: Vec<String>,
    pub authors: Vec<String>,
}

/// A small PNG as a data URL.
pub fn png_url(bytes: &[u8]) -> Option<String> {
    use base64::Engine;
    (bytes.starts_with(b"\x89PNG\r\n\x1a\n") && bytes.len() <= 256 * 1024)
        .then(|| format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(bytes)))
}

pub fn accepts(t: ProjectType, lower_name: &str) -> bool {
    match t {
        ProjectType::Mod => lower_name.ends_with(".jar"),
        ProjectType::Resourcepack | ProjectType::Shader | ProjectType::Datapack => lower_name.ends_with(".zip"),
        ProjectType::Modpack => false,
    }
}

/// All files of `t` in `game_dir`, by name; metadata is read from each jar or zip.
pub fn scan(game_dir: &Path, t: ProjectType, manifest: Option<&Manifest>) -> Vec<Item> {
    let Some(folder) = t.folder() else { return Vec::new() };
    let dir = game_dir.join(folder);
    let Ok(read) = std::fs::read_dir(&dir) else { return Vec::new() };
    let mut out = Vec::new();
    for e in read.flatten() {
        let Ok(ft) = e.file_type() else { continue };
        if !ft.is_file() {
            continue; // folders and links are left alone
        }
        let name = e.file_name().to_string_lossy().into_owned();
        let lower = name.to_lowercase();
        let enabled = !lower.ends_with(DISABLED);
        let base = lower.strip_suffix(DISABLED).unwrap_or(&lower);
        if !accepts(t, base) {
            continue;
        }
        let file = e.path();
        let (mut meta, mut pack) = (None, None);
        let read = if t == ProjectType::Mod {
            ModMetadata::read(&file).map(|m| meta = m)
        } else if t != ProjectType::Shader {
            PackMeta::read(&file).map(|p| pack = p)
        } else {
            Ok(())
        };
        if let Err(err) = read {
            log::warn!("Could not read {name}: {err}");
        }
        let key = manifest::key(folder, &name);
        let origin = manifest.and_then(|m| m.get(&key).cloned());
        let size = e.metadata().map(|m| m.len()).unwrap_or(0);
        out.push(Item { project_type: t, key, file, file_name: name, enabled, size, meta, pack, origin });
    }
    out.sort_by_key(|i| i.display_name().to_lowercase());
    out
}

/// Switches a file on or off by renaming it; returns the new path.
pub fn set_enabled(item: &Item, enabled: bool) -> GResult<PathBuf> {
    if item.enabled == enabled {
        return Ok(item.file.clone());
    }
    let target = if enabled {
        item.file_name.strip_suffix(DISABLED).unwrap_or(&item.file_name).to_string()
    } else {
        format!("{}{DISABLED}", item.file_name)
    };
    let dest = item.file.with_file_name(&target);
    if dest.exists() {
        return Err(GameError::new("content.error.exists", &[&target]));
    }
    std::fs::rename(&item.file, &dest).map_err(super::io_err)?;
    Ok(dest)
}

/// Deletes the file and its manifest entry.
pub fn remove(game_dir: &Path, item: &Item, manifest: &mut Manifest) -> GResult<()> {
    let folder = item.project_type.folder().ok_or_else(|| GameError::plain("no folder"))?;
    let file = crate::fsutil::resolve_relative(game_dir, &format!("{folder}/{}", item.file_name)).map_err(super::io_err)?;
    match std::fs::remove_file(&file) {
        Ok(()) => {}
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
        Err(e) => return Err(super::io_err(e)),
    }
    manifest.remove(&item.key);
    manifest.save().map_err(super::io_err)?;
    Ok(())
}

/// Lower-case SHA-1 of a file (platform lookups identify files by it).
pub fn sha1(file: &Path) -> std::io::Result<String> {
    crate::game::hashing::file(file, crate::game::hashing::Algo::Sha1)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::content::metadata::tests::jar;

    #[test]
    fn scans_switches_and_removes() {
        let dir = tempfile::tempdir().unwrap();
        let mods = dir.path().join("mods");
        std::fs::create_dir_all(mods.join("sub")).unwrap();
        jar(&mods.join("b.jar"), &[("fabric.mod.json", br#"{"id":"b","name":"Beta Mod","version":"2"}"#)]);
        jar(&mods.join("a.jar.disabled"), &[("x", b"y")]);
        std::fs::write(mods.join("notes.txt"), b"x").unwrap();
        let mut m = Manifest::load(dir.path());
        m.put("mods/a.jar", Entry { title: Some("Alpha".into()), version_number: Some("1.0".into()), ..Default::default() }).unwrap();
        let items = scan(dir.path(), ProjectType::Mod, Some(&m));
        assert_eq!(items.iter().map(Item::display_name).collect::<Vec<_>>(), vec!["Alpha", "Beta Mod"]);
        assert!(!items[0].enabled && items[1].enabled);
        assert_eq!(items[0].key, "mods/a.jar");
        assert_eq!(items[0].version().as_deref(), Some("1.0"));
        let on = set_enabled(&items[0], true).unwrap();
        assert!(on.ends_with("a.jar") && on.exists());
        let items = scan(dir.path(), ProjectType::Mod, Some(&m));
        remove(dir.path(), &items[0], &mut m).unwrap();
        assert!(!mods.join("a.jar").exists() && m.get("mods/a.jar").is_none());
    }
}
