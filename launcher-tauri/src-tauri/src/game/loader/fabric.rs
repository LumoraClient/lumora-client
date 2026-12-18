//! Fabric Loader (meta.fabricmc.net; before 1.14 Legacy Fabric's meta) and Quilt Loader (meta.quiltmc.org). Their
//! launch profiles only list Maven libraries, which the game preparation downloads and verifies like every other one.

use std::collections::HashSet;
use std::path::Path;

use serde_json::Value;

use super::super::download::Downloader;
use super::super::error::{bail, GResult, GameError};
use super::super::install::Report;
use super::super::mojang::{inside, VersionJson};
use super::{enc, maven, valid_version, Kind, LoaderVersion};
use crate::fsutil;
use crate::i18n::t;

pub const FABRIC_META: &str = "https://meta.fabricmc.net/v2";
pub const LEGACY_FABRIC_META: &str = "https://meta.legacyfabric.net/v2";
pub const QUILT_META: &str = "https://meta.quiltmc.org/v3";

/// Minecraft versions before 1.14 are served by Legacy Fabric (and not by Quilt).
pub fn legacy(mc: &str) -> bool {
    let Some(rest) = mc.strip_prefix("1.") else { return false };
    rest.split('.').next().and_then(|m| m.parse::<u32>().ok()).is_some_and(|m| m < 14)
}

pub async fn fabric_versions(dl: &Downloader, mc: &str) -> GResult<Vec<LoaderVersion>> {
    let base = if legacy(mc) { LEGACY_FABRIC_META } else { FABRIC_META };
    parse(&dl.fetch_string(&format!("{base}/versions/loader/{}", enc(mc))).await?)
}

pub async fn quilt_versions(dl: &Downloader, mc: &str) -> GResult<Vec<LoaderVersion>> {
    if legacy(mc) {
        return Ok(Vec::new());
    }
    match dl.fetch_string(&format!("{QUILT_META}/versions/loader/{}", enc(mc))).await {
        Ok(body) => parse(&body),
        // Minecraft version unknown to Quilt
        Err(e) if e.args.iter().any(|a| a.contains("HTTP 404")) => Ok(Vec::new()),
        Err(e) => Err(e),
    }
}

/// Fabric and Quilt meta: an array of {"loader": {"version", "stable"}}; the newest stable one is recommended. Quilt's
/// list is not ordered, so it is sorted newest first before the recommended one is picked.
pub fn parse(body: &str) -> GResult<Vec<LoaderVersion>> {
    let root: Value = serde_json::from_str(body)?;
    let Some(entries) = root.as_array() else { bail!("unexpected loader list") };
    let mut versions = Vec::new();
    let mut stable_of = std::collections::HashMap::new();
    let mut seen = HashSet::new();
    for e in entries {
        let Some(l) = e.get("loader") else { continue };
        let Some(v) = l.get("version").and_then(Value::as_str) else { continue };
        if !valid_version(v) || !seen.insert(v.to_string()) {
            continue;
        }
        let stable = l.get("stable").and_then(Value::as_bool).unwrap_or_else(|| !maven::is_pre_release(v));
        versions.push(v.to_string());
        stable_of.insert(v.to_string(), stable);
    }
    maven::sort_newest_first(&mut versions);
    let mut taken = false;
    Ok(versions
        .into_iter()
        .map(|v| {
            let stable = stable_of[&v];
            let recommended = stable && !taken;
            taken |= recommended;
            LoaderVersion::new(&v, &v, stable, recommended)
        })
        .collect())
}

/// The launch profile of a Fabric or Quilt version, cached as `versions/<id>/<id>.json` (offline the cached copy).
pub async fn profile(dl: &Downloader, versions_dir: &Path, kind: Kind, mc: &str, version: &str, report: &Report) -> GResult<VersionJson> {
    let (base, name) = match kind {
        Kind::Quilt => (QUILT_META, format!("Quilt Loader {version}")),
        _ if legacy(mc) => (LEGACY_FABRIC_META, format!("Legacy Fabric Loader {version}")),
        _ => (FABRIC_META, format!("Fabric Loader {version}")),
    };
    report(Some(t("loader.stage.load", &[&format!("{} {version}", kind.display_name()), mc])), -1.0, String::new());
    let id = kind.profile_id(mc, version);
    let cached = inside(versions_dir, &format!("{id}/{id}.json"))?;
    let online = async {
        let body = dl.fetch_string(&format!("{base}/versions/loader/{}/{}/profile/json", enc(mc), enc(version))).await?;
        let parsed: VersionJson = serde_json::from_str(&body)?;
        if parsed.main_class.is_none() || parsed.inherits_from.as_deref() != Some(mc) {
            bail!("Unexpected {} profile for {mc}/{version}", kind.display_name());
        }
        fsutil::write_atomically(&cached, body.as_bytes())?;
        Ok::<(), GameError>(())
    }
    .await;
    if let Err(e) = online {
        if !cached.is_file() {
            return Err(GameError::new("loader.error.profile", &[&name, &mc, &e]));
        }
        log::warn!("Using cached {} profile ({e})", kind.display_name());
    }
    Ok(serde_json::from_str(&std::fs::read_to_string(&cached)?)?)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn legacy_split_and_list() {
        assert!(legacy("1.8.9") && legacy("1.12.2") && !legacy("1.14") && !legacy("1.21.11") && !legacy("26.1"));
        let list = parse(r#"[{"loader":{"version":"0.16.9","stable":true}},{"loader":{"version":"0.17.0-beta.1","stable":false}},
                            {"loader":{"version":"0.16.10","stable":true}},{"loader":{"version":"0.16.10","stable":true}}]"#).unwrap();
        let v: Vec<_> = list.iter().map(|l| (l.version.as_str(), l.recommended)).collect();
        assert_eq!(v, [("0.17.0-beta.1", false), ("0.16.10", true), ("0.16.9", false)]);
    }
}
