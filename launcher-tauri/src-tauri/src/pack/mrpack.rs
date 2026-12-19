//! Modrinth modpacks (`.mrpack`, the "Modrinth Modpack Format"), as the Java launcher's `MrpackImporter`. Two steps:
//! 1. [`analyze`] reads `modrinth.index.json` and the archive listing only and returns a [`Preview`] (name, Minecraft
//!    version, loader, files by folder, overrides, download size) with every reason it cannot be imported;
//! 2. the import (`game::packs`) creates a new, independent instance, downloads every file from an allowed host with
//!    its SHA-512, unpacks `overrides/` and then `client-overrides/` (safe paths only) and removes the half-made
//!    instance again on any failure or cancel.
//!
//! Files the pack marks as unsupported on the client are skipped; optional client files can be left out.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

use serde::Serialize;
use serde_json::Value;

use super::safezip;
use crate::content::compat::{msg, Msg};
use crate::content::manifest::{Entry, Manifest};
use crate::game::hashing::Expected;
use crate::game::instances::Kind;
use crate::game::loader;

pub const INDEX: &str = "modrinth.index.json";
/// Hosts the format allows for downloads (each is also on the launcher's download allow-list).
pub const ALLOWED_HOSTS: &[&str] = &["cdn.modrinth.com", "github.com", "raw.githubusercontent.com", "gitlab.com"];

/// One file the pack downloads, checked with SHA-512 where the pack has one, else SHA-1 (CurseForge).
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PackFile {
    pub path: String,
    #[serde(skip)]
    pub url: String,
    #[serde(skip)]
    pub sha1: Option<String>,
    #[serde(skip)]
    pub sha512: Option<String>,
    pub size: u64,
    pub optional: bool,
    #[serde(skip)]
    pub platform: Option<String>,
    #[serde(skip)]
    pub project_id: Option<String>,
    #[serde(skip)]
    pub version_id: Option<String>,
}

impl PackFile {
    pub fn expected(&self) -> Option<Expected> {
        match (&self.sha512, &self.sha1) {
            (Some(h), _) => Expected::sha512(h).ok(),
            (None, Some(h)) => Expected::sha1(h).ok(),
            _ => None,
        }
    }
}

/// What a pack contains and needs, before anything is written.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Preview {
    #[serde(skip)]
    pub file: PathBuf,
    pub name: String,
    pub version: Option<String>,
    pub summary: Option<String>,
    pub minecraft_version: Option<String>,
    #[serde(skip)]
    pub kind: Kind,
    /// Loader version as the loaders install it (Forge with the Minecraft version in front).
    pub loader_version: Option<String>,
    pub files: Vec<PackFile>,
    /// Downloaded files per top folder ("mods" → 120).
    pub folders: BTreeMap<String, usize>,
    pub override_files: usize,
    pub download_bytes: u64,
    pub override_bytes: u64,
    /// Pack icon as a data URL (PNG from the overrides).
    pub icon: Option<String>,
    /// Reasons the pack cannot be imported (empty = importable).
    pub problems: Vec<Msg>,
    pub skipped_server_only: usize,
    /// Folder in the archive that is copied into the game folder.
    #[serde(skip)]
    pub overrides: String,
    /// Files that may only be downloaded by hand (name and page), left out on import.
    pub manual: Vec<String>,
    /// "mrpack" or "curseforge".
    pub format: &'static str,
    pub author: Option<String>,
}

impl Preview {
    pub fn importable(&self) -> bool {
        self.problems.is_empty()
    }
}

/// The UI's view of a preview: the preview plus kind id and label.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PreviewView {
    #[serde(flatten)]
    pub preview: Preview,
    pub kind: &'static str,
    pub kind_label: &'static str,
    pub importable: bool,
}

impl From<Preview> for PreviewView {
    fn from(p: Preview) -> Self {
        Self { kind: p.kind.id(), kind_label: p.kind.label(), importable: p.importable(), preview: p }
    }
}

pub fn str_of<'a>(o: &'a Value, k: &str) -> Option<&'a str> {
    match o.get(k)? {
        Value::String(s) => Some(s),
        _ => None,
    }
}

fn valid_mc(mc: &str) -> bool {
    !mc.is_empty() && mc.len() <= 32 && mc.bytes().all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b))
}

/// The error of an unreadable file as a readable message key.
pub fn read_error(e: &std::io::Error) -> Msg {
    if e.kind() == std::io::ErrorKind::InvalidData {
        msg("mrpack.error.zip", &[])
    } else {
        msg("mrpack.error.read", &[&e.to_string()])
    }
}

