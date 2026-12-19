//! Finds instances of other launchers on this PC, as the Java launcher's `LauncherImport`. Read-only towards the
//! other launcher: its folders are only read, never changed. Formats:
//! - Prism Launcher / MultiMC: `instance.cfg` + `mmc-pack.json`, game folder `.minecraft` or `minecraft`
//! - CurseForge app: `minecraftinstance.json` in the instance folder
//! - Modrinth App: `profile.json` of a profile (older app versions)
//! - Official launcher: `launcher_profiles.json`, profiles with their own game folder
//!
//! Copying into a new instance is done by `game::packs`.

use std::path::{Path, PathBuf};
use std::sync::LazyLock;

use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;

use super::cfpack;
use super::mrpack::str_of;
use crate::game::instances::{Kind, MAX_NAME};
use crate::game::loader;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Source {
    Prism,
    Multimc,
    Curseforge,
    ModrinthApp,
    Official,
    Folder,
}

impl Source {
    pub fn id(self) -> &'static str {
        match self {
            Source::Prism => "prism",
            Source::Multimc => "multimc",
            Source::Curseforge => "curseforge",
            Source::ModrinthApp => "modrinth_app",
            Source::Official => "official",
            Source::Folder => "folder",
        }
    }
}

/// One instance found somewhere.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Found {
    pub source: Source,
    pub name: String,
    pub minecraft_version: String,
    #[serde(skip)]
    pub kind: Kind,
    pub kind_id: &'static str,
    pub kind_label: &'static str,
    pub loader_version: Option<String>,
    pub game_dir: PathBuf,
    pub icon: Option<PathBuf>,
}

/// Folders a copy leaves behind: runtime leftovers of the other launcher.
pub static SKIP: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^((logs|crash-reports|natives|\.natives|\.cache|\.fabric|\.mixin\.out|essential|\.lumora)(/.*)?|.*\.lock|usercache\.json|usernamecache\.json)$").unwrap()
});

/// Default folders of the known launchers on this PC (only the ones that exist).
pub fn known_locations() -> Vec<(Source, PathBuf)> {
    let mut out = Vec::new();
    let mut put = |s, p: PathBuf| {
        if p.exists() {
            out.push((s, p));
        }
    };
    if let Some(app) = std::env::var_os("APPDATA").map(PathBuf::from) {
        put(Source::Prism, app.join("PrismLauncher").join("instances"));
        put(Source::ModrinthApp, app.join("ModrinthApp").join("profiles"));
        put(Source::Official, app.join(".minecraft").join("launcher_profiles.json"));
    }
    if let Some(home) = std::env::var_os(if cfg!(windows) { "USERPROFILE" } else { "HOME" }).map(PathBuf::from) {
        put(Source::Curseforge, home.join("curseforge").join("minecraft").join("Instances"));
        put(Source::Multimc, home.join("MultiMC").join("instances"));
    }
    out
}

/// Instances in one launcher's folder (or, for [`Source::Folder`], anything recognisable in or below a folder).
pub fn scan(source: Source, location: &Path) -> Vec<Found> {
    let mut out = Vec::new();
    match source {
        Source::Official => out.extend(official(location)),
        Source::Folder => scan_folder(location, &mut out, 0),
        _ => {
            for d in sorted_dirs(location) {
                if let Some(f) = detect(&d, source) {
                    out.push(f);
                }
            }
        }
    }
    out
}

fn sorted_dirs(dir: &Path) -> Vec<PathBuf> {
    let mut v: Vec<PathBuf> = std::fs::read_dir(dir)
        .map(|r| r.flatten().filter(|e| e.file_type().is_ok_and(|t| t.is_dir())).map(|e| e.path()).collect())
        .unwrap_or_default();
    v.sort();
    v
}

fn scan_folder(dir: &Path, out: &mut Vec<Found>, depth: u32) {
    if depth > 3 || !dir.is_dir() {
        return;
    }
    if let Some(f) = detect(dir, Source::Folder) {
        out.push(f);
        return;
    }
    if dir.join("launcher_profiles.json").is_file() {
        out.extend(official(&dir.join("launcher_profiles.json")));
    }
    for d in sorted_dirs(dir).into_iter().take(200) {
        scan_folder(&d, out, depth + 1);
    }
}

