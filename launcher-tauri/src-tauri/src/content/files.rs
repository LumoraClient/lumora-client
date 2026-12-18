//! Local files into and out of an instance: what a file is (by looking inside, Java `FileClassifier`), adding files
//! ("Datei hinzufügen …"), copying chosen files into another instance with their origin (Java `ContentTransfer`),
//! exporting chosen files to a folder and the data packs of a world. Nothing is overwritten without the player's
//! consent and nothing incompatible is copied.

use std::io::{Read, Seek};
use std::path::{Path, PathBuf};

use serde::Serialize;

use super::compat::{self, msg, Msg};
use super::installed::Item;
use super::manifest::{Manifest, DISABLED};
use super::metadata::ModMetadata;
use super::model::ProjectType;
use super::io_err;
use crate::game::error::{GResult, GameError};
use crate::game::instances::Kind;

#[derive(Clone, Copy, Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum FileKind {
    Mod,
    Modpack,
    ResourcePack,
    Datapack,
    Shader,
    World,
    InstanceArchive,
    Unknown,
}

impl FileKind {
    pub fn project_type(self) -> Option<ProjectType> {
        match self {
            FileKind::Mod => Some(ProjectType::Mod),
            FileKind::ResourcePack => Some(ProjectType::Resourcepack),
            FileKind::Datapack => Some(ProjectType::Datapack),
            FileKind::Shader => Some(ProjectType::Shader),
            _ => None,
        }
    }

    /// Language key suffix (`instance.file_kind.<id>`).
    pub fn id(self) -> &'static str {
        match self {
            FileKind::Mod => "mod",
            FileKind::Modpack => "modpack",
            FileKind::ResourcePack => "resource_pack",
            FileKind::Datapack => "datapack",
            FileKind::Shader => "shader",
            FileKind::World => "world",
            FileKind::InstanceArchive => "instance_archive",
            FileKind::Unknown => "unknown",
        }
    }
}

/// What a file is; mod jars come with their metadata.
pub fn classify(file: &Path) -> (FileKind, Option<ModMetadata>) {
    if !file.is_file() {
        return (FileKind::Unknown, None);
    }
    let name = file.file_name().map(|n| n.to_string_lossy().to_lowercase()).unwrap_or_default();
    let ext = name.rsplit_once('.').map(|(_, e)| e).unwrap_or("");
    match ext {
        "jar" => match ModMetadata::read(file) {
            Ok(Some(m)) => (FileKind::Mod, Some(m)),
            _ => (FileKind::Unknown, None),
        },
        "mrpack" => (FileKind::Modpack, None),
        "zip" => (classify_zip(file).unwrap_or(FileKind::Unknown), None),
        _ => (FileKind::Unknown, None),
    }
}

fn classify_zip(file: &Path) -> Option<FileKind> {
    let mut zip = zip::ZipArchive::new(std::fs::File::open(file).ok()?).ok()?;
    let has = |zip: &mut zip::ZipArchive<std::fs::File>, n: &str| zip.by_name(n).is_ok();
    if has(&mut zip, "modrinth.index.json") {
        return Some(FileKind::Modpack);
    }
    if has(&mut zip, "lumora-instance.json") {
        return Some(FileKind::InstanceArchive);
    }
    if has(&mut zip, "manifest.json") && is_curseforge_pack(&mut zip) {
        return Some(FileKind::Modpack);
    }
    let mcmeta = has(&mut zip, "pack.mcmeta");
    let (mut assets, mut data, mut shaders, mut level) = (false, false, false, false);
    for i in 0..zip.len().min(20_000) {
        let Ok(e) = zip.by_index_raw(i) else { continue };
        let Ok(raw) = e.name() else { continue };
        let name = raw.replace('\\', "/");
        assets |= name.starts_with("assets/");
        data |= name.starts_with("data/");
        shaders |= name.starts_with("shaders/");
        level |= name == "level.dat" || name.split_once('/').is_some_and(|(a, b)| !a.is_empty() && b == "level.dat");
    }
    Some(if level {
        FileKind::World
    } else if shaders && !mcmeta {
        FileKind::Shader
    } else if mcmeta && data && !assets {
        FileKind::Datapack
    } else if mcmeta {
        FileKind::ResourcePack
    } else {
        FileKind::Unknown
    })
}

