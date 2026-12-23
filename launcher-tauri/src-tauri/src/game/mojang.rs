//! Mojang's version metadata: manifest v2, version JSON (verified against the manifest SHA-1 and cached so an
//! installed version starts offline), rules, the resolved version for this OS and the asset index.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};

use serde::Deserialize;
use serde_json::Value;

use super::download::{Downloader, Task};
use super::error::{bail, GResult, GameError};
use super::hashing::{self, Expected};
use crate::fsutil;

pub const VERSION_MANIFEST: &str = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
pub const RESOURCES: &str = "https://resources.download.minecraft.net/";

#[derive(Deserialize, Debug, Clone, Default)]
#[serde(rename_all = "camelCase")]
pub struct VersionJson {
    pub id: String,
    #[serde(default, rename = "type")]
    pub kind: Option<String>,
    #[serde(default)]
    pub inherits_from: Option<String>,
    #[serde(default)]
    pub main_class: Option<String>,
    #[serde(default)]
    pub arguments: Option<Arguments>,
    #[serde(default)]
    pub minecraft_arguments: Option<String>,
    #[serde(default)]
    pub libraries: Vec<Library>,
    #[serde(default)]
    pub asset_index: Option<AssetIndexRef>,
    #[serde(default)]
    pub downloads: HashMap<String, Download>,
    #[serde(default)]
    pub java_version: Option<JavaVersion>,
    #[serde(default)]
    pub logging: Option<Logging>,
}

impl VersionJson {
    /// Mojang lists arm64 libraries for macOS since 1.19. Older versions only have Intel ones.
    pub fn runs_on_apple_silicon(&self) -> bool {
        self.libraries.iter().any(|l| l.name.starts_with("org.lwjgl:") && l.name.ends_with(":natives-macos-arm64"))
    }
}

#[derive(Deserialize, Debug, Clone, Default)]
pub struct Arguments {
    #[serde(default)]
    pub game: Vec<Value>,
    #[serde(default)]
    pub jvm: Vec<Value>,
}

#[derive(Deserialize, Debug, Clone, Default)]
pub struct Library {
    pub name: String,
    #[serde(default)]
    pub downloads: Option<LibraryDownloads>,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub sha1: Option<String>,
    #[serde(default)]
    pub size: Option<u64>,
    #[serde(default)]
    pub rules: Option<Vec<Rule>>,
    #[serde(default)]
    pub natives: Option<HashMap<String, String>>,
    #[serde(default)]
    pub extract: Option<Extract>,
}

#[derive(Deserialize, Debug, Clone, Default)]
pub struct Extract {
    #[serde(default)]
    pub exclude: Vec<String>,
}

#[derive(Deserialize, Debug, Clone, Default)]
pub struct LibraryDownloads {
    #[serde(default)]
    pub artifact: Option<Download>,
    #[serde(default)]
    pub classifiers: Option<HashMap<String, Download>>,
}

#[derive(Deserialize, Debug, Clone, Default)]
pub struct Download {
    #[serde(default)]
    pub path: Option<String>,
    #[serde(default)]
    pub sha1: Option<String>,
    #[serde(default)]
    pub size: u64,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub id: Option<String>,
}

#[derive(Deserialize, Debug, Clone, Default)]
#[serde(rename_all = "camelCase")]
pub struct AssetIndexRef {
    pub id: String,
    pub sha1: String,
    #[serde(default)]
    pub size: u64,
    pub url: String,
}

#[derive(Deserialize, Debug, Clone, Default)]
#[serde(rename_all = "camelCase")]
pub struct JavaVersion {
    #[serde(default)]
    pub component: Option<String>,
    #[serde(default)]
    pub major_version: u32,
}

#[derive(Deserialize, Debug, Clone, Default)]
pub struct Logging {
    #[serde(default)]
    pub client: Option<LoggingEntry>,
}

#[derive(Deserialize, Debug, Clone, Default)]
pub struct LoggingEntry {
    #[serde(default)]
    pub argument: Option<String>,
    #[serde(default)]
    pub file: Option<Download>,
}

#[derive(Deserialize, Debug, Clone, Default)]
pub struct Rule {
    pub action: String,
    #[serde(default)]
    pub os: Option<OsRule>,
    #[serde(default)]
    pub features: Option<HashMap<String, bool>>,
}

#[derive(Deserialize, Debug, Clone, Default)]
pub struct OsRule {
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub arch: Option<String>,
    #[serde(default)]
    pub version: Option<String>,
}

