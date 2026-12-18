//! Does a version fit an instance (Java `CompatibilityChecker`), and what in an instance's mods would break the start
//! (Java `ConflictDetector`). Every finding says what is wrong, why, and what the player can do; texts are language
//! keys with arguments, translated by the interface.

use std::collections::{BTreeMap, HashMap, HashSet};

use serde::Serialize;

use super::installed::Item;
use super::metadata::PLATFORM_IDS;
use super::model::{ProjectSummary, ProjectType, ProjectVersion, Side};
use crate::game::instances::Kind;
use crate::game::loader;

/// A language key with its arguments.
#[derive(Clone, Debug, Serialize, PartialEq)]
pub struct Msg {
    pub key: String,
    pub args: Vec<String>,
}

pub fn msg(key: &str, args: &[&str]) -> Msg {
    Msg { key: key.into(), args: args.iter().map(|a| a.to_string()).collect() }
}

#[derive(Clone, Copy, Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum Severity {
    Block,
    Warn,
}

/// One finding: BLOCK stops the installation, WARN is shown and needs a confirmation.
#[derive(Clone, Debug, Serialize)]
pub struct Issue {
    pub severity: Severity,
    pub code: &'static str,
    pub text: Msg,
    pub hint: Option<Msg>,
}

impl Issue {
    pub fn new(severity: Severity, code: &'static str, text: Msg, hint: Option<Msg>) -> Self {
        Self { severity, code, text, hint: hint.filter(|h| !h.key.is_empty()) }
    }
}

pub fn blocked(issues: &[Issue]) -> bool {
    issues.iter().any(|i| i.severity == Severity::Block)
}

/// Mod ids that load shader packs.
pub const SHADER_MODS: &[&str] = &["iris", "oculus", "optifabric", "canvas"];

pub fn modded(kind: Kind) -> bool {
    kind.loader().is_some()
}

/// Loader names whose mods run on this kind, as platforms tag them, best match first. Quilt also loads most Fabric
/// mods; NeoForge for Minecraft 1.20.1 still loads Forge mods.
pub fn mod_loaders(kind: Kind, mc: &str) -> Vec<String> {
    let list: &[&str] = match kind.loader() {
        Some(loader::Kind::Fabric) => &["fabric"],
        Some(loader::Kind::Quilt) => &["quilt", "fabric"],
        Some(loader::Kind::Forge) => &["forge"],
        Some(loader::Kind::NeoForge) if mc == "1.20.1" => &["neoforge", "forge"],
        Some(loader::Kind::NeoForge) => &["neoforge"],
        None => &[],
    };
    list.iter().map(|s| s.to_string()).collect()
}

/// Which project types an instance of this kind can use at all.
pub fn supports(kind: Kind, t: ProjectType) -> bool {
    match t {
        ProjectType::Mod | ProjectType::Shader => modded(kind),
        ProjectType::Resourcepack | ProjectType::Datapack => true,
        ProjectType::Modpack => false,
    }
}

/// Product names of loader tags ("fabric" → "Fabric").
pub fn loader_names(loaders: &[String]) -> String {
    if loaders.is_empty() {
        return "–".into();
    }
    loaders
        .iter()
        .map(|l| match Kind::of(l) {
            Some(k) => k.label().to_string(),
            None => {
                let mut c = l.chars();
                c.next().map(|f| f.to_uppercase().collect::<String>() + c.as_str()).unwrap_or_default()
            }
        })
        .collect::<Vec<_>>()
        .join(", ")
}

/// "1.20.1, 1.20.4 … 1.21.4" for long lists.
pub fn summarize(versions: &[String]) -> String {
    if versions.is_empty() {
        return "–".into();
    }
    let releases: Vec<&String> = versions.iter().filter(|v| v.split('.').count() >= 2 && v.split('.').all(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()))).collect();
    let list: Vec<&String> = if releases.is_empty() { versions.iter().collect() } else { releases };
    if list.len() <= 4 {
        return list.iter().map(|s| s.as_str()).collect::<Vec<_>>().join(", ");
    }
    format!("{}, {} … {}", list[0], list[1], list[list.len() - 1])
}

