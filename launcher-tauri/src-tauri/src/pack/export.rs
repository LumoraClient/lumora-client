//! Exports an instance, as the Java launcher's `InstanceExporter`:
//! - **.mrpack** (Modrinth format): files from Modrinth's CDN are listed with their download address and hashes,
//!   every other file of the content folders goes into `overrides/`; worlds are not part of a modpack;
//! - **Lumora archive** (.zip): `lumora-instance.json` and the whole game folder, for a 1:1 copy on another PC.
//!
//! Logs, crash reports, locks and caches are never exported.

use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;

use regex::Regex;
use serde::Deserialize;
use serde_json::{json, Value};

use super::safezip::{self, Writer};
use crate::content::installed::{self, Item};
use crate::content::manifest::Manifest;
use crate::content::model::{ProjectType, ProjectVersion};
use crate::game::error::{GResult, GameError};
use crate::game::hashing::{self, Algo};
use crate::game::instances::{Instance, Kind};
use crate::game::loader;

pub const ARCHIVE_MARKER: &str = "lumora-instance.json";

static SKIP: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^((.*/)?(logs|crash-reports|\.natives)(/.*)?|.*\.lumora-running[^/]*\.lock|(.*/)?\.lumora(/.*)?|.*\.lumora-part|.*\.disabled)$").unwrap()
});

const CONTENT_TYPES: [ProjectType; 3] = [ProjectType::Mod, ProjectType::Resourcepack, ProjectType::Shader];

/// Which folders go into a modpack's overrides besides the content folders.
#[derive(Clone, Copy, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MrpackOptions {
    pub config: bool,
    pub options: bool,
    pub servers: bool,
}

#[derive(Debug)]
pub struct Exported {
    pub file: PathBuf,
    pub downloads: usize,
    pub overrides: usize,
}

fn io(e: std::io::Error) -> GameError {
    GameError::plain(e.to_string())
}

/// Enabled content files of a modpack export with their SHA-1.
pub fn content_items(game: &Path) -> Vec<(Item, String)> {
    let manifest = Manifest::load(game);
    let mut out = Vec::new();
    for t in CONTENT_TYPES {
        for item in installed::scan(game, t, Some(&manifest)) {
            if !item.enabled {
                continue;
            }
            let sha1 = item.origin.as_ref().and_then(|o| o.sha1.clone()).or_else(|| installed::sha1(&item.file).ok());
            if let Some(sha1) = sha1 {
                out.push((item, sha1));
            }
        }
    }
    out
}

/// SHA-1 of the files without a recorded download address (looked up on Modrinth in one request).
pub fn unknown_origins(items: &[(Item, String)]) -> Vec<String> {
    items.iter().filter(|(i, _)| i.origin.as_ref().and_then(|o| o.url.as_ref()).is_none()).map(|(_, s)| s.clone()).collect()
}

fn mrpack_loader_key(kind: Kind) -> Option<&'static str> {
    match kind.loader()? {
        loader::Kind::Fabric => Some("fabric-loader"),
        loader::Kind::Quilt => Some("quilt-loader"),
        loader::Kind::Forge => Some("forge"),
        loader::Kind::NeoForge => Some("neoforge"),
    }
}