/// The operating system in Mojang's vocabulary.
#[derive(Clone, Debug)]
pub struct Os {
    pub name: &'static str,
    pub arch: &'static str,
    pub version: String,
    pub arm64: bool,
    pub bits64: bool,
}

impl Os {
    pub fn current() -> Self {
        let name = if cfg!(windows) {
            "windows"
        } else if cfg!(target_os = "macos") {
            "osx"
        } else {
            "linux"
        };
        let (arch, arm64, bits64) = if cfg!(target_arch = "x86_64") {
            ("x86_64", false, true)
        } else if cfg!(target_arch = "aarch64") {
            ("arm64", true, true)
        } else if cfg!(target_arch = "x86") {
            ("x86", false, false)
        } else {
            ("unknown", false, true)
        };
        // Windows 10 and 11 both report 10.0 (as Java's os.version does).
        let version = if cfg!(windows) { "10.0".to_string() } else { String::new() };
        Self { name, arch, version, arm64, bits64 }
    }

    pub fn apple_silicon(&self) -> bool {
        self.name == "osx" && self.arm64
    }

    /// The same Mac as an Intel program sees it (Rosetta 2).
    pub fn as_intel(&self) -> Self {
        Self { arch: "x86_64", arm64: false, ..self.clone() }
    }

    /// Key in Mojang's java-runtime manifest (all.json).
    pub fn java_runtime_platform(&self) -> &'static str {
        match (self.name, self.arch) {
            ("windows", "arm64") => "windows-arm64",
            ("windows", "x86") => "windows-x86",
            ("windows", _) => "windows-x64",
            ("osx", "arm64") => "mac-os-arm64",
            ("osx", _) => "mac-os",
            (_, "x86") => "linux-i386",
            _ => "linux",
        }
    }
}

/// Mojang rule lists: start with "disallow", apply each matching rule in order; no rules means "allow".
pub fn allowed(rules: Option<&[Rule]>, os: &Os, features: &HashMap<&str, bool>) -> bool {
    let Some(rules) = rules.filter(|r| !r.is_empty()) else {
        return true;
    };
    let mut allowed = false;
    for r in rules {
        if rule_matches(r, os, features) {
            allowed = r.action == "allow";
        }
    }
    allowed
}

fn rule_matches(rule: &Rule, os: &Os, features: &HashMap<&str, bool>) -> bool {
    if let Some(o) = &rule.os {
        if let Some(n) = &o.name {
            let arm_variant = os.arm64 && *n == format!("{}-arm64", os.name);
            if n != os.name && !arm_variant {
                return false;
            }
        }
        if o.arch.as_ref().is_some_and(|a| a != os.arch) {
            return false;
        }
        if let Some(v) = &o.version {
            match regex::Regex::new(v) {
                Ok(re) if re.is_match(&os.version) => {}
                _ => return false,
            }
        }
    }
    if let Some(f) = &rule.features {
        for (k, want) in f {
            if features.get(k.as_str()).copied().unwrap_or(false) != *want {
                return false;
            }
        }
    }
    true
}

/// `group:artifact:version[:classifier][@extension]`
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Maven {
    pub group: String,
    pub artifact: String,
    pub version: String,
    pub classifier: Option<String>,
    pub ext: String,
}

impl Maven {
    pub fn parse(name: &str) -> GResult<Self> {
        let (coords, ext) = name.split_once('@').unwrap_or((name, "jar"));
        let p: Vec<&str> = coords.split(':').collect();
        if p.len() < 3 || p.len() > 4 || p.iter().any(|s| s.is_empty() || s.contains('/') || s.contains('\\') || s.contains("..")) {
            bail!("Invalid maven coordinate: {name}");
        }
        Ok(Self {
            group: p[0].into(),
            artifact: p[1].into(),
            version: p[2].into(),
            classifier: p.get(3).map(|s| s.to_string()),
            ext: ext.into(),
        })
    }

    pub fn file_name(&self) -> String {
        format!("{}-{}{}.{}", self.artifact, self.version, self.classifier.as_ref().map(|c| format!("-{c}")).unwrap_or_default(), self.ext)
    }

    pub fn path(&self) -> String {
        format!("{}/{}/{}/{}", self.group.replace('.', "/"), self.artifact, self.version, self.file_name())
    }

    pub fn coordinates(&self) -> String {
        format!("{}:{}:{}{}", self.group, self.artifact, self.version, self.classifier.as_ref().map(|c| format!(":{c}")).unwrap_or_default())
    }

