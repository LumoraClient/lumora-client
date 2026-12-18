//! Mod loaders (Fabric, Quilt, Forge, NeoForge), ported from the Java launcher's `dev.lumora.launcher.core.loader`:
//! version lists (cached for half an hour, offline from `versions/.loader-cache`), the launch profile of a loader
//! version and the marker `.lumora-loader.json` that lists what is installed.

mod fabric;
mod forge;
pub mod maven;

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex};
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};

use super::download::Downloader;
use super::error::{GResult, GameError};
use super::install::Report;
use super::mojang::{inside, VersionJson};
use crate::fsutil;

pub const MARKER: &str = ".lumora-loader.json";
const LIST_TTL: Duration = Duration::from_secs(30 * 60);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Kind {
    Fabric,
    Quilt,
    Forge,
    NeoForge,
}

pub const ALL: [Kind; 4] = [Kind::Fabric, Kind::Quilt, Kind::Forge, Kind::NeoForge];

impl Kind {
    pub fn of(id: &str) -> Option<Self> {
        ALL.into_iter().find(|k| k.id() == id)
    }

    pub fn id(self) -> &'static str {
        match self {
            Kind::Fabric => "fabric",
            Kind::Quilt => "quilt",
            Kind::Forge => "forge",
            Kind::NeoForge => "neoforge",
        }
    }

    /// Product name (not translated).
    pub fn display_name(self) -> &'static str {
        match self {
            Kind::Fabric => "Fabric",
            Kind::Quilt => "Quilt",
            Kind::Forge => "Forge",
            Kind::NeoForge => "NeoForge",
        }
    }

    pub fn description_key(self) -> &'static str {
        match self {
            Kind::Fabric => "loader.fabric.description",
            Kind::Quilt => "loader.quilt.description",
            Kind::Forge => "loader.forge.description",
            Kind::NeoForge => "loader.neoforge.description",
        }
    }

    pub fn supports(self, mc: &str) -> bool {
        match self {
            Kind::Quilt => !fabric::legacy(mc),
            Kind::NeoForge => forge::neo_supports(mc),
            _ => true,
        }
    }

    /// Forge / NeoForge patch the vanilla jar with their own tools: it must exist (with Java) before the install.
    pub fn needs_own_client_jar(self) -> bool {
        matches!(self, Kind::Forge | Kind::NeoForge)
    }

    /// Variant of the Lumora Client for this loader: "fabric" (Fabric, Quilt) or "forge" (Forge, NeoForge).
    pub fn lumora_variant(self) -> &'static str {
        match self {
            Kind::Fabric | Kind::Quilt => "fabric",
            Kind::Forge | Kind::NeoForge => "forge",
        }
    }

    pub fn profile_id(self, mc: &str, version: &str) -> String {
        match self {
            Kind::Fabric => format!("fabric-loader-{version}-{mc}"),
            Kind::Quilt => format!("quilt-loader-{version}-{mc}"),
            Kind::Forge => format!("forge-{version}"),
            Kind::NeoForge => format!("neoforge-{version}"),
        }
    }
}

/// One version of a loader; `label` is what the player sees (Forge: without the Minecraft prefix).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct LoaderVersion {
    pub version: String,
    pub label: String,
    pub stable: bool,
    pub recommended: bool,
}

pub fn valid_version(v: &str) -> bool {
    !v.is_empty() && v.len() <= 80 && v.bytes().all(|b| b.is_ascii_alphanumeric() || b"._+-".contains(&b))
}

impl LoaderVersion {
    fn new(version: &str, label: &str, stable: bool, recommended: bool) -> Self {
        Self { version: version.into(), label: if label.is_empty() { version.into() } else { label.into() }, stable, recommended }
    }
}

/// A loader installed below `versions/` (written after its install).
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Installed {
    pub loader: String,
    pub minecraft: String,
    pub version: String,
    pub profile_id: String,
    #[serde(default)]
    pub installed_at: Option<String>,
}

/// What a loader install needs: the vanilla version (JSON and verified jar) and, for Forge/NeoForge, Java.
pub struct InstallRequest<'a> {
    pub minecraft_version: &'a str,
    pub loader_version: &'a str,
    pub vanilla: &'a VersionJson,
    pub vanilla_jar: &'a Path,
    pub java: Option<&'a Path>,
    pub repair: bool,
}

/// Version lists in memory: (time, list) per "loader@mc".
type ListCache = HashMap<String, (Instant, Vec<LoaderVersion>)>;
static LISTS: LazyLock<Mutex<ListCache>> = LazyLock::new(Default::default);

/// Version list of a loader for a Minecraft version, newest first.
pub async fn versions(dl: &Downloader, versions_dir: &Path, kind: Kind, mc: &str) -> GResult<Vec<LoaderVersion>> {
    let key = format!("{}@{mc}", kind.id());
    if let Some((t, list)) = LISTS.lock().unwrap_or_else(|e| e.into_inner()).get(&key) {
        if t.elapsed() < LIST_TTL {
            return Ok(list.clone());
        }
    }
    let cached = inside(&versions_dir.join(".loader-cache"), &format!("{}-{mc}.json", kind.id()))?;
    let fetched = match kind {
        Kind::Fabric => fabric::fabric_versions(dl, mc).await,
        Kind::Quilt => fabric::quilt_versions(dl, mc).await,
        Kind::Forge => forge::forge_versions(dl, mc).await,
        Kind::NeoForge => forge::neoforge_versions(dl, mc).await,
    };
    let list = match fetched {
        Ok(list) => {
            fsutil::write_atomically(&cached, serde_json::to_string_pretty(&list)?.as_bytes())?;
            list
        }
        Err(e) => {
            let Some(list) = std::fs::read_to_string(&cached).ok().and_then(|s| serde_json::from_str::<Vec<LoaderVersion>>(&s).ok()) else {
                return Err(e);
            };
            log::warn!("Loader list {key} offline from cache ({e})");
            list.into_iter().filter(|v| valid_version(&v.version)).collect()
        }
    };
    LISTS.lock().unwrap_or_else(|e| e.into_inner()).insert(key, (Instant::now(), list.clone()));
    Ok(list)
}

