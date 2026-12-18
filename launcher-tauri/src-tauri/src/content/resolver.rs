//! What an installation needs, as a tree the player can read ("Mod A → Fabric API, Library B, optional C"), port of
//! the Java `DependencyResolver`:
//! - required dependencies are looked up for the instance's loader and Minecraft version (the exact version the mod
//!   names if it fits, else the newest compatible release) and resolved recursively;
//! - projects already in the instance (by manifest or by the platform's file lookup) are not installed again;
//! - optional dependencies are listed but only installed when the player ticks them;
//! - incompatibilities with installed projects, in both directions, are conflicts;
//! - shader packs get Iris (Oculus on Forge) when the instance has no shader mod yet.

use std::collections::{HashMap, HashSet};
use std::future::Future;
use std::pin::Pin;

use serde::Serialize;

use super::compat::{self, msg, Issue, Msg, Severity};
use super::model::*;
use super::repository::Repository;
use crate::game::error::GResult;
use crate::game::instances::Kind;
use crate::game::loader;

pub const MAX_DEPTH: usize = 8;
/// Modrinth slugs of the shader mods offered with shader packs (the API takes slugs wherever it takes ids).
pub const IRIS: &str = "iris";
pub const OCULUS: &str = "oculus";

#[derive(Clone, Copy, Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum Status {
    New,
    Update,
    Installed,
    Optional,
    Missing,
    Conflict,
}

/// One project in the tree.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Node {
    pub project_id: String,
    pub title: String,
    pub icon_url: Option<String>,
    pub version_number: Option<String>,
    /// How the parent needs it (None for the root).
    pub relation: Option<DependencyKind>,
    pub status: Status,
    pub reason: Option<Msg>,
    pub children: Vec<Node>,
}

/// What is installed in the instance: project id → manifest key, versions the platform recognised, mod ids.
#[derive(Clone, Debug, Default)]
pub struct Installed {
    pub project_to_key: HashMap<String, String>,
    pub versions: HashMap<String, ProjectVersion>,
    pub mod_ids: HashSet<String>,
}

/// A project to download, in install order (the chosen project first).
#[derive(Clone, Debug)]
pub struct ToInstall {
    pub project_id: String,
    pub title: String,
    pub icon_url: Option<String>,
    pub version: ProjectVersion,
}

pub struct Resolution {
    pub root: Node,
    pub install: Vec<ToInstall>,
    pub issues: Vec<Issue>,
}

pub struct Resolver<'a> {
    repo: &'a Repository,
    platform: Platform,
    kind: Kind,
    mc: String,
    titles: HashMap<String, ProjectSummary>,
}

/// Newest release, else the newest beta, else the newest alpha (lists are newest first).
pub fn best(versions: &[ProjectVersion]) -> Option<&ProjectVersion> {
    Channel::ALL.iter().find_map(|c| versions.iter().find(|v| v.channel == *c))
}

struct Walk<'w> {
    installed: &'w Installed,
    chosen_optional: &'w HashSet<String>,
    seen: HashSet<String>,
    install: Vec<ToInstall>,
    issues: Vec<Issue>,
}

impl<'a> Resolver<'a> {
    pub fn new(repo: &'a Repository, platform: Platform, kind: Kind, mc: &str) -> Self {
        Self { repo, platform, kind, mc: mc.to_string(), titles: HashMap::new() }
    }