/// Recognises one instance folder of any known launcher.
pub fn detect(d: &Path, hint: Source) -> Option<Found> {
    let pick = |s: Source| if hint == Source::Folder { Source::Folder } else { s };
    let r = if d.join("mmc-pack.json").is_file() {
        prism(d, if hint == Source::Multimc { Source::Multimc } else { pick(Source::Prism) })
    } else if d.join("minecraftinstance.json").is_file() {
        curseforge(d, pick(Source::Curseforge))
    } else if d.join("profile.json").is_file() {
        modrinth_app(d, pick(Source::ModrinthApp))
    } else {
        return None;
    };
    r.unwrap_or_else(|e| {
        log::warn!("Could not read instance {}: {e}", d.display());
        None
    })
}

fn read_json(f: &Path) -> std::io::Result<Value> {
    if std::fs::metadata(f)?.len() > 4 * 1024 * 1024 {
        return Err(std::io::Error::other("file too large"));
    }
    serde_json::from_slice(&std::fs::read(f)?).map_err(std::io::Error::other)
}

fn prism(d: &Path, source: Source) -> std::io::Result<Option<Found>> {
    let pack = read_json(&d.join("mmc-pack.json"))?;
    let mut mc = None;
    let mut kind = Kind::Vanilla;
    let mut loader_version = None;
    for c in pack.get("components").and_then(Value::as_array).into_iter().flatten() {
        let version = str_of(c, "version").map(str::to_string);
        let l = match str_of(c, "uid") {
            Some("net.minecraft") => {
                mc = version;
                continue;
            }
            Some("net.fabricmc.fabric-loader") => loader::Kind::Fabric,
            Some("org.quiltmc.quilt-loader") => loader::Kind::Quilt,
            Some("net.minecraftforge") => loader::Kind::Forge,
            Some("net.neoforged") => loader::Kind::NeoForge,
            _ => continue,
        };
        kind = Kind::Loader(l);
        loader_version = version;
    }
    let mut name = d.file_name().unwrap_or_default().to_string_lossy().to_string();
    if let Ok(cfg) = std::fs::read_to_string(d.join("instance.cfg")) {
        if let Some(n) = cfg.lines().find_map(|l| l.strip_prefix("name=")) {
            name = n.trim().to_string();
        }
    }
    let game = if d.join(".minecraft").is_dir() { d.join(".minecraft") } else { d.join("minecraft") };
    let icon = Some(d.join("icon.png")).filter(|p| p.is_file());
    Ok(found(source, &name, mc.as_deref(), kind, loader_version, game, icon))
}

fn curseforge(d: &Path, source: Source) -> std::io::Result<Option<Found>> {
    let o = read_json(&d.join("minecraftinstance.json"))?;
    let mc = str_of(&o, "gameVersion").map(str::to_string);
    let mut kind = Kind::Vanilla;
    let mut lv = None;
    if let Some(base) = o.get("baseModLoader").filter(|b| b.is_object()) {
        let (k, v) = cfpack::loader_of(str_of(base, "name").unwrap_or(""), mc.as_deref().unwrap_or(""));
        if let Some(k) = k {
            kind = Kind::Loader(k);
            lv = v;
        }
    }
    let name = str_of(&o, "name").map(str::to_string).unwrap_or_else(|| d.file_name().unwrap_or_default().to_string_lossy().to_string());
    Ok(found(source, &name, mc.as_deref(), kind, lv, d.to_path_buf(), None))
}

fn modrinth_app(d: &Path, source: Source) -> std::io::Result<Option<Found>> {
    let o = read_json(&d.join("profile.json"))?;
    let meta = o.get("metadata").filter(|m| m.is_object()).unwrap_or(&o);
    let mc = str_of(meta, "game_version").map(str::to_string);
    let kind = str_of(meta, "loader").and_then(Kind::of).filter(|k| *k != Kind::Lumora).unwrap_or(Kind::Vanilla);
    let lv = meta.get("loader_version").filter(|l| l.is_object()).and_then(|l| str_of(l, "id")).map(str::to_string);
    let name = str_of(meta, "name").map(str::to_string).unwrap_or_else(|| d.file_name().unwrap_or_default().to_string_lossy().to_string());
    Ok(found(source, &name, mc.as_deref(), kind, lv, d.to_path_buf(), None))
}

