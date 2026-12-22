//! Newer releases of the catalog's Modrinth files (the resource packs), as the Java launcher's `UpdateChecker`. Nothing
//! is applied silently: after the player's yes the new entries (address, size and SHA-512 from Modrinth) go to
//! `config/profiles.override.json`, which the next launcher start reads and the next game start installs.

use std::path::Path;

use serde::Serialize;
use serde_json::{json, Map, Value};

use super::catalog::{Artifact, Catalog, Profile};
use super::error::GResult;
use crate::content::model::{Channel, ProjectVersion};
use crate::content::modrinth::Modrinth;

#[derive(Clone, Debug, Serialize)]
pub struct ComponentUpdate {
    name: String,
    from: String,
    to: String,
    #[serde(skip)]
    pub artifact: Artifact,
}

/// Looks for updates of the profile's files; one that cannot be checked is left out.
pub async fn check(modrinth: &Modrinth, catalog: &Catalog, profile: &Profile) -> Vec<ComponentUpdate> {
    let mut out = Vec::new();
    for a in catalog.packs(profile, &[]) {
        let Some(project) = a.modrinth_project_id.as_deref() else { continue };
        match modrinth.versions(project, &["minecraft".into()], std::slice::from_ref(&profile.minecraft_version)).await {
            Ok(list) => {
                if let Some(n) = latest(&list, &a).filter(|n| newer(&n.version, &a.version)) {
                    out.push(ComponentUpdate { name: a.name.clone(), from: a.version.clone(), to: n.version.clone(), artifact: n });
                }
            }
            Err(e) => log::warn!("Update check for {} failed: {e}", a.id),
        }
    }
    out
}

/// The newest release as an entry like `a`.
fn latest(list: &[ProjectVersion], a: &Artifact) -> Option<Artifact> {
    let v = list.iter().find(|v| v.channel == Channel::Release && v.files.iter().any(|f| f.primary))?;
    let f = v.files.iter().find(|f| f.primary)?;
    // pack names on Modrinth often contain spaces and brackets: keep the catalog's naming scheme
    let name: String =
        format!("{}-{}", a.key(), v.number).chars().map(|c| if c.is_ascii_alphanumeric() || "_.+-".contains(c) { c } else { '-' }).collect();
    let n = Artifact {
        version: v.number.clone(),
        file_name: format!("{name}.zip"),
        url: Some(f.url.clone()?),
        size: f.size.try_into().ok()?,
        sha512: Some(f.sha512.clone()?),
        ..a.clone()
    };
    n.valid().then_some(n)
}

/// "mc26.1.2-0.9.2-fabric", "0.6.8+26.1.2": the part that is the version.
fn semantic(v: &str) -> &str {
    let v = v.strip_prefix("mc").and_then(|r| r.split_once('-')).map_or(v, |(_, r)| r);
    let v = v.strip_suffix("-fabric").or_else(|| v.strip_suffix("-quilt")).unwrap_or(v);
    v.split_once('+').map_or(v, |(m, _)| m)
}

fn newer(candidate: &str, current: &str) -> bool {
    let (a, b) = (semantic(candidate), semantic(current));
    let numeric = |v: &str| v.split('-').next().is_some_and(|m| !m.is_empty() && m.split('.').all(|p| !p.is_empty() && p.chars().all(|c| c.is_ascii_digit())));
    if numeric(a) && numeric(b) {
        crate::updater::compare(a, b).is_gt()
    } else {
        candidate != current
    }
}

/// Adds the accepted updates to the override file; entries of other versions stay, an unreadable file is replaced.
pub fn write_override(file: &Path, accepted: &[ComponentUpdate]) -> GResult<()> {
    let old: Value = std::fs::read_to_string(file).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or(Value::Null);
    let mut entries: Vec<Value> = old["artifacts"].as_array().cloned().unwrap_or_default();
    for u in accepted {
        let a = &u.artifact;
        entries.retain(|e| e["id"].as_str() != Some(&a.id));
        let mut m: Map<String, Value> = match serde_json::to_value(a)? {
            Value::Object(m) => m,
            _ => Map::new(),
        };
        m.retain(|_, v| !v.is_null());
        entries.push(Value::Object(m));
    }
    crate::fsutil::write_atomically(file, serde_json::to_string_pretty(&json!({"schemaVersion": 1, "artifacts": entries}))?.as_bytes())?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn newer_versions() {
        assert!(newer("9.7", "9.6") && newer("r8", "r7") && newer("mc26.1.2-0.9.10-fabric", "mc26.1.2-0.9.2-fabric"));
        assert!(!newer("9.6", "9.6") && !newer("9.5", "9.6") && !newer("r7", "r7") && !newer("0.6.8+26.1.2", "0.6.8+26.1.1"));
    }

    #[test]
    fn an_accepted_update_is_read_back() {
        let d = tempfile::tempdir().unwrap();
        let file = d.path().join("profiles.override.json");
        std::fs::write(&file, r#"{"schemaVersion":1,"artifacts":[{"id":"sodium-1.21.8","source":"MODRINTH"}]}"#).unwrap();
        let plain = Catalog::load(None);
        let profile = plain.profile("26.1.2").unwrap().clone();
        let a = plain.packs(&profile, &[]).into_iter().find(|a| a.key() == "better-leaves").unwrap();
        let artifact = Artifact { version: "99".into(), file_name: "better-leaves-99.zip".into(), ..a.clone() };
        write_override(&file, &[ComponentUpdate { name: a.name.clone(), from: a.version.clone(), to: "99".into(), artifact }]).unwrap();
        let changed = Catalog::load(Some(&file));
        let b = changed.packs(&profile, &[]).into_iter().find(|a| a.key() == "better-leaves").unwrap();
        assert_eq!((b.version.as_str(), b.file_name.as_str(), &b.replaces), ("99", "better-leaves-99.zip", &a.replaces));
        assert!(std::fs::read_to_string(&file).unwrap().contains("sodium-1.21.8"));
        // files from elsewhere are refused
        let bad = std::fs::read_to_string(&file).unwrap().replace("https://cdn.modrinth.com/", "https://example.org/");
        std::fs::write(&file, bad).unwrap();
        assert_ne!(Catalog::load(Some(&file)).packs(&profile, &[]).into_iter().find(|a| a.key() == "better-leaves").unwrap().version, "99");
    }
}