pub fn analyze(file: &Path) -> Result<Preview, Msg> {
    analyze_with(file, ALLOWED_HOSTS, false)
}

/// `allow_local_http`: tests only (http://127.0.0.1 download URLs).
pub fn analyze_with(file: &Path, hosts: &[&str], allow_local_http: bool) -> Result<Preview, Msg> {
    let mut zip = safezip::open(file).map_err(|e| read_error(&e))?;
    let raw = safezip::read(&mut zip, INDEX, 16 * 1024 * 1024).map_err(|e| read_error(&e))?.ok_or_else(|| msg("mrpack.error.no_index", &[]))?;
    let o: Value = serde_json::from_slice(&raw).map_err(|e| msg("mrpack.error.index", &[&e.to_string()]))?;
    if !o.is_object() {
        return Err(msg("mrpack.error.index", &["not an object"]));
    }
    let mut problems = Vec::new();
    let format = o.get("formatVersion").and_then(Value::as_i64).unwrap_or(-1);
    if format != 1 {
        problems.push(msg("mrpack.error.format", &[&format.to_string()]));
    }
    if str_of(&o, "game") != Some("minecraft") {
        problems.push(msg("mrpack.error.game", &[str_of(&o, "game").unwrap_or("null")]));
    }
    let empty = serde_json::Map::new();
    let deps = o.get("dependencies").and_then(Value::as_object).unwrap_or(&empty);
    let mc = deps.get("minecraft").and_then(Value::as_str).map(str::to_string);
    if !mc.as_deref().is_some_and(valid_mc) {
        problems.push(msg("mrpack.error.no_minecraft", &[]));
    }
    let mut kind = Kind::Vanilla;
    let mut loader_version: Option<String> = None;
    let mut loaders = 0;
    for (k, v) in deps {
        let l = match k.as_str() {
            "fabric-loader" => Some(loader::Kind::Fabric),
            "quilt-loader" => Some(loader::Kind::Quilt),
            "forge" => Some(loader::Kind::Forge),
            "neoforge" => Some(loader::Kind::NeoForge),
            "minecraft" => None,
            other => {
                problems.push(msg("mrpack.error.dependency", &[other]));
                None
            }
        };
        if let Some(l) = l {
            kind = Kind::Loader(l);
            loader_version = v.as_str().map(str::to_string);
            loaders += 1;
        }
    }
    if loaders > 1 {
        problems.push(msg("mrpack.error.loaders", &[]));
    }
    if let Some(lv) = loader_version.clone() {
        if !loader::valid_version(&lv) {
            problems.push(msg("mrpack.error.loader_version", &[&lv]));
            loader_version = None;
        }
    }
    if let (Kind::Loader(loader::Kind::Forge), Some(lv), Some(mc)) = (kind, &loader_version, &mc) {
        if !lv.starts_with(&format!("{mc}-")) {
            loader_version = Some(format!("{mc}-{lv}")); // Forge's Maven version carries the Minecraft version
        }
    }
    let mut files = Vec::new();
    let mut folders = BTreeMap::new();
    let mut bytes = 0u64;
    let mut server_only = 0;
    for f in o.get("files").and_then(Value::as_array).into_iter().flatten() {
        let raw_path = str_of(f, "path").unwrap_or("");
        let Ok(path) = safezip::checked_name(raw_path) else {
            problems.push(msg("mrpack.error.path", &[raw_path]));
            continue;
        };
        let mut optional = false;
        if let Some(env) = f.get("env").filter(|e| e.is_object()) {
            match str_of(env, "client") {
                Some("unsupported") => {
                    server_only += 1;
                    continue;
                }
                Some("optional") => optional = true,
                _ => {}
            }
        }
        let hashes = f.get("hashes").cloned().unwrap_or(Value::Null);
        let sha1 = str_of(&hashes, "sha1").map(str::to_lowercase);
        let sha512 = str_of(&hashes, "sha512").filter(|h| h.len() == 128 && h.bytes().all(|b| b.is_ascii_hexdigit())).map(str::to_lowercase);
        let Some(sha512) = sha512 else {
            problems.push(msg("mrpack.error.hash", &[&path]));
            continue;
        };
        let url = f
            .get("downloads")
            .and_then(Value::as_array)
            .into_iter()
            .flatten()
            .filter_map(Value::as_str)
            .find(|u| allowed_url(u, hosts, allow_local_http))
            .map(str::to_string);
        let Some(url) = url else {
            problems.push(msg("mrpack.error.host", &[&path]));
            continue;
        };
        let size = f.get("fileSize").and_then(Value::as_u64).unwrap_or(0);
        bytes += size;
        let top = path.split_once('/').map(|(t, _)| t).unwrap_or("").to_string();
        *folders.entry(top).or_insert(0) += 1;
        files.push(PackFile { path, url, sha1, sha512: Some(sha512), size, optional, platform: None, project_id: None, version_id: None });
    }
    let (override_files, override_bytes) = count_overrides(&mut zip, &["overrides/", "client-overrides/"]).map_err(|e| read_error(&e))?;
    let icon = icon_of(&mut zip, "overrides/icon.png");
    Ok(Preview {
        file: file.to_path_buf(),
        name: str_of(&o, "name").map(str::trim).filter(|n| !n.is_empty()).map(str::to_string).unwrap_or_else(|| file_name(file)),
        version: str_of(&o, "versionId").map(str::to_string),
        summary: str_of(&o, "summary").map(str::to_string),
        minecraft_version: mc,
        kind,
        loader_version,
        files,
        folders,
        override_files,
        download_bytes: bytes,
        override_bytes,
        icon,
        problems,
        skipped_server_only: server_only,
        overrides: "overrides".into(),
        manual: vec![],
        format: "mrpack",
        author: None,
    })
}