    pub fn dedupe_key(&self) -> String {
        format!("{}:{}{}", self.group, self.artifact, self.classifier.as_ref().map(|c| format!(":{c}")).unwrap_or_default())
    }

    fn with_classifier(&self, c: &str) -> Self {
        Self { classifier: Some(c.into()), ..self.clone() }
    }
}

#[derive(Clone, Debug)]
pub struct ResolvedLibrary {
    pub name: String,
    /// Relative to the libraries directory.
    pub path: String,
    pub url: Option<String>,
    pub sha1: Option<String>,
    pub size: u64,
}

#[derive(Clone, Debug)]
pub struct NativeLibrary {
    pub name: String,
    pub path: String,
    pub url: String,
    pub sha1: Option<String>,
    pub size: u64,
    pub excludes: Vec<String>,
}

/// JVM arguments the official launcher passed to versions without an `arguments` block.
const LEGACY_JVM_ARGS: &[&str] = &[
    "-Djava.library.path=${natives_directory}",
    "-Dminecraft.launcher.brand=${launcher_name}",
    "-Dminecraft.launcher.version=${launcher_version}",
    "-cp",
    "${classpath}",
];

/// A version JSON filtered for this OS, merged with a loader profile where there is one (`ResolvedVersion.merge`).
#[derive(Clone, Debug)]
pub struct Resolved {
    pub id: String,
    /// Id of the vanilla version (the loader profile's parent).
    pub vanilla_id: String,
    pub kind: Option<String>,
    pub main_class: String,
    pub jvm_args: Vec<Value>,
    pub game_args: Vec<Value>,
    pub libraries: Vec<ResolvedLibrary>,
    pub natives: Vec<NativeLibrary>,
    pub asset_index: AssetIndexRef,
    pub client_jar: Download,
    pub java_version: Option<JavaVersion>,
    pub logging: Option<LoggingEntry>,
}

impl Resolved {
    pub fn new(v: &VersionJson, os: &Os) -> GResult<Self> {
        Self::merge(None, v, os)
    }

    /// The vanilla version with a loader profile on top: the profile's libraries first (they win over the vanilla ones
    /// with the same group and artifact), its arguments after the vanilla ones, its main class.
    pub fn merge(child: Option<&VersionJson>, parent: &VersionJson, os: &Os) -> GResult<Self> {
        if let Some(c) = child {
            if c.inherits_from.as_ref().is_some_and(|i| *i != parent.id) {
                bail!("Profile {} inherits from {} but parent is {}", c.id, c.inherits_from.as_deref().unwrap_or(""), parent.id);
            }
        }
        let legacy = parent.minecraft_arguments.as_deref().filter(|s| !s.trim().is_empty());
        if parent.arguments.is_none() && legacy.is_none() {
            bail!("Version {} has neither 'arguments' nor 'minecraftArguments'", parent.id);
        }
        let mut libs: Vec<ResolvedLibrary> = Vec::new();
        let mut natives: Vec<NativeLibrary> = Vec::new();
        let mut taken: HashSet<String> = HashSet::new();
        if let Some(c) = child {
            add_libraries(&mut libs, &mut natives, &mut taken, &c.libraries, os)?;
        }
        add_libraries(&mut libs, &mut natives, &mut taken, &parent.libraries, os)?;
        let (mut jvm, mut game) = match &parent.arguments {
            Some(a) => (a.jvm.clone(), a.game.clone()),
            None => {
                // a loader profile with its own legacy string replaces the vanilla one (as the official launcher does)
                let own = child.and_then(|c| c.minecraft_arguments.as_deref()).filter(|s| !s.trim().is_empty());
                (
                    LEGACY_JVM_ARGS.iter().map(|s| Value::String((*s).into())).collect(),
                    own.or(legacy).unwrap_or("").split_whitespace().map(|s| Value::String(s.into())).collect(),
                )
            }
        };
        if let Some(a) = child.and_then(|c| c.arguments.as_ref()) {
            jvm.extend(a.jvm.iter().cloned());
            game.extend(a.game.iter().cloned());
        }
        let client = parent.downloads.get("client").filter(|c| c.sha1.is_some() && c.url.is_some()).cloned();
        let Some(client_jar) = client else { bail!("Version {} has no client download", parent.id) };
        let Some(asset_index) = parent.asset_index.clone() else { bail!("Version {} has no asset index", parent.id) };
        let main_class = child.and_then(|c| c.main_class.clone()).or_else(|| parent.main_class.clone());
        Ok(Self {
            id: child.map(|c| c.id.clone()).unwrap_or_else(|| parent.id.clone()),
            vanilla_id: parent.id.clone(),
            kind: parent.kind.clone(),
            main_class: main_class.ok_or_else(|| GameError::tech(format!("Version {} has no main class", parent.id)))?,
            jvm_args: jvm,
            game_args: game,
            libraries: libs,
            natives,
            asset_index,
            client_jar,
            java_version: parent.java_version.clone(),
            logging: parent.logging.as_ref().and_then(|l| l.client.clone()),
        })
    }
}