    pub async fn resolve(
        &mut self,
        project: Option<&ProjectSummary>,
        t: ProjectType,
        version: &ProjectVersion,
        installed: &Installed,
        chosen_optional: &HashSet<String>,
    ) -> GResult<Resolution> {
        let mut w = Walk { installed, chosen_optional, seen: HashSet::from([version.project_id.clone()]), install: Vec::new(), issues: Vec::new() };
        if let Some(p) = project {
            self.titles.insert(p.id.clone(), p.clone());
        }
        let has_shader_mod = installed.mod_ids.iter().any(|m| compat::SHADER_MODS.contains(&m.as_str()))
            || installed.project_to_key.contains_key(IRIS)
            || installed.project_to_key.contains_key(OCULUS);
        w.issues.extend(compat::check(self.kind, &self.mc, t, project, version, has_shader_mod));
        let mut deps = version.dependencies.clone();
        if t == ProjectType::Shader && !has_shader_mod && compat::supports(self.kind, t) {
            let shader_mod = if self.kind.loader() == Some(loader::Kind::Forge) { OCULUS } else { IRIS };
            deps.push(Dependency { project_id: Some(shader_mod.into()), version_id: None, file_name: None, kind: DependencyKind::Required });
        }
        self.prefetch_titles(&deps).await;
        let parent = project.map(|p| p.title.clone()).unwrap_or_else(|| version.display_name().to_string());
        let mut children = Vec::new();
        for d in &deps {
            if let Some(n) = self.dependency(d, &parent, &mut w, 1).await? {
                children.push(n);
            }
        }
        // installed projects that declare the new one incompatible
        for v in installed.versions.values() {
            for d in &v.dependencies {
                if d.kind == DependencyKind::Incompatible && d.project_id.as_deref() == Some(version.project_id.as_str()) {
                    let other = self.title(&v.project_id, Some(v.display_name()));
                    let new = self.title(&version.project_id, Some(version.display_name()));
                    w.issues.push(Issue::new(Severity::Block, "conflict", msg("deps.conflict_reverse", &[&other, &new]), Some(msg("deps.conflict.hint", &[&other]))));
                }
            }
        }
        let status = if installed.project_to_key.contains_key(&version.project_id) { Status::Update } else { Status::New };
        let title = self.title(&version.project_id, Some(version.display_name()));
        let icon = project.and_then(|p| p.icon_url.clone());
        w.install.insert(0, ToInstall { project_id: version.project_id.clone(), title: title.clone(), icon_url: icon.clone(), version: version.clone() });
        let root = Node {
            project_id: version.project_id.clone(),
            title,
            icon_url: icon,
            version_number: Some(version.number.clone()),
            relation: None,
            status,
            reason: None,
            children,
        };
        Ok(Resolution { root, install: w.install, issues: w.issues })
    }

    fn node(&self, project_id: &str, version: Option<ProjectVersion>, relation: DependencyKind, status: Status, reason: Msg) -> Node {
        Node {
            project_id: project_id.to_string(),
            title: self.title(project_id, None),
            icon_url: self.icon(project_id),
            version_number: version.as_ref().map(|v| v.number.clone()),
            relation: Some(relation),
            status,
            reason: Some(reason),
            children: Vec::new(),
        }
    }