/// A CurseForge modpack's `manifest.json` names `minecraft` (and, if any, `manifestType: minecraftModpack`).
fn is_curseforge_pack<R: Read + Seek>(zip: &mut zip::ZipArchive<R>) -> bool {
    let Ok(e) = zip.by_name("manifest.json") else { return false };
    if e.size() > 4 * 1024 * 1024 {
        return false;
    }
    let mut s = String::new();
    if e.take(4 * 1024 * 1024).read_to_string(&mut s).is_err() {
        return false;
    }
    serde_json::from_str::<serde_json::Value>(&s)
        .ok()
        .is_some_and(|v| v.get("minecraft").is_some() && v.get("manifestType").is_none_or(|t| t.as_str() == Some("minecraftModpack")))
}

/// The outcome of adding or copying files: what went in, what was refused and why, what needs the player's consent.
#[derive(Clone, Debug, Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct FilesResult {
    pub added: Vec<String>,
    pub refused: Vec<Msg>,
    /// Files whose name exists already: added only when asked again with `replace`.
    pub existing: Vec<String>,
}

fn copy_atomically(from: &Path, to: &Path) -> std::io::Result<()> {
    if let Some(dir) = to.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let tmp = to.with_file_name(format!("{}.lumora-part", to.file_name().unwrap_or_default().to_string_lossy()));
    std::fs::copy(from, &tmp)?;
    std::fs::rename(&tmp, to).inspect_err(|_| {
        let _ = std::fs::remove_file(&tmp);
    })
}

/// Copies local files into the right folder of the instance after checking what they are. Data packs go into the
/// world `world_dir` (None: refused). Files whose name exists already are only replaced when listed in `replace`.
pub fn add_files(kind: Kind, mc: &str, game_dir: &Path, files: &[PathBuf], world_dir: Option<&Path>, replace: &[String]) -> FilesResult {
    let mut out = FilesResult::default();
    for f in files {
        let name = f.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        let (kind_of, meta) = classify(f);
        let Some(t) = kind_of.project_type().filter(|t| compat::supports(kind, *t)) else {
            out.refused.push(msg("instance.add_file.refused", &[&name, &format!("@instance.file_kind.{}", kind_of.id())]));
            continue;
        };
        if t == ProjectType::Mod {
            if let Some(m) = &meta {
                let accepted = compat::mod_loaders(kind, mc);
                if !m.loaders.iter().any(|l| accepted.contains(l)) {
                    out.refused.push(msg("instance.add_file.wrong_loader", &[&name, &m.loaders.join(", "), kind.label()]));
                    continue;
                }
            }
        }
        let dir = if t == ProjectType::Datapack {
            match world_dir {
                Some(w) => w.join("datapacks"),
                None => {
                    out.refused.push(msg("drop.datapack.no_world", &[&name]));
                    continue;
                }
            }
        } else {
            game_dir.join(t.folder().unwrap_or("mods"))
        };
        let target = match crate::fsutil::resolve_inside(&dir, &name) {
            Ok(t) => t,
            Err(e) => {
                out.refused.push(msg("error.plain", &[&format!("{name}: {e}")]));
                continue;
            }
        };
        if target.exists() && !replace.contains(&name) {
            out.existing.push(name);
            continue;
        }
        match copy_atomically(f, &target) {
            Ok(()) => out.added.push(name),
            Err(e) => out.refused.push(msg("error.plain", &[&format!("{name}: {e}")])),
        }
    }
    out
}

/// Copies chosen files into another instance with their origin; nothing is overwritten, nothing incompatible copied.
pub fn transfer(items: &[Item], from_game: &Path, to_kind: Kind, to_mc: &str, to_game: &Path) -> GResult<FilesResult> {
    let mut out = FilesResult::default();
    let from = Manifest::load(from_game);
    let mut to = Manifest::load(to_game);
    for item in items {
        let t = item.project_type;
        let title = item.display_name();
        if !compat::supports(to_kind, t) {
            out.refused.push(msg("transfer.skip.type", &[&title, to_kind.label()]));
            continue;
        }
        if t == ProjectType::Mod {
            if let Some(m) = &item.meta {
                let accepted = compat::mod_loaders(to_kind, to_mc);
                if !m.loaders.iter().any(|l| accepted.contains(l)) {
                    out.refused.push(msg("transfer.skip.loader", &[&title, to_kind.label()]));
                    continue;
                }
            }
        }
        let folder = t.folder().ok_or_else(|| GameError::plain("no folder"))?;
        let dest = crate::fsutil::resolve_relative(to_game, &format!("{folder}/{}", item.file_name)).map_err(io_err)?;
        let base = item.file_name.strip_suffix(DISABLED).unwrap_or(&item.file_name);
        let dir = to_game.join(folder);
        if dest.exists() || dir.join(base).exists() || dir.join(format!("{base}{DISABLED}")).exists() {
            out.refused.push(msg("transfer.skip.exists", &[&title]));
            continue;
        }
        copy_atomically(&item.file, &dest).map_err(io_err)?;
        if let Some(e) = from.get(&item.key) {
            to.put(&item.key, e.clone()).map_err(io_err)?;
        }
        out.added.push(title);
    }
    if !out.added.is_empty() {
        to.save().map_err(io_err)?;
    }
    Ok(out)
}