/// Writes the .mrpack. `looked_up`: Modrinth versions by SHA-1 for files the launcher did not record.
#[allow(clippy::too_many_arguments)]
pub fn mrpack(
    i: &Instance,
    game: &Path,
    loader_version: Option<&str>,
    name: &str,
    version: &str,
    opt: MrpackOptions,
    items: &[(Item, String)],
    looked_up: &HashMap<String, ProjectVersion>,
    target: &Path,
) -> GResult<Exported> {
    if i.kind() == Kind::Lumora {
        return Err(GameError::new("export.error.lumora", &[]));
    }
    let mut files = Vec::new();
    let mut overrides: BTreeMap<String, PathBuf> = BTreeMap::new();
    for (item, sha1) in items {
        let mut url = item.origin.as_ref().and_then(|o| o.url.clone());
        let mut sha512 = item.origin.as_ref().and_then(|o| o.sha512.clone());
        if url.is_none() {
            if let Some(f) = looked_up.get(sha1).and_then(|v| v.files.iter().find(|f| f.sha1.as_deref().is_some_and(|s| s.eq_ignore_ascii_case(sha1)))) {
                url = f.url.clone();
                sha512 = f.sha512.clone();
            }
        }
        let path = format!("{}/{}", item.project_type.folder().unwrap_or("mods"), item.file_name);
        match url.filter(|u| u.starts_with("https://cdn.modrinth.com/")) {
            Some(url) => {
                let sha512 = match sha512 {
                    Some(s) => s,
                    None => hashing::file(&item.file, Algo::Sha512).map_err(io)?,
                };
                files.push(json!({
                    "path": path,
                    "hashes": {"sha1": sha1, "sha512": sha512},
                    "env": {"client": "required", "server": "optional"},
                    "downloads": [url],
                    "fileSize": item.size,
                }));
            }
            None => {
                overrides.insert(path, item.file.clone());
            }
        }
    }
    if opt.config {
        for dir in ["config", "defaultconfigs", "kubejs"] {
            add_tree(game, dir, &mut overrides)?;
        }
    }
    for (on, f) in [(opt.options, "options.txt"), (opt.servers, "servers.dat")] {
        if on && game.join(f).is_file() {
            overrides.insert(f.into(), game.join(f));
        }
    }
    let mut deps = serde_json::Map::new();
    deps.insert("minecraft".into(), Value::String(i.minecraft_version.clone()));
    if let (Some(key), Some(lv)) = (mrpack_loader_key(i.kind()), loader_version) {
        let mc_prefix = format!("{}-", i.minecraft_version);
        let lv = if i.kind() == Kind::Loader(loader::Kind::Forge) { lv.strip_prefix(&mc_prefix).unwrap_or(lv) } else { lv };
        deps.insert(key.into(), Value::String(lv.into()));
    }
    let index = json!({
        "formatVersion": 1,
        "game": "minecraft",
        "versionId": if version.trim().is_empty() { "1.0.0" } else { version.trim() },
        "name": if name.trim().is_empty() { i.name.as_str() } else { name.trim() },
        "files": files,
        "dependencies": deps,
    });
    let mut w = Writer::create(target).map_err(io)?;
    let r = (|| -> std::io::Result<()> {
        w.bytes(super::mrpack::INDEX, serde_json::to_string_pretty(&index)?.as_bytes())?;
        if let Some(icon) = i.icon_file().filter(|f| f.is_file() && f.to_string_lossy().ends_with(".png")) {
            w.file("overrides/icon.png", &icon)?;
        }
        for (rel, file) in &overrides {
            w.file(&format!("overrides/{rel}"), file)?;
        }
        Ok(())
    })();
    if let Err(e) = r {
        w.abort();
        return Err(io(e));
    }
    w.finish().map_err(io)?;
    log::info!("Exported {} as .mrpack: {} downloads, {} overrides", i.key(), files.len(), overrides.len());
    Ok(Exported { file: target.to_path_buf(), downloads: files.len(), overrides: overrides.len() })
}

fn add_tree(game: &Path, dir: &str, into: &mut BTreeMap<String, PathBuf>) -> GResult<()> {
    let root = game.join(dir);
    if !root.is_dir() {
        return Ok(());
    }
    for (rel, p) in safezip::walk(&root).map_err(io)? {
        let rel = format!("{dir}/{rel}");
        if !SKIP.is_match(&rel) {
            into.insert(rel, p);
        }
    }
    Ok(())
}

/// Lumora archive: the instance description plus the whole game folder (worlds included).
pub fn archive(i: &Instance, game: &Path, target: &Path) -> GResult<Exported> {
    let mut meta = i.clone();
    meta.id = String::new();
    meta.java_path = None; // a path of this PC
    let mut w = Writer::create(target).map_err(io)?;
    let mut n = 0;
    let r = (|| -> std::io::Result<()> {
        w.bytes(ARCHIVE_MARKER, serde_json::to_string_pretty(&meta)?.as_bytes())?;
        if let (Some(icon), Some(file)) = (&i.icon, i.icon_file().filter(|f| f.is_file())) {
            w.file(icon, &file)?;
        }
        for (rel, p) in safezip::walk(game)? {
            let skip = if let Some(rest) = rel.strip_prefix(".lumora/") { rest != "content.json" } else { SKIP.is_match(&rel) && !rel.ends_with(".disabled") };
            if skip {
                continue;
            }
            if w.file(&format!("minecraft/{rel}"), &p)? {
                n += 1;
            }
        }
        Ok(())
    })();
    if let Err(e) = r {
        w.abort();
        return Err(io(e));
    }
    w.finish().map_err(io)?;
    Ok(Exported { file: target.to_path_buf(), downloads: 0, overrides: n })
}