/// Checks a version before anything is downloaded.
pub fn check(kind: Kind, mc: &str, t: ProjectType, project: Option<&ProjectSummary>, version: &ProjectVersion, has_shader_mod: bool) -> Vec<Issue> {
    let mut out = Vec::new();
    let title = project.map(|p| p.title.clone()).unwrap_or_else(|| version.display_name().to_string());
    if !supports(kind, t) {
        out.push(match t {
            ProjectType::Mod => Issue::new(Severity::Block, "mods_unsupported", msg("compat.mods_unsupported", &[kind.label()]), Some(msg("compat.mods_unsupported.hint", &[]))),
            ProjectType::Shader => {
                Issue::new(Severity::Block, "shaders_unsupported", msg("compat.shaders_unsupported", &[kind.label()]), Some(msg("compat.shaders_unsupported.hint", &[])))
            }
            _ => Issue::new(Severity::Block, "type_unsupported", msg("compat.type_unsupported", &[]), None),
        });
        return out;
    }
    let version_fits = version.game_versions.is_empty() || version.game_versions.iter().any(|v| v == mc);
    if !version_fits {
        let supported = summarize(&version.game_versions);
        if t == ProjectType::Mod {
            out.push(Issue::new(Severity::Block, "mc_version", msg("compat.mc_version", &[&title, mc, &supported]), Some(msg("compat.mc_version.hint", &[]))));
        } else {
            // packs often work across versions; Minecraft marks them as "made for another version"
            out.push(Issue::new(Severity::Warn, "pack_version", msg("compat.pack_version", &[&title, mc, &supported]), None));
        }
    }
    if t == ProjectType::Mod {
        let accepted = mod_loaders(kind, mc);
        let fits = version.loaders.iter().any(|l| accepted.contains(l));
        let names = loader_names(&version.loaders);
        if !fits {
            out.push(Issue::new(Severity::Block, "loader", msg("compat.loader", &[&title, kind.label(), &names]), Some(msg("compat.loader.hint", &[]))));
        } else if !version.loaders.contains(&accepted[0]) {
            // e.g. a Fabric mod on Quilt, a Forge mod on NeoForge 1.20.1
            out.push(Issue::new(Severity::Warn, "loader_compat", msg("compat.loader_compat", &[&title, &names, kind.label()]), None));
        }
        if project.is_some_and(|p| p.client == Side::Unsupported) {
            out.push(Issue::new(Severity::Warn, "server_only", msg("compat.server_only", &[&title]), Some(msg("compat.server_only.hint", &[]))));
        }
    }
    if t == ProjectType::Shader {
        if !version.loaders.is_empty() && !version.loaders.iter().any(|l| l == "iris" || l == "vanilla") {
            out.push(Issue::new(Severity::Warn, "shader_loader", msg("compat.shader_loader", &[&title, &loader_names(&version.loaders)]), None));
        } else if !has_shader_mod {
            out.push(Issue::new(Severity::Warn, "shader_mod", msg("compat.shader_mod", &[]), Some(msg("compat.shader_mod.hint", &[]))));
        }
    }
    out
}

// ---------------------------------------------------------------- conflicts

#[derive(Clone, Copy, Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum ProblemKind {
    Duplicate,
    WrongLoader,
    MissingDependency,
    Incompatible,
}

#[derive(Clone, Debug, Serialize)]
pub struct Problem {
    pub kind: ProblemKind,
    pub files: Vec<String>,
    pub text: Msg,
    pub hint: Msg,
}

/// Old and new ids of the same mods (Fabric API was "fabric" before it became "fabric-api").
fn normal(id: &str) -> String {
    match id {
        "fabric" | "quilted_fabric_api" => "fabric-api".into(),
        other => other.to_string(),
    }
}