/// Copies files into a folder the player chose; existing files there are kept. Returns how many were copied.
pub fn export_files(files: &[PathBuf], folder: &Path) -> GResult<usize> {
    std::fs::create_dir_all(folder).map_err(io_err)?;
    let mut n = 0;
    for f in files {
        let name = f.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        let dest = crate::fsutil::resolve_inside(folder, &name).map_err(io_err)?;
        if !dest.exists() {
            std::fs::copy(f, &dest).map_err(io_err)?;
            n += 1;
        }
    }
    Ok(n)
}

/// The data packs of a world: zip files and folders in `datapacks`.
pub fn datapacks(world_dir: &Path) -> Vec<String> {
    let Ok(read) = std::fs::read_dir(world_dir.join("datapacks")) else { return Vec::new() };
    let mut out: Vec<String> = read
        .flatten()
        .filter(|e| e.file_type().is_ok_and(|t| t.is_dir()) || e.file_name().to_string_lossy().to_lowercase().ends_with(".zip"))
        .map(|e| e.file_name().to_string_lossy().into_owned())
        .collect();
    out.sort_by_key(|n| n.to_lowercase());
    out
}

/// Removes a data pack (file or folder) of a world.
pub fn remove_datapack(world_dir: &Path, name: &str) -> GResult<()> {
    let p = crate::fsutil::resolve_inside(&world_dir.join("datapacks"), name).map_err(io_err)?;
    let meta = std::fs::symlink_metadata(&p).map_err(io_err)?;
    if meta.is_dir() {
        std::fs::remove_dir_all(&p).map_err(io_err)
    } else {
        std::fs::remove_file(&p).map_err(io_err)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::content::metadata::tests::jar;
    use crate::game::loader;

    #[test]
    fn classifies_by_content() {
        let dir = tempfile::tempdir().unwrap();
        let p = |n: &str| dir.path().join(n);
        jar(&p("m.jar"), &[("fabric.mod.json", br#"{"id":"m"}"#)]);
        jar(&p("rp.zip"), &[("pack.mcmeta", b"{}"), ("assets/x.png", b"x")]);
        jar(&p("dp.zip"), &[("pack.mcmeta", b"{}"), ("data/x.json", b"x")]);
        jar(&p("sh.zip"), &[("shaders/a.fsh", b"x")]);
        jar(&p("w.zip"), &[("MyWorld/level.dat", b"x")]);
        jar(&p("pack.zip"), &[("modrinth.index.json", b"{}")]);
        jar(&p("cf.zip"), &[("manifest.json", br#"{"manifestType":"minecraftModpack","minecraft":{}}"#)]);
        let kinds: Vec<FileKind> = ["m.jar", "rp.zip", "dp.zip", "sh.zip", "w.zip", "pack.zip", "cf.zip"].iter().map(|n| classify(&p(n)).0).collect();
        use FileKind::*;
        assert_eq!(kinds, vec![Mod, ResourcePack, Datapack, Shader, World, Modpack, Modpack]);
    }

    #[test]
    fn adds_checks_loader_and_asks_before_replacing() {
        let src = tempfile::tempdir().unwrap();
        let game = tempfile::tempdir().unwrap();
        let forge = src.path().join("forge.jar");
        jar(&forge, &[("META-INF/mods.toml", b"[[mods]]\nmodId=\"f\"\n")]);
        let fabric = src.path().join("fab.jar");
        jar(&fabric, &[("fabric.mod.json", br#"{"id":"fab"}"#)]);
        let kind = Kind::Loader(loader::Kind::Fabric);
        let r = add_files(kind, "1.21.1", game.path(), &[forge.clone(), fabric.clone()], None, &[]);
        assert_eq!(r.added, vec!["fab.jar"]);
        assert_eq!(r.refused[0].key, "instance.add_file.wrong_loader");
        let again = add_files(kind, "1.21.1", game.path(), std::slice::from_ref(&fabric), None, &[]);
        assert_eq!(again.existing, vec!["fab.jar"]);
        let replaced = add_files(kind, "1.21.1", game.path(), std::slice::from_ref(&fabric), None, &["fab.jar".into()]);
        assert_eq!(replaced.added, vec!["fab.jar"]);
        let vanilla = add_files(Kind::Vanilla, "1.21.1", game.path(), &[fabric], None, &[]);
        assert_eq!(vanilla.refused[0].key, "instance.add_file.refused");
    }
}