    fn dependency<'s, 'w>(
        &'s mut self,
        d: &'s Dependency,
        parent: &'s str,
        w: &'s mut Walk<'w>,
        depth: usize,
    ) -> Pin<Box<dyn Future<Output = GResult<Option<Node>>> + Send + 's>>
    where
        'w: 's,
    {
        Box::pin(async move {
            if d.kind == DependencyKind::Embedded {
                return Ok(None);
            }
            let mut exact = None;
            let mut project_id = d.project_id.clone();
            if project_id.is_none() {
                if let Some(vid) = &d.version_id {
                    let v = self.repo.version(self.platform, vid).await?;
                    project_id = Some(v.project_id.clone());
                    exact = Some(v);
                }
            }
            let Some(project_id) = project_id else { return Ok(None) }; // a dependency given only by file name cannot be looked up
            let title = self.title(&project_id, None);
            let reason = msg("deps.required_by", &[parent]);
            if d.kind == DependencyKind::Incompatible {
                if w.installed.project_to_key.contains_key(&project_id) {
                    w.issues.push(Issue::new(Severity::Block, "conflict", msg("deps.conflict", &[parent, &title]), Some(msg("deps.conflict.hint", &[&title]))));
                    return Ok(Some(self.node(&project_id, None, d.kind, Status::Conflict, msg("deps.incompatible_with", &[parent]))));
                }
                return Ok(None);
            }
            if w.installed.project_to_key.contains_key(&project_id) {
                let v = w.installed.versions.get(&project_id).cloned();
                return Ok(Some(self.node(&project_id, v, d.kind, Status::Installed, reason)));
            }
            if !w.seen.insert(project_id.clone()) {
                return Ok(Some(self.node(&project_id, None, d.kind, Status::New, reason)));
            }
            let optional = d.kind == DependencyKind::Optional;
            if optional && !w.chosen_optional.contains(&project_id) {
                return Ok(Some(self.node(&project_id, None, d.kind, Status::Optional, msg("deps.optional_for", &[parent]))));
            }
            if depth > MAX_DEPTH {
                w.issues.push(Issue::new(Severity::Block, "depth", msg("deps.too_deep", &[&title]), None));
                return Ok(Some(self.node(&project_id, None, d.kind, Status::Missing, reason)));
            }
            let loaders = compat::mod_loaders(self.kind, &self.mc);
            let mut chosen = None;
            if let Some(vid) = &d.version_id {
                let named = match exact.take() {
                    Some(v) => v,
                    None => self.repo.version(self.platform, vid).await?,
                };
                if self.fits(&named, &loaders) {
                    chosen = Some(named);
                }
            }
            if chosen.is_none() {
                let list = self.repo.versions(self.platform, &project_id, &loaders, std::slice::from_ref(&self.mc)).await?;
                let fitting: Vec<ProjectVersion> = list.into_iter().filter(|v| self.fits(v, &loaders)).collect();
                chosen = best(&fitting).cloned();
            }
            let Some(v) = chosen else {
                let label = self.kind.label();
                if optional {
                    w.issues.push(Issue::new(Severity::Warn, "optional_missing", msg("deps.optional_missing", &[&title, label, &self.mc]), None));
                } else {
                    w.issues.push(Issue::new(Severity::Block, "missing", msg("deps.missing", &[parent, &title, label, &self.mc]), Some(msg("deps.missing.hint", &[]))));
                }
                return Ok(Some(self.node(&project_id, None, d.kind, Status::Missing, reason)));
            };
            self.prefetch_titles(&v.dependencies).await;
            w.install.push(ToInstall { project_id: project_id.clone(), title: title.clone(), icon_url: self.icon(&project_id), version: v.clone() });
            let mut children = Vec::new();
            for sub in &v.dependencies {
                if sub.kind == DependencyKind::Optional {
                    continue; // optional dependencies of dependencies are not offered (keeps the dialog short)
                }
                if let Some(n) = self.dependency(sub, &title, w, depth + 1).await? {
                    children.push(n);
                }
            }
            let mut node = self.node(&project_id, Some(v), d.kind, Status::New, reason);
            node.children = children;
            Ok(Some(node))
        })
    }

    fn fits(&self, v: &ProjectVersion, loaders: &[String]) -> bool {
        (v.game_versions.is_empty() || v.game_versions.contains(&self.mc)) && v.loaders.iter().any(|l| loaders.contains(l))
    }

    async fn prefetch_titles(&mut self, deps: &[Dependency]) {
        let mut ids: Vec<String> = Vec::new();
        for d in deps {
            if let Some(id) = &d.project_id {
                if !self.titles.contains_key(id) && !ids.contains(id) {
                    ids.push(id.clone());
                }
            }
        }
        if ids.is_empty() {
            return;
        }
        // names are cosmetic: the ids are shown when the lookup fails
        if let Ok(list) = self.repo.projects(self.platform, &ids).await {
            for s in list {
                if let Some(slug) = s.slug.clone() {
                    self.titles.entry(slug).or_insert_with(|| s.clone());
                }
                self.titles.insert(s.id.clone(), s);
            }
        }
    }

    fn title(&self, project_id: &str, fallback: Option<&str>) -> String {
        self.titles.get(project_id).map(|s| s.title.clone()).or_else(|| fallback.map(str::to_string)).unwrap_or_else(|| project_id.to_string())
    }

    fn icon(&self, project_id: &str) -> Option<String> {
        self.titles.get(project_id).and_then(|s| s.icon_url.clone())
    }
}