static FABRIC_ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^fabric-loader-([^-]+)-(.+)$").unwrap());
static QUILT_ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^quilt-loader-([^-]+)-(.+)$").unwrap());
static FORGE_ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(.+?)-forge-(.+)$").unwrap());
static NEOFORGE_ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^neoforge-(.+)$").unwrap());

/// Profiles of the official launcher that have their own game folder (the shared .minecraft is never copied whole).
pub fn official(profiles_file: &Path) -> Vec<Found> {
    let Ok(o) = read_json(profiles_file) else { return vec![] };
    let mut out = Vec::new();
    for p in o.get("profiles").and_then(Value::as_object).into_iter().flat_map(|m| m.values()) {
        let (Some(dir), Some(version)) = (str_of(p, "gameDir"), str_of(p, "lastVersionId")) else { continue };
        if version.starts_with("latest-") {
            continue;
        }
        let game = PathBuf::from(dir);
        if !game.is_dir() {
            continue;
        }
        let (mut kind, mut mc, mut lv) = (Kind::Vanilla, Some(version.to_string()), None);
        if let Some(m) = FABRIC_ID.captures(version) {
            (kind, lv, mc) = (Kind::Loader(loader::Kind::Fabric), Some(m[1].to_string()), Some(m[2].to_string()));
        } else if let Some(m) = QUILT_ID.captures(version) {
            (kind, lv, mc) = (Kind::Loader(loader::Kind::Quilt), Some(m[1].to_string()), Some(m[2].to_string()));
        } else if let Some(m) = FORGE_ID.captures(version) {
            (kind, lv, mc) = (Kind::Loader(loader::Kind::Forge), Some(format!("{}-{}", &m[1], &m[2])), Some(m[1].to_string()));
        } else if let Some(m) = NEOFORGE_ID.captures(version) {
            (kind, lv, mc) = (Kind::Loader(loader::Kind::NeoForge), Some(m[1].to_string()), None); // NeoForge profiles do not name the Minecraft version
        }
        let name = str_of(p, "name").filter(|n| !n.trim().is_empty()).unwrap_or(version);
        if let Some(f) = found(Source::Official, name, mc.as_deref(), kind, lv, game, None) {
            out.push(f);
        }
    }
    out
}

fn found(source: Source, name: &str, mc: Option<&str>, kind: Kind, loader_version: Option<String>, game: PathBuf, icon: Option<PathBuf>) -> Option<Found> {
    let mc = mc.filter(|m| !m.is_empty() && m.len() <= 32 && m.bytes().all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b)))?;
    if !game.is_dir() {
        return None;
    }
    let mut lv = loader_version.filter(|l| loader::valid_version(l));
    if kind == Kind::Loader(loader::Kind::Forge) {
        lv = lv.map(|l| if l.starts_with(&format!("{mc}-")) { l } else { format!("{mc}-{l}") });
    }
    let mut n = name.trim().to_string();
    if n.is_empty() {
        n = game.file_name().unwrap_or_default().to_string_lossy().to_string();
    }
    if n.chars().count() > MAX_NAME {
        n = n.chars().take(MAX_NAME).collect();
    }
    Some(Found { source, name: n, minecraft_version: mc.to_string(), kind, kind_id: kind.id(), kind_label: kind.label(), loader_version: lv, game_dir: game, icon })
}

/// Size of what an import copies.
pub fn size(f: &Found, worlds: bool) -> u64 {
    let total = super::safezip::tree_size(&f.game_dir);
    if worlds {
        total
    } else {
        total.saturating_sub(super::safezip::tree_size(&f.game_dir.join("saves")))
    }
}

