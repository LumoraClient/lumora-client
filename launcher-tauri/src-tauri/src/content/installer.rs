//! Installs platform content into one game folder in two steps the interface shows in between (Java
//! `ContentInstaller`):
//! 1. [`plan`]: compatibility check, dependency tree, what gets installed or replaced, size. Nothing is written.
//! 2. [`execute`]: download into a staging folder with the platform's hash (Modrinth SHA-512, CurseForge SHA-1), back
//!    up files that get replaced, move the new files into place, verify them again and record their origin. Any
//!    failure (or a cancel) rolls back: new files are removed, backups go back, the staging folder is deleted.
//!
//! Installing a project that is already there replaces it (an update or reinstall), never adds a second copy.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};

use serde::Serialize;

use super::compat::{self, msg, Issue, Severity};
use super::installed;
use super::json::{format_time, now_ms};
use super::manifest::{Entry, Manifest, DISABLED};
use super::model::*;
use super::repository::Repository;
use super::resolver::{Installed, Node, Resolver};
use super::io_err;
use crate::game::download::{Downloader, ProgressFn, Task, Verify};
use crate::game::error::{GResult, GameError};
use crate::game::hashing::{self, Expected};
use crate::game::instances::Kind;

const STAGING: &str = ".lumora/staging";
pub const BACKUPS: &str = ".lumora/backups";
const KEEP_BACKUPS: usize = 10;

/// The instance to install into (for data packs the world folder is the game folder).
#[derive(Clone, Debug)]
pub struct Target {
    pub kind: Kind,
    pub mc: String,
    pub game_dir: PathBuf,
}