fn add_libraries(libs: &mut Vec<ResolvedLibrary>, natives: &mut Vec<NativeLibrary>, taken: &mut HashSet<String>, list: &[Library], os: &Os) -> GResult<()> {
    for l in list {
        if !allowed(l.rules.as_deref(), os, &HashMap::new()) {
            continue;
        }
        let c = Maven::parse(&l.name)?;
        let key = c.dedupe_key();
        if let Some(map) = l.natives.as_ref().filter(|m| !m.is_empty()) {
            // own namespace: Mojang lists e.g. org.lwjgl:lwjgl twice (classes and natives) from 1.13 to 1.18
            if !taken.insert(format!("natives:{key}")) {
                continue;
            }
            add_native(natives, l, map, &c, os);
            if let Some(a) = l.downloads.as_ref().and_then(|d| d.artifact.as_ref()).filter(|a| a.url.is_some()) {
                if taken.insert(key) {
                    libs.push(ResolvedLibrary {
                        name: l.name.clone(),
                        path: a.path.clone().filter(|p| !p.is_empty()).unwrap_or_else(|| c.path()),
                        url: a.url.clone(),
                        sha1: a.sha1.clone(),
                        size: a.size,
                    });
                }
            }
            continue;
        }
        if !taken.insert(key) {
            continue;
        }
        let lib = match l.downloads.as_ref().and_then(|d| d.artifact.as_ref()) {
            Some(a) => ResolvedLibrary {
                name: l.name.clone(),
                path: a.path.clone().filter(|p| !p.is_empty()).unwrap_or_else(|| c.path()),
                // an empty url: created by the loader installer (no download source)
                url: a.url.clone().filter(|u| !u.is_empty()),
                sha1: a.sha1.clone().filter(|s| !s.is_empty()),
                size: a.size,
            },
            None => {
                let base = l.url.clone().unwrap_or_else(|| "https://libraries.minecraft.net/".into());
                let base = if base.ends_with('/') { base } else { format!("{base}/") };
                ResolvedLibrary {
                    name: l.name.clone(),
                    path: c.path(),
                    url: Some(format!("{base}{}", c.path())),
                    sha1: l.sha1.clone().filter(|s| !s.is_empty()),
                    size: l.size.unwrap_or(0),
                }
            }
        };
        libs.push(lib);
    }
    Ok(())
}

fn add_native(out: &mut Vec<NativeLibrary>, l: &Library, map: &HashMap<String, String>, c: &Maven, os: &Os) {
    let Some(template) = map.get(os.name) else { return };
    let classifier = template.replace("${arch}", if os.bits64 { "64" } else { "32" });
    let excludes = l.extract.as_ref().map(|e| e.exclude.clone()).unwrap_or_default();
    let nc = c.with_classifier(&classifier);
    let d = l.downloads.as_ref().and_then(|d| d.classifiers.as_ref()).and_then(|m| m.get(&classifier));
    let lib = if let Some(d) = d.filter(|d| d.url.is_some()) {
        NativeLibrary {
            name: nc.coordinates(),
            path: d.path.clone().filter(|p| !p.is_empty()).unwrap_or_else(|| nc.path()),
            url: d.url.clone().unwrap_or_default(),
            sha1: d.sha1.clone(),
            size: d.size,
            excludes,
        }
    } else if let Some(base) = &l.url {
        let base = if base.ends_with('/') { base.clone() } else { format!("{base}/") };
        NativeLibrary { name: nc.coordinates(), path: nc.path(), url: format!("{base}{}", nc.path()), sha1: None, size: 0, excludes }
    } else {
        return;
    };
    if !out.iter().any(|n| n.name == lib.name) {
        out.push(lib);
    }
}

#[derive(Deserialize)]
struct Manifest {
    #[serde(default)]
    versions: Vec<ManifestEntry>,
}

#[derive(Deserialize)]
struct ManifestEntry {
    id: String,
    #[serde(default, rename = "type")]
    kind: String,
    url: String,
    sha1: String,
}