/// Problems among the switched-on mods: the same mod twice, mods for another loader, missing required mods and
/// declared incompatibilities.
pub fn conflicts(kind: Kind, mods: &[Item]) -> Vec<Problem> {
    let mut out = Vec::new();
    let Some(l) = kind.loader() else { return out };
    let metadata_loaders: Vec<&str> = match l {
        loader::Kind::Quilt => vec!["quilt", "fabric"],
        loader::Kind::NeoForge => vec!["neoforge", "forge"],
        other => vec![other.id()],
    };
    let active: Vec<(&Item, &super::metadata::ModMetadata)> = mods.iter().filter(|i| i.enabled).filter_map(|i| i.meta.as_ref().map(|m| (i, m))).collect();
    let mut by_id: BTreeMap<String, Vec<String>> = BTreeMap::new();
    let mut present: HashSet<String> = HashSet::new();
    let mut names: HashMap<String, String> = HashMap::new();
    for (i, m) in &active {
        for id in &m.ids {
            present.insert(normal(id));
            names.entry(normal(id)).or_insert_with(|| i.display_name());
        }
        if let Some(main) = m.main_id() {
            by_id.entry(normal(main)).or_default().push(i.file_name.clone());
        }
    }
    for (id, files) in &by_id {
        if files.len() > 1 {
            out.push(Problem {
                kind: ProblemKind::Duplicate,
                files: files.clone(),
                text: msg("conflict.duplicate", &[id, &files.join(", ")]),
                hint: msg("conflict.duplicate.hint", &[]),
            });
        }
    }
    for (i, m) in &active {
        if !m.loaders.iter().any(|x| metadata_loaders.contains(&x.as_str())) {
            out.push(Problem {
                kind: ProblemKind::WrongLoader,
                files: vec![i.file_name.clone()],
                text: msg("conflict.wrong_loader", &[&i.display_name(), &loader_names(&m.loaders), kind.label()]),
                hint: msg("conflict.wrong_loader.hint", &[kind.label()]),
            });
            continue;
        }
        for (dep, _) in &m.depends {
            let id = normal(dep);
            if PLATFORM_IDS.contains(&id.as_str()) || present.contains(&id) || (id.starts_with("fabric-") && present.contains("fabric-api")) {
                continue;
            }
            out.push(Problem {
                kind: ProblemKind::MissingDependency,
                files: vec![i.file_name.clone()],
                text: msg("conflict.missing", &[&i.display_name(), dep]),
                hint: msg("conflict.missing.hint", &[dep]),
            });
        }
        for b in &m.breaks {
            let id = normal(b);
            if present.contains(&id) && !m.ids.contains(b) {
                let other = names.get(&id).cloned().unwrap_or_else(|| b.clone());
                out.push(Problem {
                    kind: ProblemKind::Incompatible,
                    files: vec![i.file_name.clone()],
                    text: msg("conflict.incompatible", &[&i.display_name(), &other]),
                    hint: msg("conflict.incompatible.hint", &[]),
                });
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::content::metadata::ModMetadata;
    use crate::content::model::*;

    fn version(loaders: &[&str], mcs: &[&str]) -> ProjectVersion {
        ProjectVersion {
            platform: Platform::Modrinth,
            project_id: "p".into(),
            id: "v".into(),
            name: Some("Mod".into()),
            number: "1".into(),
            channel: Channel::Release,
            published: None,
            game_versions: mcs.iter().map(|s| s.to_string()).collect(),
            loaders: loaders.iter().map(|s| s.to_string()).collect(),
            files: vec![],
            dependencies: vec![],
            downloads: 0,
            changelog: None,
        }
    }

    fn codes(i: &[Issue]) -> Vec<&str> {
        i.iter().map(|x| x.code).collect()
    }

    #[test]
    fn checks_loader_version_and_type() {
        let fabric = Kind::Loader(loader::Kind::Fabric);
        let quilt = Kind::Loader(loader::Kind::Quilt);
        assert!(check(fabric, "1.21.1", ProjectType::Mod, None, &version(&["fabric"], &["1.21.1"]), false).is_empty());
        assert_eq!(codes(&check(fabric, "1.21.1", ProjectType::Mod, None, &version(&["forge"], &["1.20.1"]), false)), vec!["mc_version", "loader"]);
        assert_eq!(codes(&check(quilt, "1.21.1", ProjectType::Mod, None, &version(&["fabric"], &["1.21.1"]), false)), vec!["loader_compat"]);
        assert_eq!(codes(&check(Kind::Vanilla, "1.21.1", ProjectType::Mod, None, &version(&["fabric"], &["1.21.1"]), false)), vec!["mods_unsupported"]);
        let pack = check(Kind::Vanilla, "1.21.1", ProjectType::Resourcepack, None, &version(&["minecraft"], &["1.20.1"]), false);
        assert_eq!(pack[0].severity, Severity::Warn);
        assert_eq!(codes(&check(fabric, "1.21.1", ProjectType::Shader, None, &version(&["iris"], &[]), false)), vec!["shader_mod"]);
        assert!(check(fabric, "1.21.1", ProjectType::Shader, None, &version(&["iris"], &[]), true).is_empty());
        assert_eq!(mod_loaders(Kind::Loader(loader::Kind::NeoForge), "1.20.1"), vec!["neoforge", "forge"]);
        assert_eq!(summarize(&["1.20.1".into(), "1.20.2".into(), "1.20.4".into(), "1.21".into(), "1.21.1".into()]), "1.20.1, 1.20.2 … 1.21.1");
    }

    fn item(file: &str, meta: ModMetadata, enabled: bool) -> Item {
        Item {
            project_type: ProjectType::Mod,
            key: format!("mods/{file}"),
            file: file.into(),
            file_name: file.into(),
            enabled,
            size: 0,
            meta: Some(meta),
            pack: None,
            origin: None,
        }
    }

    fn meta(ids: &[&str], loaders: &[&str], depends: &[&str], breaks: &[&str]) -> ModMetadata {
        ModMetadata {
            ids: ids.iter().map(|s| s.to_string()).collect(),
            loaders: loaders.iter().map(|s| s.to_string()).collect(),
            depends: depends.iter().map(|d| (d.to_string(), "*".into())).collect(),
            breaks: breaks.iter().map(|s| s.to_string()).collect(),
            ..Default::default()
        }
    }

    #[test]
    fn finds_conflicts() {
        let fabric = Kind::Loader(loader::Kind::Fabric);
        let mods = vec![
            item("a1.jar", meta(&["a"], &["fabric"], &["fabricloader", "fabric-api", "missing-lib"], &["b"]), true),
            item("a2.jar", meta(&["a"], &["fabric"], &[], &[]), true),
            item("b.jar", meta(&["b"], &["fabric"], &[], &[]), true),
            item("api.jar", meta(&["fabric"], &["fabric"], &[], &[]), true),
            item("forge.jar", meta(&["f"], &["forge"], &["x"], &[]), true),
            item("off.jar", meta(&["off"], &["forge"], &[], &[]), false),
        ];
        let kinds: Vec<ProblemKind> = conflicts(fabric, &mods).iter().map(|p| p.kind).collect();
        assert_eq!(
            kinds,
            vec![ProblemKind::Duplicate, ProblemKind::MissingDependency, ProblemKind::Incompatible, ProblemKind::WrongLoader],
            "fabric-api counts as present through its old id; switched-off files are ignored"
        );
        assert!(conflicts(Kind::Vanilla, &mods).is_empty());
    }
}
