//! Tauri commands of the content pages (Entdecken, project page, install dialog, an instance's "Inhalte" tab).
//! The web view sends ids and choices only: Rust looks up projects, versions and files itself, re-plans every
//! install and opens only links it took from the platform's own answer.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::Arc;

use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter, State};

use crate::content::compat::{self, Problem};
use crate::content::files::{self, FileKind, FilesResult};
use crate::content::installed::{self, Item, ItemView};
use crate::content::installer::{self, Outcome, Plan, Target};
use crate::content::manifest::{Manifest, DISABLED};
use crate::content::model::*;
use crate::content::repository::{Repository, LUMORA_CATEGORIES};
use crate::content::updates::{self, Update};
use crate::game::error::{GResult, GameError};
use crate::game::{ContentTarget, DiscoverSettings};
use crate::{AppState, UiError};

type CmdResult<T> = Result<T, UiError>;

/// Sections of the "Inhalte" tab that hold files of a content type.
fn section_type(section: &str) -> Option<ProjectType> {
    match section {
        "mods" => Some(ProjectType::Mod),
        "resourcepacks" => Some(ProjectType::Resourcepack),
        "shaderpacks" => Some(ProjectType::Shader),
        _ => None,
    }
}

fn target(state: &AppState, instance: &str) -> GResult<ContentTarget> {
    state.game.content_target(instance)
}

async fn blocking<T: Send + 'static>(f: impl FnOnce() -> GResult<T> + Send + 'static) -> GResult<T> {
    tokio::task::spawn_blocking(f).await.map_err(|e| GameError::plain(e.to_string()))?
}

// ---- Discover ----

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ContentSettings {
    #[serde(flatten)]
    discover: DiscoverSettings,
    curseforge: bool,
    lumora_categories: Vec<&'static str>,
}

#[tauri::command]
pub fn discover_settings(state: State<'_, AppState>) -> ContentSettings {
    settings(&state, state.game.discover_settings())
}

fn settings(state: &AppState, d: DiscoverSettings) -> ContentSettings {
    ContentSettings { discover: d, curseforge: state.content.curseforge_key_present(), lumora_categories: LUMORA_CATEGORIES.iter().map(|c| c.0).collect() }
}

#[tauri::command]
pub fn discover_set_view(state: State<'_, AppState>, view: String, card_size: u32) -> CmdResult<ContentSettings> {
    let d = state.game.set_discover_view(&view, card_size)?;
    Ok(settings(&state, d))
}

#[tauri::command]
pub fn discover_toggle_favorite(state: State<'_, AppState>, key: String) -> CmdResult<ContentSettings> {
    let d = state.game.toggle_favorite(&key)?;
    Ok(settings(&state, d))
}

#[tauri::command]
pub fn discover_remember_search(state: State<'_, AppState>, text: Option<String>) -> CmdResult<ContentSettings> {
    let d = state.game.remember_search(text.as_deref())?;
    Ok(settings(&state, d))
}

/// An instance as a choice of the Discover page and the install dialog.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ContentInstance {
    key: String,
    name: String,
    kind: &'static str,
    kind_label: &'static str,
    minecraft_version: String,
    icon: Option<String>,
    /// Loader names the platforms use for mods of this instance (empty: no mods).
    loaders: Vec<String>,
    supported: bool,
}