pub fn file_name(file: &Path) -> String {
    file.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default()
}

pub fn count_overrides(zip: &mut safezip::Zip, prefixes: &[&str]) -> std::io::Result<(usize, u64)> {
    let mut n = 0;
    let mut bytes = 0;
    for (name, dir, size) in safezip::list(zip)? {
        if !dir && prefixes.iter().any(|p| name.starts_with(p)) {
            n += 1;
            bytes += size;
        }
    }
    Ok((n, bytes))
}

/// The pack's icon as a data URL (PNG up to 1 MB), else None.
pub fn icon_of(zip: &mut safezip::Zip, name: &str) -> Option<String> {
    let data = safezip::read(zip, name, 1024 * 1024).ok()??;
    crate::content::installed::png_url(&data)
}

pub fn allowed_url(url: &str, hosts: &[&str], allow_local_http: bool) -> bool {
    let Ok(u) = url::Url::parse(url) else { return false };
    let host = u.host_str().unwrap_or("");
    if allow_local_http && u.scheme() == "http" && host == "127.0.0.1" {
        return true;
    }
    u.scheme() == "https" && hosts.contains(&host)
}

/// Project and version id of a Modrinth CDN file URL (`https://cdn.modrinth.com/data/<project>/versions/<version>/<file>`).
pub fn modrinth_ids(url: &str) -> Option<(String, String)> {
    let u = url::Url::parse(url).ok()?;
    if u.host_str() != Some("cdn.modrinth.com") {
        return None;
    }
    let parts: Vec<&str> = u.path().trim_start_matches('/').split('/').collect();
    let id = |s: &str| s.len() == 8 && s.bytes().all(|b| b.is_ascii_alphanumeric());
    match parts.as_slice() {
        ["data", p, "versions", v, f] if id(p) && id(v) && !f.is_empty() => Some((p.to_string(), v.to_string())),
        _ => None,
    }
}

/// Files from Modrinth's CDN (or a CurseForge pack) get a manifest entry, so updates and names work later.
pub fn record_origin(game: &Path, p: &Preview, pack_project: Option<&str>) -> std::io::Result<()> {
    let mut manifest = Manifest::load(game);
    for f in &p.files {
        let mut parts = f.path.split('/');
        let (Some(folder), Some(_), None) = (parts.next(), parts.next(), parts.next()) else { continue };
        if !["mods", "resourcepacks", "shaderpacks"].contains(&folder) || !game.join(&f.path).is_file() {
            continue;
        }
        let mut e = Entry::default();
        if let Some(platform) = &f.platform {
            e.platform = Some(platform.clone());
            e.project_id = f.project_id.clone();
            e.version_id = f.version_id.clone();
        } else if let Some((pid, vid)) = modrinth_ids(&f.url) {
            e.platform = Some("modrinth".into());
            e.project_id = Some(pid);
            e.version_id = Some(vid);
        }
        e.url = Some(f.url.clone());
        e.sha1 = f.sha1.clone();
        e.sha512 = f.sha512.clone();
        if let Some(pp) = pack_project {
            e.required_by = vec![pp.to_string()];
        }
        e.installed = Some(loader::now_iso());
        manifest.put(&f.path, e)?;
    }
    manifest.save()
}