/// The recommended version (else the newest).
pub async fn recommended(dl: &Downloader, versions_dir: &Path, kind: Kind, mc: &str) -> GResult<Option<LoaderVersion>> {
    let list = versions(dl, versions_dir, kind, mc).await?;
    Ok(list.iter().find(|v| v.recommended).or(list.first()).cloned())
}

/// A newer recommended version than `current`, if there is one.
pub async fn update(dl: &Downloader, versions_dir: &Path, kind: Kind, mc: &str, current: &str) -> Option<LoaderVersion> {
    let list = versions(dl, versions_dir, kind, mc).await.ok()?;
    let rec = list.iter().position(|v| v.recommended).or(if list.is_empty() { None } else { Some(0) })?;
    if list[rec].version == current {
        return None;
    }
    // lists are newest first: only offer the recommendation if it is newer than the current version
    match list.iter().rposition(|v| v.version == current) {
        Some(cur) if rec >= cur => None,
        _ => Some(list[rec].clone()),
    }
}

/// Installed loaders (optionally of one loader / Minecraft version), newest install first.
pub fn installed(versions_dir: &Path, loader: Option<Kind>, mc: Option<&str>) -> Vec<Installed> {
    let mut out = Vec::new();
    let Ok(dirs) = std::fs::read_dir(versions_dir) else { return out };
    for d in dirs.flatten() {
        let marker = d.path().join(MARKER);
        let Ok(text) = std::fs::read_to_string(&marker) else { continue };
        match serde_json::from_str::<Installed>(&text) {
            Ok(i) if loader.is_none_or(|l| l.id() == i.loader) && mc.is_none_or(|m| m == i.minecraft) && d.file_name().to_string_lossy() == i.profile_id => out.push(i),
            Ok(_) => {}
            Err(e) => log::warn!("Unreadable loader marker {}: {e}", marker.display()),
        }
    }
    out.sort_by(|a, b| b.installed_at.cmp(&a.installed_at));
    out
}

fn record_installed(versions_dir: &Path, kind: Kind, mc: &str, version: &str) -> GResult<()> {
    let id = kind.profile_id(mc, version);
    let i = Installed { loader: kind.id().into(), minecraft: mc.into(), version: version.into(), profile_id: id.clone(), installed_at: Some(now_iso()) };
    fsutil::write_atomically(&inside(versions_dir, &format!("{id}/{MARKER}"))?, serde_json::to_string_pretty(&i)?.as_bytes())?;
    Ok(())
}

/// Removes an installed loader version (its folder below `versions/`; libraries stay, other versions may use them).
pub fn uninstall(versions_dir: &Path, kind: Kind, mc: &str, version: &str) -> GResult<()> {
    let dir = inside(versions_dir, &kind.profile_id(mc, version))?;
    if !dir.join(MARKER).is_file() {
        return Err(GameError::new("loader.error.not_installed", &[&format!("{} {version}", kind.display_name())]));
    }
    std::fs::remove_dir_all(&dir)?;
    log::info!("Removed loader {} {version} for {mc}", kind.id());
    Ok(())
}

/// Installs (or checks) a loader version and returns its launch profile (`inheritsFrom` = the Minecraft version).
pub async fn install(dl: &Downloader, libraries: &Path, versions_dir: &Path, kind: Kind, req: &InstallRequest<'_>, report: &Report) -> GResult<VersionJson> {
    if !valid_version(req.loader_version) {
        return Err(GameError::new("instances.error.loader_version", &[]));
    }
    let profile = match kind {
        Kind::Fabric | Kind::Quilt => fabric::profile(dl, versions_dir, kind, req.minecraft_version, req.loader_version, report).await?,
        Kind::Forge | Kind::NeoForge => forge::install(dl, libraries, versions_dir, kind, req, report).await?,
    };
    record_installed(versions_dir, kind, req.minecraft_version, req.loader_version)?;
    Ok(profile)
}

/// `2026-12-18T10:15:30Z`, as Java's `Instant.toString()` (without fractions).
pub fn now_iso() -> String {
    let secs = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
    let (days, rem) = (secs / 86_400, secs % 86_400);
    // civil date from days since 1970-01-01 (Howard Hinnant's algorithm)
    let z = days as i64 + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}Z", rem / 3600, rem % 3600 / 60, rem % 60)
}

/// Path inside `libraries/` of a Maven coordinate.
fn library_path(libraries: &Path, coord: &str) -> GResult<PathBuf> {
    inside(libraries, &super::mojang::Maven::parse(coord)?.path())
}

fn enc(s: &str) -> String {
    url::form_urlencoded::byte_serialize(s.as_bytes()).collect::<String>().replace('+', "%20")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn iso_time_has_java_format() {
        let s = now_iso();
        assert_eq!(s.len(), 20);
        assert!(s.ends_with('Z') && s.as_bytes()[10] == b'T');
    }

    #[test]
    fn profile_ids_match_java() {
        assert_eq!(Kind::Fabric.profile_id("1.21.1", "0.16.9"), "fabric-loader-0.16.9-1.21.1");
        assert_eq!(Kind::Forge.profile_id("1.8.9", "1.8.9-11.15.1.2318-1.8.9"), "forge-1.8.9-11.15.1.2318-1.8.9");
        assert!(valid_version("21.1.77") && !valid_version("../x") && !valid_version(""));
    }
}