/// A file name for the save dialog: the instance name with only safe characters.
pub fn suggested_name(name: &str, ext: &str) -> String {
    let base: String = name.chars().map(|c| if c.is_ascii_alphanumeric() || " _.-".contains(c) { c } else { '_' }).collect();
    let base = base.trim();
    format!("{}.{ext}", if base.is_empty() { "instance" } else { base })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::content::manifest::Entry;

    fn instance(dir: &Path, kind: &str) -> Instance {
        Instance { id: "test".into(), name: "My Pack".into(), kind: kind.into(), minecraft_version: "1.20.1".into(), dir: Some(dir.to_path_buf()), ..Default::default() }
    }

    #[test]
    fn mrpack_links_modrinth_files_and_packs_the_rest() {
        let dir = tempfile::tempdir().unwrap();
        let game = dir.path().join("minecraft");
        std::fs::create_dir_all(game.join("mods")).unwrap();
        std::fs::create_dir_all(game.join("config/sub")).unwrap();
        std::fs::create_dir_all(game.join("logs")).unwrap();
        std::fs::write(game.join("mods/linked.jar"), b"linked").unwrap();
        std::fs::write(game.join("mods/local.jar"), b"local").unwrap();
        std::fs::write(game.join("mods/off.jar.disabled"), b"off").unwrap();
        std::fs::write(game.join("config/sub/a.toml"), b"a").unwrap();
        std::fs::write(game.join("logs/latest.log"), b"log").unwrap();
        let mut m = Manifest::load(&game);
        m.put("mods/linked.jar", Entry { url: Some("https://cdn.modrinth.com/data/AAAAAAAA/versions/BBBBBBBB/linked.jar".into()), ..Default::default() }).unwrap();
        m.save().unwrap();
        let i = instance(dir.path(), "forge");
        let items = content_items(&game);
        assert_eq!(items.len(), 2);
        assert_eq!(unknown_origins(&items).len(), 1);
        let target = dir.path().join("out.mrpack");
        let opt = MrpackOptions { config: true, options: false, servers: false };
        let r = mrpack(&i, &game, Some("1.20.1-47.2.0"), "", "", opt, &items, &HashMap::new(), &target).unwrap();
        assert_eq!((r.downloads, r.overrides), (1, 2));
        // the result reads back as an importable pack
        let p = super::super::mrpack::analyze(&target).unwrap();
        assert!(p.importable(), "{:?}", p.problems);
        assert_eq!(p.name, "My Pack");
        assert_eq!(p.loader_version.as_deref(), Some("1.20.1-47.2.0"));
        assert_eq!(p.override_files, 2);
        let mut z = safezip::open(&target).unwrap();
        let idx: Value = serde_json::from_slice(&safezip::read(&mut z, "modrinth.index.json", 1 << 20).unwrap().unwrap()).unwrap();
        assert_eq!(idx["dependencies"]["forge"], "47.2.0");
        assert!(safezip::read(&mut z, "overrides/config/sub/a.toml", 10).unwrap().is_some());
        assert!(safezip::read(&mut z, "overrides/mods/local.jar", 10).unwrap().is_some());
    }

    #[test]
    fn lumora_instances_only_as_archive() {
        let dir = tempfile::tempdir().unwrap();
        let game = dir.path().join("minecraft");
        std::fs::create_dir_all(game.join("saves/w")).unwrap();
        std::fs::create_dir_all(game.join(".lumora/client")).unwrap();
        std::fs::write(game.join("saves/w/level.dat"), b"w").unwrap();
        std::fs::write(game.join(".lumora/client/x"), b"x").unwrap();
        std::fs::write(game.join(".lumora/content.json"), b"{}").unwrap();
        let i = instance(dir.path(), "lumora");
        let err = mrpack(&i, &game, None, "", "", MrpackOptions::default(), &[], &HashMap::new(), &dir.path().join("x.mrpack")).unwrap_err();
        assert_eq!(err.key, "export.error.lumora");
        let r = archive(&i, &game, &dir.path().join("a.zip")).unwrap();
        assert_eq!(r.overrides, 2);
        let mut z = safezip::open(&dir.path().join("a.zip")).unwrap();
        assert!(safezip::read(&mut z, ARCHIVE_MARKER, 1 << 20).unwrap().is_some());
        assert!(safezip::read(&mut z, "minecraft/.lumora/client/x", 10).unwrap().is_none());
        assert_eq!(suggested_name("Mein Pack: 2/3", "zip"), "Mein Pack_ 2_3.zip");
    }
}