#[cfg(test)]
pub mod tests {
    use super::*;

    pub fn write_zip(path: &Path, entries: &[(&str, &[u8])]) {
        let mut w = safezip::Writer::create(path).unwrap();
        for (n, d) in entries {
            w.bytes(n, d).unwrap();
        }
        w.finish().unwrap();
    }

    fn index(files: &str, deps: &str) -> String {
        format!(r#"{{"formatVersion":1,"game":"minecraft","versionId":"2.0","name":"Test Pack","summary":"S","files":[{files}],"dependencies":{{"minecraft":"1.20.1",{deps}}}}}"#)
    }

    #[test]
    fn previews_files_overrides_and_loader() {
        let dir = tempfile::tempdir().unwrap();
        let f = dir.path().join("p.mrpack");
        let sha = "a".repeat(128);
        let files = format!(
            r#"{{"path":"mods/a.jar","hashes":{{"sha1":"{s1}","sha512":"{sha}"}},"downloads":["https://evil.example/a.jar","https://cdn.modrinth.com/data/AAAAAAAA/versions/BBBBBBBB/a.jar"],"fileSize":100}},
               {{"path":"mods/server.jar","env":{{"client":"unsupported","server":"required"}},"hashes":{{"sha512":"{sha}"}},"downloads":["https://cdn.modrinth.com/x"]}},
               {{"path":"resourcepacks/opt.zip","env":{{"client":"optional"}},"hashes":{{"sha512":"{sha}"}},"downloads":["https://github.com/x/y.zip"],"fileSize":5}}"#,
            s1 = "b".repeat(40)
        );
        write_zip(&f, &[(INDEX, index(&files, r#""forge":"47.2.0""#).as_bytes()), ("overrides/config/x.toml", b"x=1"), ("client-overrides/options.txt", b"o")]);
        let p = analyze(&f).unwrap();
        assert!(p.importable(), "{:?}", p.problems);
        assert_eq!(p.name, "Test Pack");
        assert_eq!(p.kind, Kind::Loader(loader::Kind::Forge));
        assert_eq!(p.loader_version.as_deref(), Some("1.20.1-47.2.0"));
        assert_eq!(p.files.len(), 2);
        assert_eq!(p.files[0].url, "https://cdn.modrinth.com/data/AAAAAAAA/versions/BBBBBBBB/a.jar");
        assert!(p.files[1].optional);
        assert_eq!(p.skipped_server_only, 1);
        assert_eq!(p.override_files, 2);
        assert_eq!(p.download_bytes, 105);
        assert_eq!(p.folders.get("mods"), Some(&1));
        assert_eq!(modrinth_ids(&p.files[0].url), Some(("AAAAAAAA".into(), "BBBBBBBB".into())));
    }

    #[test]
    fn lists_every_problem() {
        let dir = tempfile::tempdir().unwrap();
        let f = dir.path().join("p.mrpack");
        let files = r#"{"path":"../evil.jar","hashes":{"sha512":"x"},"downloads":[]},
                       {"path":"mods/nohash.jar","hashes":{"sha1":"abc"},"downloads":["https://cdn.modrinth.com/a"]},
                       {"path":"mods/badhost.jar","hashes":{"sha512":"AAAA"},"downloads":["http://cdn.modrinth.com/a"]}"#;
        let sha = "c".repeat(128);
        let files = files.replace("\"AAAA\"", &format!("\"{sha}\""));
        write_zip(&f, &[(INDEX, index(&files, r#""fabric-loader":"0.15.0","quilt-loader":"0.20","unknown-thing":"1""#).as_bytes())]);
        let p = analyze(&f).unwrap();
        let keys: Vec<&str> = p.problems.iter().map(|m| m.key.as_str()).collect();
        for k in ["mrpack.error.path", "mrpack.error.hash", "mrpack.error.host", "mrpack.error.loaders", "mrpack.error.dependency"] {
            assert!(keys.contains(&k), "{k} missing in {keys:?}");
        }
        assert!(!p.importable());
    }

    #[test]
    fn refuses_non_packs() {
        let dir = tempfile::tempdir().unwrap();
        let f = dir.path().join("x.zip");
        write_zip(&f, &[("a.txt", b"a")]);
        assert_eq!(analyze(&f).unwrap_err().key, "mrpack.error.no_index");
        std::fs::write(&f, b"not a zip").unwrap();
        assert_eq!(analyze(&f).unwrap_err().key, "mrpack.error.zip");
    }
}