/// One file to put into the game folder.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Step {
    pub project_id: String,
    pub title: String,
    #[serde(skip)]
    pub icon_url: Option<String>,
    #[serde(skip)]
    pub version: ProjectVersion,
    #[serde(skip)]
    pub file: ProjectFile,
    #[serde(rename = "type")]
    pub project_type: ProjectType,
    pub key: String,
    pub replaces_key: Option<String>,
    #[serde(skip)]
    pub required_by: Vec<String>,
    pub size: i64,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Plan {
    pub tree: Node,
    pub issues: Vec<Issue>,
    pub steps: Vec<Step>,
    pub download_bytes: i64,
    pub blocked: bool,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Outcome {
    pub installed: Vec<String>,
    pub replaced: Vec<String>,
}

/// What is installed: manifest entries of this platform and, for files the launcher did not install, the platform's
/// own recognition (SHA-1 or fingerprint), so a Fabric API dropped in by hand counts as installed.
pub async fn installed(repo: &Repository, platform: Platform, game_dir: &Path) -> Installed {
    let dir = game_dir.to_path_buf();
    let (items, unknown) = tokio::task::spawn_blocking(move || {
        let manifest = Manifest::load(&dir);
        let mut items = Vec::new();
        for t in [ProjectType::Mod, ProjectType::Resourcepack, ProjectType::Shader] {
            items.extend(installed::scan(&dir, t, Some(&manifest)));
        }
        let unknown: Vec<(PathBuf, String)> = items
            .iter()
            .filter(|i| !i.origin.as_ref().is_some_and(|o| o.project_id.is_some() && o.platform.as_deref() == Some(platform.id())))
            .map(|i| (i.file.clone(), i.key.clone()))
            .collect();
        (items, unknown)
    })
    .await
    .unwrap_or_default();
    let mut out = Installed::default();
    for i in &items {
        if let Some(m) = &i.meta {
            out.mod_ids.extend(m.ids.iter().cloned());
        }
        if let Some(o) = &i.origin {
            if let (Some(p), Some(id)) = (&o.platform, &o.project_id) {
                if p == platform.id() {
                    out.project_to_key.insert(id.clone(), i.key.clone());
                }
            }
        }
    }
    let files: Vec<PathBuf> = unknown.iter().map(|(f, _)| f.clone()).collect();
    match repo.identify(platform, &files).await {
        Ok(known) => {
            for (f, v) in known {
                if let Some((_, key)) = unknown.iter().find(|(p, _)| *p == f) {
                    out.project_to_key.entry(v.project_id.clone()).or_insert_with(|| key.clone());
                    out.versions.insert(v.project_id.clone(), v);
                }
            }
        }
        Err(e) => log::warn!("Installed files could not be identified: {e}"),
    }
    out
}

/// Plans installing `version` of `project` as `t`, with the optional dependencies the player ticked.
pub async fn plan(
    repo: &Repository,
    platform: Platform,
    target: &Target,
    project: Option<&ProjectSummary>,
    t: ProjectType,
    version: &ProjectVersion,
    chosen_optional: &HashSet<String>,
) -> GResult<Plan> {
    let have = installed(repo, platform, &target.game_dir).await;
    let mut resolver = Resolver::new(repo, platform, target.kind, &target.mc);
    let r = resolver.resolve(project, t, version, &have, chosen_optional).await?;
    let mut issues = r.issues;
    let mut steps = Vec::new();
    let mut keys = HashSet::new();
    let mut bytes = 0i64;
    let mut parents: HashMap<String, Vec<String>> = HashMap::new();
    collect_parents(&r.root, &mut parents);
    for (index, n) in r.install.iter().enumerate() {
        let step_type = if index == 0 { t } else { ProjectType::Mod };
        let Some(file) = n.version.primary_file().cloned() else { continue };
        if file.url.is_none() {
            // the author does not allow downloads through other apps (CurseForge): never fetched another way
            issues.push(Issue::new(Severity::Block, "no_download", msg("content.error.no_download", &[&n.title]), Some(msg("content.error.no_download.hint", &[]))));
            continue;
        }
        let Some(name) = safe_file_name(&file.file_name, step_type) else {
            issues.push(Issue::new(Severity::Block, "file_type", msg("content.error.file_type", &[&file.file_name]), None));
            continue;
        };
        let Some(folder) = step_type.folder() else { continue };
        let key = format!("{folder}/{name}");
        if !keys.insert(key.clone()) {
            continue;
        }
        let mut replaces = have.project_to_key.get(&n.project_id).cloned();
        let existing = target.game_dir.join(&key);
        if replaces.is_none() && (existing.exists() || target.game_dir.join(format!("{key}{DISABLED}")).exists()) {
            // a file with that name from somewhere else: it is backed up and replaced
            issues.push(Issue::new(Severity::Warn, "replace_file", msg("content.replace_file", &[&name]), Some(msg("content.replace_file.hint", &[]))));
            replaces = Some(key.clone());
        }
        if replaces.as_deref() == Some(key.as_str()) && existing.is_file() {
            if let Some(exp) = expected(&file) {
                if hashing::matches(&existing, &exp) {
                    continue; // exactly this file is already there
                }
            }
        }
        bytes += file.size.max(0);
        steps.push(Step {
            project_id: n.project_id.clone(),
            title: n.title.clone(),
            icon_url: n.icon_url.clone(),
            version: n.version.clone(),
            size: file.size.max(0),
            file,
            project_type: step_type,
            key,
            replaces_key: replaces,
            required_by: parents.get(&n.project_id).cloned().unwrap_or_default(),
        });
    }
    if steps.is_empty() && !compat::blocked(&issues) {
        issues.push(Issue::new(Severity::Warn, "up_to_date", msg("content.already_installed", &[&r.root.title]), None));
    }
    let blocked = compat::blocked(&issues);
    Ok(Plan { tree: r.root, issues, steps, download_bytes: bytes, blocked })
}

fn collect_parents(node: &Node, into: &mut HashMap<String, Vec<String>>) {
    for c in &node.children {
        into.entry(c.project_id.clone()).or_default().push(node.project_id.clone());
        collect_parents(c, into);
    }
}

/// The file name as it will be stored: only safe characters and the extension the type expects; None if wrong.
pub fn safe_file_name(name: &str, t: ProjectType) -> Option<String> {
    let safe: String = name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || "_.+-[]() ".contains(c) { c } else { '_' })
        .collect::<String>()
        .trim()
        .to_string();
    let lower = safe.to_lowercase();
    let ok = if t == ProjectType::Mod { lower.ends_with(".jar") } else { lower.ends_with(".zip") };
    (ok && !safe.starts_with('.') && safe.chars().count() <= 200).then_some(safe)
}

/// The strongest hash the platform published for a file.
pub fn expected(f: &ProjectFile) -> Option<Expected> {
    match (&f.sha512, &f.sha1) {
        (Some(h), _) => Expected::sha512(h).ok(),
        (None, Some(h)) => Expected::sha1(h).ok(),
        _ => None,
    }
}