#[tauri::command]
pub fn content_instances(state: State<'_, AppState>, project_type: Option<ProjectType>) -> Vec<ContentInstance> {
    state
        .game
        .instance_list()
        .into_iter()
        .filter_map(|i| {
            let kind = crate::game::instances::Kind::of(&i.kind)?;
            Some(ContentInstance {
                loaders: compat::mod_loaders(kind, &i.minecraft_version),
                supported: project_type.is_none_or(|t| compat::supports(kind, t)),
                key: i.key,
                name: i.name,
                kind: kind.id(),
                kind_label: kind.label(),
                minecraft_version: i.minecraft_version,
                icon: i.icon,
            })
        })
        .collect()
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchRequest {
    /// popular, trend, new, updated, relevance, favorites, foryou
    mode: String,
    platform: Option<Platform>,
    query: SearchQuery,
    /// Lumora category ids (platform categories go in `query.categories`).
    lumora_categories: Vec<String>,
    /// Instance whose installed projects are marked (and used by "Für dich").
    instance: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchResult {
    page: SearchPage,
    /// `platform:id` of projects installed in the instance.
    installed: Vec<String>,
    /// "Für dich": the categories the picks are based on (None: nothing installed yet).
    because: Option<Vec<String>>,
}

/// `platform:id` of projects recorded in the instance's content manifest.
fn installed_keys(game_dir: &Path) -> HashSet<String> {
    Manifest::load(game_dir)
        .all()
        .values()
        .filter_map(|e| Some(format!("{}:{}", e.platform.as_deref()?, e.project_id.as_deref()?)))
        .collect()
}

#[tauri::command]
pub async fn content_search(state: State<'_, AppState>, request: SearchRequest) -> CmdResult<SearchResult> {
    let repo = &state.content.repo;
    let q = request.query.normalized();
    let installed: HashSet<String> = match &request.instance {
        Some(i) => {
            let dir = target(&state, i)?.game_dir;
            blocking(move || Ok(installed_keys(&dir))).await?
        }
        None => HashSet::new(),
    };
    let mut because = None;
    let page = match request.mode.as_str() {
        "favorites" => favorites(repo, &state.game.discover_settings().favorites, q.project_type).await?,
        "foryou" => {
            let top = top_categories(repo, &installed).await;
            if top.is_empty() {
                because = Some(Vec::new());
                repo.search(request.platform, &q, &request.lumora_categories).await?
            } else {
                because = Some(top.clone());
                let fq = SearchQuery { categories: top, sort: Sort::Downloads, ..q.clone() };
                let mut page = repo.search(request.platform, &fq, &request.lumora_categories).await?;
                page.hits.retain(|h| !installed.contains(&h.key()));
                page
            }
        }
        _ => repo.search(request.platform, &q, &request.lumora_categories).await?,
    };
    Ok(SearchResult { page, installed: installed.into_iter().collect(), because })
}

async fn favorites(repo: &Repository, favs: &[String], t: Option<ProjectType>) -> GResult<SearchPage> {
    let mut all = Vec::new();
    for p in [Platform::Modrinth, Platform::Curseforge] {
        if !repo.available(p) {
            continue;
        }
        let prefix = format!("{}:", p.id());
        let ids: Vec<String> = favs.iter().filter_map(|f| f.strip_prefix(&prefix)).map(str::to_string).collect();
        if !ids.is_empty() {
            all.extend(repo.projects(p, &ids).await?);
        }
    }
    all.retain(|s| s.project_type.is_none() || s.project_type == t);
    let total = all.len() as u32;
    Ok(SearchPage { hits: all, offset: 0, total })
}

/// The two Modrinth categories most common among the instance's installed mods ("Für dich").
async fn top_categories(repo: &Repository, installed: &HashSet<String>) -> Vec<String> {
    let ids: Vec<String> = installed.iter().filter_map(|k| k.strip_prefix("modrinth:")).take(50).map(str::to_string).collect();
    if ids.is_empty() {
        return Vec::new();
    }
    let Ok(projects) = repo.projects(Platform::Modrinth, &ids).await else { return Vec::new() };
    let mut counts: Vec<(String, usize)> = Vec::new();
    for c in projects.iter().flat_map(|p| p.categories.iter()).filter(|c| *c != "library") {
        match counts.iter_mut().find(|(n, _)| n == c) {
            Some(e) => e.1 += 1,
            None => counts.push((c.clone(), 1)),
        }
    }
    counts.sort_by_key(|c| std::cmp::Reverse(c.1));
    counts.into_iter().take(2).map(|(c, _)| c).collect()
}

#[tauri::command]
pub async fn content_categories(state: State<'_, AppState>, platform: Platform) -> CmdResult<Vec<Category>> {
    Ok(state.content.repo.categories(platform).await?)
}

#[tauri::command]
pub async fn content_image(state: State<'_, AppState>, url: String) -> CmdResult<String> {
    Ok(state.content.image(&url).await?)
}

// ---- Project page ----

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectPage {
    #[serde(flatten)]
    project: Project,
    authors: Vec<String>,
}

#[tauri::command]
pub async fn content_project(state: State<'_, AppState>, platform: Platform, id: String) -> CmdResult<ProjectPage> {
    let repo = &state.content.repo;
    let project = repo.project(platform, &id).await?;
    let authors = match platform {
        Platform::Modrinth => repo.modrinth.authors(&project.summary.id).await.unwrap_or_default(),
        Platform::Curseforge => project.summary.author.clone().into_iter().collect(),
    };
    Ok(ProjectPage { project, authors })
}

/// Short forms of several projects (names of dependencies), at most 100.
#[tauri::command]
pub async fn content_projects(state: State<'_, AppState>, platform: Platform, ids: Vec<String>) -> CmdResult<Vec<ProjectSummary>> {
    let ids: Vec<String> = ids.into_iter().take(100).collect();
    Ok(state.content.repo.projects(platform, &ids).await?)
}

#[tauri::command]
pub async fn content_versions(
    state: State<'_, AppState>,
    platform: Platform,
    id: String,
    loaders: Vec<String>,
    game_versions: Vec<String>,
) -> CmdResult<Vec<ProjectVersion>> {
    Ok(state.content.repo.versions(platform, &id, &loaders, &game_versions).await?)
}

/// The changelog of a version (Modrinth sends it with the version, CurseForge on request).
#[tauri::command]
pub async fn content_changelog(state: State<'_, AppState>, platform: Platform, project_id: String, version_id: String) -> CmdResult<Option<String>> {
    let repo = &state.content.repo;
    Ok(match platform {
        Platform::Modrinth => repo.version(platform, &version_id).await?.changelog,
        Platform::Curseforge => repo.curseforge.changelog(&project_id, &version_id).await?,
    })
}

/// Opens the project page on the platform (the address is built here, not taken from the web view).
#[tauri::command]
pub fn content_open_page(platform: Platform, project_type: Option<ProjectType>, id: String) -> CmdResult<()> {
    if id.is_empty() || !id.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_') {
        return Err(UiError { key: "error.open_link".into(), args: vec![] });
    }
    open(&Repository::page_url(platform, project_type, &id))
}

/// Opens a link of a project page: only one that the platform's own answer for this project contains (links,
/// donations, description or a changelog), and only https.
#[tauri::command]
pub async fn content_open_link(state: State<'_, AppState>, platform: Platform, project_id: String, url: String) -> CmdResult<()> {
    let repo = &state.content.repo;
    let p = repo.project(platform, &project_id).await?;
    let mut known = p.links.iter().any(|(_, u)| *u == url) || p.donations.contains(&url) || p.license_url.as_deref() == Some(url.as_str());
    known |= p.body.as_deref().is_some_and(|b| b.contains(&url));
    if !known && platform == Platform::Modrinth {
        if let Ok(vs) = repo.versions(platform, &p.summary.id, &[], &[]).await {
            known = vs.iter().any(|v| v.changelog.as_deref().is_some_and(|c| c.contains(&url)));
        }
    }
    if !known || !url.starts_with("https://") || url.chars().any(|c| c.is_whitespace() || c.is_control()) {
        log::warn!("Refused to open a link that is not part of the project page");
        return Err(UiError { key: "error.open_link".into(), args: vec![] });
    }
    open(&url)
}

fn open(url: &str) -> CmdResult<()> {
    tauri_plugin_opener::open_url(url, None::<&str>).map_err(|e| {
        log::warn!("Open link failed: {e}");
        UiError { key: "error.open_link".into(), args: vec![] }
    })
}

// ---- Install ----

#[derive(Deserialize, Clone)]
#[serde(rename_all = "camelCase")]
pub struct InstallRequest {
    instance: String,
    platform: Platform,
    project_id: String,
    version_id: String,
    #[serde(rename = "type")]
    project_type: ProjectType,
    /// Optional dependencies the player ticked.
    #[serde(default)]
    optional: Vec<String>,
    /// World folder for data packs.
    world: Option<String>,
}

/// The world folder of an instance (`saves/<folder>` with a level.dat).
fn world_dir(game_dir: &Path, folder: &str) -> GResult<PathBuf> {
    let dir = crate::fsutil::resolve_inside(&game_dir.join("saves"), folder).map_err(|e| GameError::plain(e.to_string()))?;
    if !dir.join("level.dat").is_file() {
        return Err(GameError::new("drop.datapack.no_world", &[&folder]));
    }
    Ok(dir)
}

async fn make_plan(state: &AppState, r: &InstallRequest) -> GResult<(Plan, Target)> {
    let t = target(state, &r.instance)?;
    if !compat::supports(t.kind, r.project_type) && r.project_type != ProjectType::Datapack {
        return Err(GameError::new("compat.type_unsupported", &[&t.kind.label()]));
    }
    let game_dir = match (r.project_type, &r.world) {
        (ProjectType::Datapack, Some(w)) => world_dir(&t.game_dir, w)?,
        (ProjectType::Datapack, None) => return Err(GameError::new("drop.datapack.no_world", &[&t.name])),
        _ => t.game_dir.clone(),
    };
    let repo = &state.content.repo;
    let project = repo.project(r.platform, &r.project_id).await.ok().map(|p| p.summary);
    let version = repo.version(r.platform, &r.version_id).await?;
    if version.project_id != r.project_id && project.as_ref().is_none_or(|p| p.id != version.project_id) {
        return Err(GameError::plain("version does not belong to the project"));
    }
    let target = Target { kind: t.kind, mc: t.mc, game_dir };
    let optional: HashSet<String> = r.optional.iter().cloned().collect();
    let plan = installer::plan(repo, r.platform, &target, project.as_ref(), r.project_type, &version, &optional).await?;
    Ok((plan, target))
}

#[tauri::command]
pub async fn content_plan(state: State<'_, AppState>, request: InstallRequest) -> CmdResult<Plan> {
    Ok(make_plan(&state, &request).await?.0)
}

#[derive(Serialize, Clone)]
#[serde(rename_all = "camelCase")]
struct InstallProgress {
    project_id: String,
    bytes_done: u64,
    bytes_total: u64,
    files_done: usize,
    files_total: usize,
}

/// Plans again (the platforms may have changed since the dialog showed the plan) and installs; refuses a plan
/// that is blocked. Progress goes out as `content-progress` events.
#[tauri::command]
pub async fn content_install(app: AppHandle, state: State<'_, AppState>, request: InstallRequest) -> CmdResult<Outcome> {
    let (plan, target) = make_plan(&state, &request).await?;
    if plan.blocked {
        return Err(UiError { key: "install.blocked".into(), args: vec![] });
    }
    let pid = request.project_id.clone();
    let progress: crate::game::download::ProgressFn = Arc::new(move |p| {
        let _ = app.emit(
            "content-progress",
            InstallProgress { project_id: pid.clone(), bytes_done: p.bytes_done, bytes_total: p.bytes_total, files_done: p.files_done, files_total: p.files_total },
        );
    });
    let dl = state.content.install_downloader(state.game.parallel_downloads());
    let out = installer::execute(&plan, &target, request.platform, &dl, Some(progress)).await?;
    log::info!("Installed {} file(s) into {}", out.installed.len(), request.instance);
    Ok(out)
}

#[tauri::command]
pub fn content_cancel(state: State<'_, AppState>) {
    state.content.cancel_install();
}

// ---- An instance's content ----

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Counts {
    mods: usize,
    resourcepacks: usize,
    shaderpacks: usize,
    addons: usize,
    worlds: usize,
}

fn count_files(dir: &Path, ext: &str) -> usize {
    std::fs::read_dir(dir)
        .map(|r| {
            r.flatten()
                .filter(|e| {
                    let n = e.file_name().to_string_lossy().to_lowercase();
                    n.ends_with(ext) || n.ends_with(&format!("{ext}{DISABLED}"))
                })
                .count()
        })
        .unwrap_or(0)
}

#[tauri::command]
pub fn content_counts(state: State<'_, AppState>, instance: String) -> CmdResult<Counts> {
    let t = target(&state, &instance)?;
    let g = &t.game_dir;
    Ok(Counts {
        mods: count_files(&g.join("mods"), ".jar"),
        resourcepacks: count_files(&g.join("resourcepacks"), ".zip"),
        shaderpacks: count_files(&g.join("shaderpacks"), ".zip"),
        addons: count_files(&t.addons_dir, ".jar"),
        worlds: std::fs::read_dir(g.join("saves")).map(|r| r.flatten().filter(|e| e.path().is_dir()).count()).unwrap_or(0),
    })
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ContentList {
    items: Vec<ItemView>,
    problems: Vec<Problem>,
    /// Minecraft runs from this folder: switching and removing files may fail.
    running: bool,
}

#[tauri::command]
pub async fn content_list(state: State<'_, AppState>, instance: String, section: String) -> CmdResult<ContentList> {
    let t = target(&state, &instance)?;
    let ty = section_type(&section).ok_or_else(|| GameError::plain(format!("unknown section {section}")))?;
    let running = state.game.game_running_in(&t.game_dir);
    Ok(blocking(move || {
        let items = installed::scan(&t.game_dir, ty, Some(&Manifest::load(&t.game_dir)));
        let problems = if ty == ProjectType::Mod { compat::conflicts(t.kind, &items) } else { Vec::new() };
        Ok(ContentList { items: items.iter().map(Item::view).collect(), problems, running })
    })
    .await?)
}

/// The scanned items of `keys` (in the given order).
fn items_of(game_dir: &Path, ty: ProjectType, keys: &[String]) -> Vec<Item> {
    let all = installed::scan(game_dir, ty, Some(&Manifest::load(game_dir)));
    keys.iter().filter_map(|k| all.iter().find(|i| &i.key == k).cloned()).collect()
}

/// Switches files on or off; returns the names of those that failed.
#[tauri::command]
pub async fn content_set_enabled(state: State<'_, AppState>, instance: String, project_type: ProjectType, keys: Vec<String>, enabled: bool) -> CmdResult<Vec<String>> {
    let t = target(&state, &instance)?;
    Ok(blocking(move || {
        let mut failed = Vec::new();
        for i in items_of(&t.game_dir, project_type, &keys) {
            if i.enabled != enabled {
                if let Err(e) = installed::set_enabled(&i, enabled) {
                    log::warn!("Switching {} failed: {:?}", i.file_name, e.args);
                    failed.push(i.file_name.clone());
                }
            }
        }
        Ok(failed)
    })
    .await?)
}

/// Removes files (and their manifest entries); returns the names of those that failed.
#[tauri::command]
pub async fn content_remove(state: State<'_, AppState>, instance: String, project_type: ProjectType, keys: Vec<String>) -> CmdResult<Vec<String>> {
    let t = target(&state, &instance)?;
    Ok(blocking(move || {
        let mut m = Manifest::load(&t.game_dir);
        let mut failed = Vec::new();
        for i in items_of(&t.game_dir, project_type, &keys) {
            if let Err(e) = installed::remove(&t.game_dir, &i, &mut m) {
                log::warn!("Removing {} failed: {:?}", i.file_name, e.args);
                failed.push(i.file_name.clone());
            }
        }
        m.save().map_err(crate::content::io_err)?;
        Ok(failed)
    })
    .await?)
}

#[tauri::command]
pub async fn content_set_pinned(state: State<'_, AppState>, instance: String, project_type: ProjectType, key: String, pinned: bool) -> CmdResult<()> {
    let t = target(&state, &instance)?;
    Ok(blocking(move || {
        let item = items_of(&t.game_dir, project_type, &[key]).pop().ok_or_else(|| GameError::plain("file not found"))?;
        updates::set_pinned(&t.game_dir, &item, pinned)
    })
    .await?)
}

/// Shows a file of the instance in the Explorer.
#[tauri::command]
pub fn content_reveal(state: State<'_, AppState>, instance: String, project_type: ProjectType, key: String) -> CmdResult<()> {
    let t = target(&state, &instance)?;
    let item = items_of(&t.game_dir, project_type, &[key]).pop().ok_or_else(|| GameError::plain("file not found"))?;
    tauri_plugin_opener::reveal_item_in_dir(&item.file).map_err(|e| {
        log::warn!("Reveal failed: {e}");
        UiError { key: "error.open_folder".into(), args: vec![] }
    })
}

/// Opens a folder of the instance: `mods`, `resourcepacks`, `shaderpacks`, `addons`, `saves` or a world.
#[tauri::command]
pub fn content_open_folder(state: State<'_, AppState>, instance: String, section: String, world: Option<String>) -> CmdResult<()> {
    let t = target(&state, &instance)?;
    let dir = match (section.as_str(), world) {
        (_, Some(w)) => world_dir(&t.game_dir, &w)?,
        ("addons", None) => t.addons_dir.clone(),
        ("worlds", None) => t.game_dir.join("saves"),
        (s, None) => t.game_dir.join(section_type(s).and_then(ProjectType::folder).ok_or_else(|| GameError::plain("unknown folder"))?),
    };
    std::fs::create_dir_all(&dir).map_err(crate::content::io_err)?;
    tauri_plugin_opener::open_path(&dir, None::<&str>).map_err(|e| {
        log::warn!("Open folder failed: {e}");
        UiError { key: "error.open_folder".into(), args: vec![] }
    })
}

// ---- Local files ----

/// Lets the player choose files (native dialog); empty when cancelled.
#[tauri::command]
pub async fn content_pick_files(app: AppHandle) -> Vec<String> {
    use tauri_plugin_dialog::DialogExt;
    app.dialog()
        .file()
        .add_filter("Minecraft", &["jar", "zip", "mrpack"])
        .blocking_pick_files()
        .unwrap_or_default()
        .into_iter()
        .filter_map(|p| p.into_path().ok())
        .map(|p| p.display().to_string())
        .collect()
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Classified {
    path: String,
    name: String,
    kind: FileKind,
    folder: bool,
}

#[tauri::command]
pub async fn content_classify(paths: Vec<String>) -> CmdResult<Vec<Classified>> {
    Ok(blocking(move || {
        Ok(paths
            .into_iter()
            .take(500)
            .map(|p| {
                let path = PathBuf::from(&p);
                let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
                Classified { kind: files::classify(&path).0, folder: path.is_dir(), path: p, name }
            })
            .collect())
    })
    .await?)
}

/// Copies local files into the instance (data packs into `world`); names in `replace` may be overwritten.
#[tauri::command]
pub async fn content_add_files(state: State<'_, AppState>, instance: String, paths: Vec<String>, world: Option<String>, replace: Vec<String>) -> CmdResult<FilesResult> {
    let t = target(&state, &instance)?;
    Ok(blocking(move || {
        let world = world.map(|w| world_dir(&t.game_dir, &w)).transpose()?;
        let files: Vec<PathBuf> = paths.into_iter().take(500).map(PathBuf::from).collect();
        Ok(files::add_files(t.kind, &t.mc, &t.game_dir, &files, world.as_deref(), &replace))
    })
    .await?)
}

/// Copies chosen files into another instance, with their origin.
#[tauri::command]
pub async fn content_transfer(state: State<'_, AppState>, instance: String, project_type: ProjectType, keys: Vec<String>, to: String) -> CmdResult<FilesResult> {
    let from = target(&state, &instance)?;
    let dest = target(&state, &to)?;
    if from.game_dir == dest.game_dir {
        return Err(UiError { key: "transfer.same_folder".into(), args: vec![] });
    }
    Ok(blocking(move || {
        let items = items_of(&from.game_dir, project_type, &keys);
        files::transfer(&items, &from.game_dir, dest.kind, &dest.mc, &dest.game_dir)
    })
    .await?)
}

/// Copies chosen files into a folder the player picks; None when cancelled, else how many were copied.
#[tauri::command]
pub async fn content_export(app: AppHandle, state: State<'_, AppState>, instance: String, project_type: ProjectType, keys: Vec<String>) -> CmdResult<Option<usize>> {
    use tauri_plugin_dialog::DialogExt;
    let t = target(&state, &instance)?;
    let Some(folder) = app.dialog().file().blocking_pick_folder().and_then(|p| p.into_path().ok()) else { return Ok(None) };
    Ok(Some(
        blocking(move || {
            let files: Vec<PathBuf> = items_of(&t.game_dir, project_type, &keys).into_iter().map(|i| i.file).collect();
            files::export_files(&files, &folder)
        })
        .await?,
    ))
}

// ---- Lumora addons, worlds, data packs ----

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Addon {
    file_name: String,
    name: String,
    enabled: bool,
    size: u64,
}

#[tauri::command]
pub fn content_addons(state: State<'_, AppState>, instance: String) -> CmdResult<Vec<Addon>> {
    let t = target(&state, &instance)?;
    let Ok(read) = std::fs::read_dir(&t.addons_dir) else { return Ok(Vec::new()) };
    let mut out: Vec<Addon> = read
        .flatten()
        .filter_map(|e| {
            let file_name = e.file_name().to_string_lossy().into_owned();
            let lower = file_name.to_lowercase();
            if !(lower.ends_with(".jar") || lower.ends_with(&format!(".jar{DISABLED}"))) {
                return None;
            }
            let enabled = !lower.ends_with(DISABLED);
            let shown = if enabled { file_name.clone() } else { file_name[..file_name.len() - DISABLED.len()].to_string() };
            let name = shown.get(..shown.len() - 4).unwrap_or(&shown).to_string();
            Some(Addon { size: e.metadata().map(|m| m.len()).unwrap_or(0), file_name, name, enabled })
        })
        .collect();
    out.sort_by(|a, b| a.file_name.cmp(&b.file_name));
    Ok(out)
}

#[tauri::command]
pub fn content_addon_set_enabled(state: State<'_, AppState>, instance: String, file_name: String, enabled: bool) -> CmdResult<()> {
    let t = target(&state, &instance)?;
    let file = crate::fsutil::resolve_inside(&t.addons_dir, &file_name).map_err(crate::content::io_err)?;
    let shown = file_name.strip_suffix(DISABLED).unwrap_or(&file_name);
    let to = t.addons_dir.join(if enabled { shown.to_string() } else { format!("{shown}{DISABLED}") });
    if to != file && !to.exists() {
        std::fs::rename(&file, &to).map_err(|e| UiError::io("instance.switch_failed", e))?;
    }
    Ok(())
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct WorldView {
    #[serde(flatten)]
    world: crate::nbt::World,
    datapacks: Vec<String>,
}

#[tauri::command]
pub async fn content_worlds(state: State<'_, AppState>, instance: String) -> CmdResult<Vec<WorldView>> {
    let t = target(&state, &instance)?;
    Ok(blocking(move || {
        Ok(crate::nbt::worlds(&t.game_dir)
            .into_iter()
            .map(|w| WorldView { datapacks: files::datapacks(&w.dir), world: w })
            .collect())
    })
    .await?)
}

#[tauri::command]
pub fn content_datapack_remove(state: State<'_, AppState>, instance: String, world: String, name: String) -> CmdResult<()> {
    let t = target(&state, &instance)?;
    Ok(files::remove_datapack(&world_dir(&t.game_dir, &world)?, &name)?)
}

// ---- Updates ----

#[tauri::command]
pub async fn content_updates(state: State<'_, AppState>, instance: String) -> CmdResult<Vec<Update>> {
    let t = target(&state, &instance)?;
    Ok(updates::check(&state.content.repo, t.kind, &t.mc, &t.game_dir).await)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateChoice {
    platform: Platform,
    project_id: String,
    version_id: String,
    #[serde(rename = "type")]
    project_type: ProjectType,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateResult {
    updated: Vec<String>,
    failed: Vec<(String, UiError)>,
}

/// Installs the chosen updates one after another (each replaces its old file, with backup and rollback).
#[tauri::command]
pub async fn content_apply_updates(app: AppHandle, state: State<'_, AppState>, instance: String, updates: Vec<UpdateChoice>) -> CmdResult<UpdateResult> {
    let mut out = UpdateResult { updated: Vec::new(), failed: Vec::new() };
    for u in updates {
        let request = InstallRequest {
            instance: instance.clone(),
            platform: u.platform,
            project_id: u.project_id.clone(),
            version_id: u.version_id,
            project_type: u.project_type,
            optional: Vec::new(),
            world: None,
        };
        match content_install(app.clone(), state.clone(), request).await {
            Ok(o) => out.updated.extend(o.installed),
            Err(e) => {
                if e.key == "install.cancelled" {
                    return Err(e);
                }
                out.failed.push((u.project_id, e));
            }
        }
    }
    Ok(out)
}

// ---- CurseForge key ----

#[tauri::command]
pub fn curseforge_key_present(state: State<'_, AppState>) -> bool {
    state.content.curseforge_key_present()
}

/// Saves the player's own key (blank removes it); it stays in Rust, encrypted with DPAPI.
#[tauri::command]
pub fn curseforge_key_set(state: State<'_, AppState>, key: String) -> CmdResult<bool> {
    state.content.set_curseforge_key(&key)?;
    Ok(state.content.curseforge_key_present())
}