/// One entry of Mojang's version list.
#[derive(Clone, Debug, serde::Serialize)]
pub struct GameVersion {
    pub id: String,
    #[serde(rename = "type")]
    pub kind: String,
}

/// Minecraft versions from Mojang's manifest, newest first: releases, and snapshots too if asked. The list is kept in
/// `versions/version_manifest_v2.json` so instance creation also works offline.
pub async fn game_versions(dl: &Downloader, versions_dir: &Path, snapshots: bool) -> GResult<Vec<GameVersion>> {
    let cached = versions_dir.join("version_manifest_v2.json");
    let body = match dl.fetch_string(VERSION_MANIFEST).await {
        Ok(b) => {
            fsutil::write_atomically(&cached, b.as_bytes())?;
            b
        }
        Err(e) => std::fs::read_to_string(&cached).map_err(|_| e)?,
    };
    let m: Manifest = serde_json::from_str(&body)?;
    let id = regex::Regex::new(r"^[0-9A-Za-z._ -]{1,32}$").expect("valid regex");
    Ok(m
        .versions
        .into_iter()
        .filter(|e| id.is_match(&e.id) && (e.kind == "release" || snapshots && e.kind == "snapshot"))
        .map(|e| GameVersion { id: e.id, kind: e.kind })
        .collect())
}

/// Mojang's version JSON for `version`, verified against the manifest and cached in `versions/<v>/<v>.json`;
/// offline the cached copy is used if its recorded hash still matches.
pub async fn vanilla(dl: &Downloader, versions_dir: &Path, version: &str) -> GResult<VersionJson> {
    let cached = inside(versions_dir, &format!("{version}/{version}.json"))?;
    let hash_file = cached.with_file_name(format!("{version}.json.sha1"));
    let online = async {
        let manifest: Manifest = serde_json::from_str(&dl.fetch_string(VERSION_MANIFEST).await?)?;
        let Some(entry) = manifest.versions.into_iter().find(|e| e.id == version) else {
            bail!("Minecraft {version} is not listed in Mojang's version manifest");
        };
        let expected = Expected::sha1(&entry.sha1).map_err(GameError::tech)?;
        if !hashing::matches(&cached, &expected) {
            let body = dl.fetch_verified(&entry.url, &expected).await?;
            fsutil::write_atomically(&cached, body.as_bytes())?;
            fsutil::write_atomically(&hash_file, entry.sha1.as_bytes())?;
        }
        Ok::<(), GameError>(())
    }
    .await;
    if let Err(e) = online {
        let ok = std::fs::read_to_string(&hash_file)
            .ok()
            .and_then(|h| Expected::sha1(&h).ok())
            .is_some_and(|exp| hashing::matches(&cached, &exp));
        if !ok {
            return Err(e);
        }
        log::warn!("Using cached version metadata for {version} ({e})");
    }
    Ok(serde_json::from_str(&std::fs::read_to_string(&cached)?)?)
}

#[derive(Deserialize)]
struct AssetIndexDoc {
    #[serde(default)]
    objects: HashMap<String, AssetObject>,
}

#[derive(Deserialize)]
struct AssetObject {
    hash: String,
    #[serde(default)]
    size: u64,
}

/// Download tasks for every object of an asset index file (unique hashes).
pub fn asset_tasks(index_file: &Path, assets_dir: &Path) -> GResult<Vec<Task>> {
    let doc: AssetIndexDoc = serde_json::from_str(&std::fs::read_to_string(index_file)?)?;
    if doc.objects.is_empty() {
        bail!("Asset index has no objects");
    }
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for o in doc.objects.values() {
        let expected = Expected::sha1(&o.hash).map_err(|_| GameError::tech(format!("Asset index contains an invalid hash: {}", o.hash)))?;
        if !seen.insert(o.hash.clone()) {
            continue;
        }
        let rel = format!("{}/{}", &o.hash[..2], o.hash);
        out.push(Task { url: format!("{RESOURCES}{rel}"), target: assets_dir.join("objects").join(&o.hash[..2]).join(&o.hash), expected, size: o.size });
    }
    Ok(out)
}

/// `base/rel` for a relative path from metadata (no `..`, no absolute paths).
pub fn inside(base: &Path, rel: &str) -> GResult<PathBuf> {
    let p = Path::new(rel);
    if rel.is_empty() || p.is_absolute() || p.components().any(|c| !matches!(c, std::path::Component::Normal(_))) {
        bail!("Unsafe path in metadata: {rel}");
    }
    Ok(base.join(p))
}

#[cfg(test)]
mod tests;