fn stamp() -> String {
    let ms = now_ms();
    // 2026-12-18T10:20:30Z → 20261218-102030-123
    let t = format_time(ms).replace(['-', ':'], "");
    format!("{}-{}-{:03}", &t[0..8], &t[9..15], ms.rem_euclid(1000))
}

/// Carries out a plan. The downloader's cancel token cancels (with rollback).
pub async fn execute(plan: &Plan, target: &Target, platform: Platform, downloader: &Downloader, progress: Option<ProgressFn>) -> GResult<Outcome> {
    if plan.blocked {
        return Err(GameError::new("content.error.blocked", &[]));
    }
    let game = target.game_dir.clone();
    let st = stamp();
    let staging = crate::fsutil::resolve_relative(&game, &format!("{STAGING}/{st}")).map_err(io_err)?;
    let backup = crate::fsutil::resolve_relative(&game, &format!("{BACKUPS}/{st}")).map_err(io_err)?;
    let mut tasks = Vec::new();
    for s in &plan.steps {
        let exp = expected(&s.file).ok_or_else(|| GameError::new("content.error.verify", &[&s.file.file_name]))?;
        let url = s.file.url.clone().ok_or_else(|| GameError::new("content.error.no_download", &[&s.title]))?;
        tasks.push(Task { url, target: crate::fsutil::resolve_relative(&staging, &s.key).map_err(io_err)?, expected: exp, size: s.file.size.max(0) as u64 });
    }
    let mut placed: Vec<PathBuf> = Vec::new();
    let mut backed_up: Vec<(PathBuf, PathBuf)> = Vec::new();
    let result: GResult<Outcome> = async {
        downloader.download_all(tasks, Verify::Full, progress).await.map_err(|e| {
            if e.key == "install.cancelled" {
                GameError::new("content.cancelled", &[])
            } else {
                GameError::plain(e.args.last().cloned().unwrap_or_default())
            }
        })?;
        let (mut installed_keys, mut replaced_keys) = (Vec::new(), Vec::new());
        for s in &plan.steps {
            if let Some(old_key) = &s.replaces_key {
                for variant in [old_key.clone(), format!("{old_key}{DISABLED}")] {
                    let old = crate::fsutil::resolve_relative(&game, &variant).map_err(io_err)?;
                    if old.is_file() {
                        let to = crate::fsutil::resolve_relative(&backup, &variant).map_err(io_err)?;
                        std::fs::create_dir_all(to.parent().unwrap()).map_err(io_err)?;
                        std::fs::rename(&old, &to).map_err(io_err)?;
                        backed_up.push((to, old));
                    }
                }
                replaced_keys.push(old_key.clone());
            }
            let dest = crate::fsutil::resolve_relative(&game, &s.key).map_err(io_err)?;
            std::fs::create_dir_all(dest.parent().unwrap()).map_err(io_err)?;
            std::fs::rename(crate::fsutil::resolve_relative(&staging, &s.key).map_err(io_err)?, &dest).map_err(io_err)?;
            placed.push(dest);
            installed_keys.push(s.key.clone());
        }
        // validation: what lies in the folder now is exactly what the platform published
        for s in &plan.steps {
            let ok = expected(&s.file).is_some_and(|e| hashing::matches(&game.join(&s.key), &e));
            if !ok {
                return Err(GameError::new("content.error.verify", &[&s.file.file_name]));
            }
        }
        let mut manifest = Manifest::load(&game);
        for s in &plan.steps {
            if let Some(old) = &s.replaces_key {
                manifest.remove(old);
            }
            let entry = Entry {
                platform: Some(platform.id().into()),
                project_id: Some(s.version.project_id.clone()),
                version_id: Some(s.version.id.clone()),
                version_number: Some(s.version.number.clone()),
                title: Some(s.title.clone()),
                icon_url: s.icon_url.clone(),
                sha1: s.file.sha1.clone(),
                sha512: s.file.sha512.clone(),
                url: s.file.url.clone(),
                pinned: false,
                required_by: s.required_by.clone(),
                installed: Some(format_time(now_ms())),
                extra: Default::default(),
            };
            manifest.put(&s.key, entry).map_err(io_err)?;
        }
        manifest.prune(&game);
        manifest.save().map_err(io_err)?;
        log::info!("Installed {installed_keys:?} into {}{}", game.display(), if replaced_keys.is_empty() { String::new() } else { format!(", replaced {replaced_keys:?}") });
        Ok(Outcome { installed: installed_keys, replaced: replaced_keys })
    }
    .await;
    if let Err(e) = &result {
        rollback(&placed, &backed_up);
        log::warn!("Installation rolled back: {e}");
    }
    let _ = std::fs::remove_dir_all(&staging);
    let _ = std::fs::remove_dir(game.join(STAGING)); // only when empty
    prune_backups(&game.join(BACKUPS));
    result
}

