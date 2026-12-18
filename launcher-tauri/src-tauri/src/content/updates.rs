//! Newer versions of what is installed in one game folder, for the instance's loader and Minecraft version (Java
//! `ContentUpdates`): Modrinth files by their SHA-1 (one request for all), CurseForge files by their recorded origin.
//! Pinned and switched-off files are left out. Applying an update goes through the installer, which backs up the
//! replaced file and rolls back on failure.

use std::collections::HashMap;
use std::path::Path;

use serde::Serialize;

use super::compat;
use super::installed::{self, Item};
use super::json::{format_time, now_ms};
use super::manifest::{Entry, Manifest};
use super::model::*;
use super::repository::Repository;
use super::resolver::best;
use super::io_err;
use crate::game::error::GResult;
use crate::game::instances::Kind;

/// One available update.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Update {
    pub key: String,
    pub title: String,
    #[serde(rename = "type")]
    pub project_type: ProjectType,
    pub platform: Platform,
    /// The installed version text (may be unknown).
    pub current: Option<String>,
    pub latest: ProjectVersion,
}

/// A content type, its updatable files and their SHA-1 (with the file's index) for Modrinth.
type Scanned = (ProjectType, Vec<Item>, Vec<(String, usize)>);

/// Loader names the platforms use for a content type in this instance.
fn loaders(t: ProjectType, kind: Kind, mc: &str) -> Vec<String> {
    match t {
        ProjectType::Mod => compat::mod_loaders(kind, mc),
        ProjectType::Shader => vec!["iris".into(), "optifine".into(), "vanilla".into()],
        ProjectType::Resourcepack => vec!["minecraft".into()],
        _ => Vec::new(),
    }
}

pub async fn check(repo: &Repository, kind: Kind, mc: &str, game_dir: &Path) -> Vec<Update> {
    let dir = game_dir.to_path_buf();
    let types: Vec<ProjectType> = [ProjectType::Mod, ProjectType::Resourcepack, ProjectType::Shader].into_iter().filter(|t| compat::supports(kind, *t)).collect();
    let scanned: Vec<Scanned> = {
        let types = types.clone();
        tokio::task::spawn_blocking(move || {
            let manifest = Manifest::load(&dir);
            types
                .into_iter()
                .map(|t| {
                    let items: Vec<Item> = installed::scan(&dir, t, Some(&manifest))
                        .into_iter()
                        .filter(|i| i.enabled && !i.origin.as_ref().is_some_and(|o| o.pinned))
                        .collect();
                    // Modrinth or unknown origin: identified by SHA-1
                    let hashes = items
                        .iter()
                        .enumerate()
                        .filter(|(_, i)| i.origin.as_ref().and_then(|o| o.platform.as_deref()).is_none_or(|p| p == "modrinth"))
                        .filter_map(|(n, i)| {
                            let h = i.origin.as_ref().and_then(|o| o.sha1.clone()).or_else(|| installed::sha1(&i.file).ok())?;
                            Some((h.to_ascii_lowercase(), n))
                        })
                        .collect();
                    (t, items, hashes)
                })
                .collect()
        })
        .await
        .unwrap_or_default()
    };
    let mut out = Vec::new();
    for (t, items, hashes) in scanned {
        let ls = loaders(t, kind, mc);
        // Modrinth
        if !hashes.is_empty() {
            let by_hash: HashMap<String, usize> = hashes.iter().cloned().collect();
            let list: Vec<String> = hashes.into_iter().map(|(h, _)| h).collect();
            match repo.modrinth.latest_by_hash(&list, &ls, &[mc.to_string()]).await {
                Ok(latest) => {
                    for (hash, v) in latest {
                        let Some(item) = by_hash.get(&hash).map(|n| &items[*n]) else { continue };
                        if v.files.iter().any(|f| f.sha1.as_deref().is_some_and(|s| s.eq_ignore_ascii_case(&hash))) {
                            continue; // the installed file is part of the newest version
                        }
                        out.push(update(item, Platform::Modrinth, v));
                    }
                }
                Err(e) => log::warn!("Modrinth update check failed: {e}"),
            }
        }
        // CurseForge (needs the player's key)
        if repo.curseforge.available() {
            for item in &items {
                let Some(o) = item.origin.as_ref().filter(|o| o.platform.as_deref() == Some("curseforge")) else { continue };
                let Some(pid) = &o.project_id else { continue };
                match repo.curseforge.versions(pid, &ls, &[mc.to_string()]).await {
                    Ok(list) => {
                        if let Some(b) = best(&list) {
                            if Some(&b.id) != o.version_id.as_ref() {
                                out.push(update(item, Platform::Curseforge, b.clone()));
                            }
                        }
                    }
                    Err(e) => log::warn!("CurseForge update check for {} failed: {e}", item.file_name),
                }
            }
        }
    }
    out
}

fn update(item: &Item, platform: Platform, latest: ProjectVersion) -> Update {
    Update { key: item.key.clone(), title: item.display_name(), project_type: item.project_type, platform, current: item.version(), latest }
}

/// Pins or unpins a file (no update offers while pinned); files without an entry get one.
pub fn set_pinned(game_dir: &Path, item: &Item, pinned: bool) -> GResult<()> {
    let mut m = Manifest::load(game_dir);
    let mut e = m.get(&item.key).cloned().unwrap_or_else(|| Entry { title: Some(item.display_name()), installed: Some(format_time(now_ms())), ..Default::default() });
    if e.sha1.is_none() {
        e.sha1 = Some(installed::sha1(&item.file).map_err(io_err)?);
    }
    e.pinned = pinned;
    m.put(&item.key, e).map_err(io_err)?;
    m.save().map_err(io_err)
}