/// Copies `from` into `to` (only reading the source), leaving out what `skip` names; `progress` gets (done, total).
pub fn copy(from: &Path, to: &Path, skip: &dyn Fn(&str) -> bool, progress: &dyn Fn(usize, usize), cancelled: &dyn Fn() -> bool) -> std::io::Result<()> {
    let files: Vec<(String, PathBuf)> = super::safezip::walk(from)?.into_iter().filter(|(rel, _)| !skip(rel)).collect();
    for (k, (rel, p)) in files.iter().enumerate() {
        if cancelled() {
            return Err(std::io::Error::new(std::io::ErrorKind::Interrupted, "cancelled"));
        }
        let dest = crate::fsutil::resolve_relative(to, rel)?;
        if let Some(parent) = dest.parent() {
            std::fs::create_dir_all(parent)?;
        }
        std::fs::copy(p, &dest)?;
        progress(k + 1, files.len());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recognises_prism_curseforge_modrinth_and_official() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        let prism_dir = root.join("prism/MyPack");
        std::fs::create_dir_all(prism_dir.join(".minecraft/mods")).unwrap();
        std::fs::write(prism_dir.join("instance.cfg"), "InstanceType=OneSix\nname=Prism Pack\n").unwrap();
        std::fs::write(
            prism_dir.join("mmc-pack.json"),
            r#"{"components":[{"uid":"net.minecraft","version":"1.20.1"},{"uid":"net.minecraftforge","version":"47.2.0"}]}"#,
        )
        .unwrap();
        let cf = root.join("cf/Inst");
        std::fs::create_dir_all(&cf).unwrap();
        std::fs::write(cf.join("minecraftinstance.json"), r#"{"name":"CF","gameVersion":"1.20.1","baseModLoader":{"name":"fabric-0.15.0-1.20.1"}}"#).unwrap();
        let mr = root.join("mr/Prof");
        std::fs::create_dir_all(&mr).unwrap();
        std::fs::write(mr.join("profile.json"), r#"{"metadata":{"name":"MR","game_version":"1.21","loader":"quilt","loader_version":{"id":"0.26.0"}}}"#).unwrap();
        let game = root.join("officialgame");
        std::fs::create_dir_all(&game).unwrap();
        let profiles = root.join("launcher_profiles.json");
        let g = game.to_string_lossy().replace('\\', "\\\\");
        std::fs::write(
            &profiles,
            format!(r#"{{"profiles":{{"a":{{"name":"Off","gameDir":"{g}","lastVersionId":"1.20.1-forge-47.1.0"}},"b":{{"lastVersionId":"latest-release","gameDir":"{g}"}}}}}}"#),
        )
        .unwrap();

        let p = scan(Source::Prism, &root.join("prism"));
        assert_eq!(p.len(), 1);
        assert_eq!((p[0].name.as_str(), p[0].kind, p[0].loader_version.as_deref()), ("Prism Pack", Kind::Loader(loader::Kind::Forge), Some("1.20.1-47.2.0")));
        assert!(p[0].game_dir.ends_with(".minecraft"));
        let c = scan(Source::Curseforge, &root.join("cf"));
        assert_eq!((c[0].kind, c[0].loader_version.as_deref()), (Kind::Loader(loader::Kind::Fabric), Some("0.15.0")));
        let m = scan(Source::ModrinthApp, &root.join("mr"));
        assert_eq!((m[0].name.as_str(), m[0].kind), ("MR", Kind::Loader(loader::Kind::Quilt)));
        let o = official(&profiles);
        assert_eq!(o.len(), 1);
        assert_eq!((o[0].minecraft_version.as_str(), o[0].loader_version.as_deref()), ("1.20.1", Some("1.20.1-47.1.0")));
        let all = scan(Source::Folder, root);
        assert_eq!(all.len(), 4, "{all:?}");
        assert!(all.iter().all(|f| f.source == Source::Folder || f.source == Source::Official));
    }

    #[test]
    fn copies_without_leftovers() {
        let dir = tempfile::tempdir().unwrap();
        let from = dir.path().join("from");
        std::fs::create_dir_all(from.join("logs")).unwrap();
        std::fs::create_dir_all(from.join("saves/w")).unwrap();
        std::fs::write(from.join("logs/latest.log"), "x").unwrap();
        std::fs::write(from.join("saves/w/level.dat"), "w").unwrap();
        std::fs::write(from.join("options.txt"), "o").unwrap();
        let to = dir.path().join("to");
        copy(&from, &to, &|rel| SKIP.is_match(rel) || rel.starts_with("saves/"), &|_, _| {}, &|| false).unwrap();
        assert!(to.join("options.txt").is_file());
        assert!(!to.join("logs").exists());
        assert!(!to.join("saves").exists());
        assert!(from.join("logs/latest.log").is_file(), "the source is only read");
    }
}