fn rollback(placed: &[PathBuf], backed_up: &[(PathBuf, PathBuf)]) {
    for p in placed {
        if let Err(e) = std::fs::remove_file(p) {
            if e.kind() != std::io::ErrorKind::NotFound {
                log::warn!("Rollback could not remove {}: {e}", p.display());
            }
        }
    }
    for (from, to) in backed_up {
        if let Err(e) = std::fs::rename(from, to) {
            log::warn!("Rollback could not restore {}: {e}", to.display());
        }
    }
}

/// Keeps the newest backup folders.
fn prune_backups(backups: &Path) {
    let Ok(read) = std::fs::read_dir(backups) else { return };
    let mut all: Vec<PathBuf> = read.flatten().filter(|e| e.file_type().is_ok_and(|t| t.is_dir())).map(|e| e.path()).collect();
    all.sort();
    all.reverse();
    for old in all.iter().skip(KEEP_BACKUPS) {
        if let Err(e) = std::fs::remove_dir_all(old) {
            log::warn!("Could not prune backup {}: {e}", old.display());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::content::curseforge::CurseForge;
    use crate::content::modrinth::Modrinth;
    use crate::game::loader;
    use serde_json::json;
    use wiremock::matchers::{method, path};
    use wiremock::{Mock, MockServer, ResponseTemplate};

    fn sha512(data: &[u8]) -> String {
        hashing::bytes(data, hashing::Algo::Sha512)
    }

    fn version(server: &str, project: &str, id: &str, file: &str, data: &[u8], deps: Value) -> Value {
        json!({"id": id, "project_id": project, "version_number": id, "version_type": "release", "date_published": "2024-01-01T00:00:00Z",
               "game_versions": ["1.21.1"], "loaders": ["fabric"], "dependencies": deps,
               "files": [{"url": format!("{server}/files/{file}"), "filename": file, "size": data.len(), "primary": true,
                          "hashes": {"sha512": sha512(data), "sha1": hashing::bytes(data, hashing::Algo::Sha1)}}]})
    }
    use serde_json::Value;

    async fn repo(server: &MockServer) -> Repository {
        Repository { modrinth: Modrinth::for_tests(&server.uri()), curseforge: CurseForge::new(reqwest::Client::new(), Default::default()) }
    }

    #[tokio::test]
    async fn plans_with_dependencies_installs_verifies_and_replaces() {
        let server = MockServer::start().await;
        let uri = server.uri();
        let (mod_a, lib) = (b"mod a bytes".to_vec(), b"library bytes".to_vec());
        Mock::given(method("GET")).and(path("/project/LIB/version")).respond_with(ResponseTemplate::new(200).set_body_json(json!([version(&uri, "LIB", "l1", "lib.jar", &lib, json!([]))]))).mount(&server).await;
        Mock::given(method("GET")).and(path("/projects")).respond_with(ResponseTemplate::new(200).set_body_json(json!([{"id": "LIB", "slug": "lib", "title": "Library"}]))).mount(&server).await;
        Mock::given(method("POST")).and(path("/version_files")).respond_with(ResponseTemplate::new(200).set_body_json(json!({}))).mount(&server).await;
        Mock::given(method("GET")).and(path("/files/a.jar")).respond_with(ResponseTemplate::new(200).set_body_bytes(mod_a.clone())).mount(&server).await;
        Mock::given(method("GET")).and(path("/files/lib.jar")).respond_with(ResponseTemplate::new(200).set_body_bytes(lib.clone())).mount(&server).await;
        let repo = repo(&server).await;
        let dir = tempfile::tempdir().unwrap();
        std::fs::create_dir_all(dir.path().join("mods")).unwrap();
        std::fs::write(dir.path().join("mods/a.jar"), b"someone else's file").unwrap();
        let target = Target { kind: Kind::Loader(loader::Kind::Fabric), mc: "1.21.1".into(), game_dir: dir.path().to_path_buf() };
        let v: ProjectVersion =
            crate::content::modrinth::parse_version(&version(&uri, "A", "a1", "a.jar", &mod_a, json!([{"project_id": "LIB", "dependency_type": "required"}, {"project_id": "OPT", "dependency_type": "optional"}]))).unwrap();
        let p = plan(&repo, Platform::Modrinth, &target, None, ProjectType::Mod, &v, &HashSet::new()).await.unwrap();
        assert!(!p.blocked, "{:?}", p.issues);
        assert_eq!(p.steps.iter().map(|s| s.key.as_str()).collect::<Vec<_>>(), vec!["mods/a.jar", "mods/lib.jar"]);
        assert_eq!(p.steps[0].replaces_key.as_deref(), Some("mods/a.jar"), "a foreign file of that name is replaced");
        assert!(p.issues.iter().any(|i| i.code == "replace_file"));
        assert_eq!(p.tree.children.iter().map(|c| (c.title.as_str(), c.status)).collect::<Vec<_>>(), vec![("Library", super::super::resolver::Status::New), ("OPT", super::super::resolver::Status::Optional)]);
        let dl = Downloader::for_tests();
        let out = execute(&p, &target, Platform::Modrinth, &dl, None).await.unwrap();
        assert_eq!(out.installed.len(), 2);
        assert_eq!(std::fs::read(dir.path().join("mods/a.jar")).unwrap(), mod_a);
        let backups: Vec<_> = std::fs::read_dir(dir.path().join(BACKUPS)).unwrap().collect();
        assert_eq!(backups.len(), 1, "the replaced file was backed up");
        assert!(!dir.path().join(STAGING).exists());
        let m = Manifest::load(dir.path());
        assert_eq!(m.get("mods/lib.jar").unwrap().required_by, vec!["A"]);
        assert!(m.get("mods/a.jar").unwrap().explicit());
        // a second plan finds everything in place
        let again = plan(&repo, Platform::Modrinth, &target, None, ProjectType::Mod, &v, &HashSet::new()).await.unwrap();
        assert!(again.steps.is_empty() && again.issues.iter().any(|i| i.code == "up_to_date"));
    }

    #[tokio::test]
    async fn a_bad_download_rolls_back() {
        let server = MockServer::start().await;
        let uri = server.uri();
        Mock::given(method("POST")).and(path("/version_files")).respond_with(ResponseTemplate::new(200).set_body_json(json!({}))).mount(&server).await;
        Mock::given(method("GET")).and(path("/files/a.jar")).respond_with(ResponseTemplate::new(200).set_body_bytes(b"tampered".to_vec())).mount(&server).await;
        let repo = repo(&server).await;
        let dir = tempfile::tempdir().unwrap();
        std::fs::create_dir_all(dir.path().join("mods")).unwrap();
        std::fs::write(dir.path().join("mods/a.jar"), b"old").unwrap();
        let target = Target { kind: Kind::Loader(loader::Kind::Fabric), mc: "1.21.1".into(), game_dir: dir.path().to_path_buf() };
        let v = crate::content::modrinth::parse_version(&version(&uri, "A", "a1", "a.jar", b"genuine", json!([]))).unwrap();
        let p = plan(&repo, Platform::Modrinth, &target, None, ProjectType::Mod, &v, &HashSet::new()).await.unwrap();
        assert!(execute(&p, &target, Platform::Modrinth, &Downloader::for_tests(), None).await.is_err());
        assert_eq!(std::fs::read(dir.path().join("mods/a.jar")).unwrap(), b"old", "nothing changed");
    }

    #[test]
    fn file_names_are_made_safe() {
        assert_eq!(safe_file_name("so<d>ium 1.0.jar", ProjectType::Mod).as_deref(), Some("so_d_ium 1.0.jar"));
        assert_eq!(safe_file_name("x.zip", ProjectType::Mod), None);
        assert_eq!(safe_file_name(".hidden.jar", ProjectType::Mod), None);
        assert_eq!(safe_file_name("../../x.zip", ProjectType::Resourcepack).as_deref(), None, "starts with a dot: refused");
        assert!(stamp().len() == 19);
    }
}
