//! Tauri commands of stage 4c: modpack preview and import (local file or Entdecken), Lumora archives, instances of
//! other launchers, export, backups and instance on instance. The web view sends paths the player chose or dropped and
//! its choices; Rust reads and checks everything itself.

use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter, State};
use tauri_plugin_dialog::DialogExt;
use tokio_util::sync::CancellationToken;

use crate::content::compat::Msg;
use crate::content::files::{self, FilesResult};
use crate::content::installed;
use crate::content::installer;
use crate::content::model::{Platform, ProjectType};
use crate::content::resolver;
use crate::game::download::{Task, Verify};
use crate::game::error::GameError;
use crate::game::instances::InstanceInfo;
use crate::game::packs::PackOrigin;
use crate::pack::{backup, cfpack, export, launchers, mrpack};
use crate::{AppState, UiError};

type CmdResult<T> = Result<T, UiError>;

/// Results of the last launcher scan (the UI picks by index) and the running import's cancel token.
#[derive(Default)]
pub struct PackState {
    scanned: Mutex<Vec<launchers::Found>>,
    import: Mutex<Option<CancellationToken>>,
}

fn msg_err(m: Msg) -> UiError {
    UiError { key: m.key, args: m.args }
}

fn plain(e: impl ToString) -> UiError {
    UiError::from(GameError::plain(e.to_string()))
}

// ---- modpacks

/// Chooses a modpack or Lumora archive.
#[tauri::command]
pub async fn pack_pick_file(app: AppHandle) -> Option<String> {
    let filter = crate::i18n::t("import.pack_filter", &[]);
    app.dialog().file().add_filter(filter, &["mrpack", "zip"]).blocking_pick_file().and_then(|p| p.into_path().ok()).map(|p| p.display().to_string())
}

async fn analyze(state: &AppState, path: &str) -> Result<mrpack::Preview, UiError> {
    let file = PathBuf::from(path);
    if !file.is_file() {
        return Err(msg_err(crate::content::compat::msg("mrpack.error.read", &[path])));
    }
    let f = file.clone();
    let is_cf = tokio::task::spawn_blocking(move || files::classify(&f).0 == files::FileKind::Modpack && !is_mrpack(&f)).await.unwrap_or(false);
    if is_cf {
        let f = file.clone();
        let m = tokio::task::spawn_blocking(move || cfpack::read(&f)).await.map_err(plain)?.map_err(msg_err)?;
        Ok(cfpack::resolve(m, &state.content.repo.curseforge).await)
    } else {
        tokio::task::spawn_blocking(move || mrpack::analyze(&file)).await.map_err(plain)?.map_err(msg_err)
    }
}

fn is_mrpack(file: &std::path::Path) -> bool {
    file.extension().is_some_and(|e| e.eq_ignore_ascii_case("mrpack")) || crate::pack::safezip::open(file).is_ok_and(|mut z| z.by_name(mrpack::INDEX).is_ok())
}

/// What a modpack contains and needs (before anything is written).
#[tauri::command]
pub async fn pack_analyze(state: State<'_, AppState>, path: String) -> CmdResult<mrpack::PreviewView> {
    Ok(analyze(&state, &path).await?.into())
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PackImport {
    path: String,
    name: String,
    /// Optional files to leave out.
    skip: Vec<String>,
    /// Pack from Entdecken: platform project and version (None for a local file).
    platform: Option<Platform>,
    project: Option<String>,
    version: Option<String>,
    author: Option<String>,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct PackProgress {
    bytes_done: u64,
    bytes_total: u64,
    files_done: usize,
    files_total: usize,
}

#[tauri::command]
pub async fn pack_import(app: AppHandle, state: State<'_, AppState>, request: PackImport) -> CmdResult<InstanceInfo> {
    let name = request.name.trim();
    if name.is_empty() || name.chars().count() > crate::game::instances::MAX_NAME {
        return Err(UiError { key: "instances.error.name_invalid".into(), args: vec![crate::game::instances::MAX_NAME.to_string()] });
    }
    let p = analyze(&state, &request.path).await?;
    let source = if p.format == "curseforge" {
        "curseforge"
    } else if request.project.is_some() && request.platform == Some(Platform::Modrinth) {
        "modrinth"
    } else {
        "mrpack"
    };
    let origin = PackOrigin { source: source.into(), project: request.project.clone(), version: request.version.clone(), author: request.author.clone() };
    let skip: HashSet<String> = request.skip.into_iter().collect();
    let progress: crate::game::download::ProgressFn = Arc::new(move |p| {
        let _ = app.emit("pack-progress", PackProgress { bytes_done: p.bytes_done, bytes_total: p.bytes_total, files_done: p.files_done, files_total: p.files_total });
    });
    let dl = state.content.install_downloader(state.game.parallel_downloads());
    Ok(state.game.pack_import(&p, name, &skip, &origin, &dl, Some(progress)).await?)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadedPack {
    path: String,
    project: String,
    version: String,
    author: Option<String>,
    title: String,
}

/// A modpack from Entdecken: downloads the version's .mrpack (Modrinth) or pack zip (CurseForge) into the download
/// cache, checked against its hash; the UI then shows the import preview.
#[tauri::command]
pub async fn modpack_download(state: State<'_, AppState>, platform: Platform, project_id: String, version_id: Option<String>) -> CmdResult<DownloadedPack> {
    let repo = &state.content.repo;
    let project = repo.project(platform, &project_id).await?;
    let v = match version_id {
        Some(id) => repo.version(platform, &id).await?,
        None => {
            let all = repo.versions(platform, &project_id, &[], &[]).await?;
            resolver::best(&all).cloned().ok_or_else(|| UiError::from(GameError::new("modpack.no_version", &[])))?
        }
    };
    let ext = if platform == Platform::Curseforge { ".zip" } else { ".mrpack" };
    let file = v
        .files
        .iter()
        .find(|f| f.file_name.to_lowercase().ends_with(ext))
        .or_else(|| v.primary_file())
        .filter(|f| f.file_name.to_lowercase().ends_with(ext))
        .ok_or_else(|| UiError::from(GameError::new("modpack.no_file", &[])))?;
    let url = file.url.clone().ok_or_else(|| UiError::from(GameError::new("content.error.no_download", &[&project.summary.title])))?;
    let expected = installer::expected(file).ok_or_else(|| plain("no checksum"))?;
    let hash = file.sha512.clone().or_else(|| file.sha1.clone()).unwrap_or_default();
    let target = crate::fsutil::resolve_inside(&state.game.modpack_cache(), &format!("{}{ext}", &hash[..hash.len().min(32)])).map_err(plain)?;
    let dl = state.content.install_downloader(state.game.parallel_downloads());
    dl.download_all(vec![Task { url, target: target.clone(), expected, size: file.size.max(0) as u64 }], Verify::Full, None).await?;
    Ok(DownloadedPack {
        path: target.display().to_string(),
        project: project_id,
        version: v.id.clone(),
        author: project.summary.author.clone(),
        title: project.summary.title.clone(),
    })
}

/// Imports a Lumora archive as a new instance.
#[tauri::command]
pub async fn archive_import(state: State<'_, AppState>, path: String, name: String) -> CmdResult<InstanceInfo> {
    if name.trim().is_empty() || name.trim().chars().count() > crate::game::instances::MAX_NAME {
        return Err(UiError { key: "instances.error.name_invalid".into(), args: vec![crate::game::instances::MAX_NAME.to_string()] });
    }
    Ok(tokio::task::block_in_place(|| state.game.import_archive(&PathBuf::from(&path), &name))?)
}

// ---- other launchers

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FoundView {
    index: usize,
    #[serde(flatten)]
    found: launchers::Found,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SourceView {
    source: launchers::Source,
    found: Vec<FoundView>,
}

fn remember(state: &AppState, found: Vec<launchers::Found>, offset: usize) -> Vec<FoundView> {
    let mut all = state.packs.scanned.lock().unwrap();
    if offset == 0 {
        all.clear();
    }
    let start = all.len();
    all.extend(found.iter().cloned());
    found.into_iter().enumerate().map(|(k, f)| FoundView { index: start + k, found: f }).collect()
}

/// Launchers found at their usual places with their instances.
#[tauri::command]
pub async fn import_sources(state: State<'_, AppState>) -> CmdResult<Vec<SourceView>> {
    let found = tokio::task::spawn_blocking(|| launchers::known_locations().into_iter().map(|(s, p)| (s, launchers::scan(s, &p))).collect::<Vec<_>>()).await.map_err(plain)?;
    state.packs.scanned.lock().unwrap().clear();
    let mut out = Vec::new();
    for (s, list) in found {
        if !list.is_empty() {
            out.push(SourceView { source: s, found: remember(&state, list, 1) });
        }
    }
    Ok(out)
}

/// Instances in or below a folder (chosen with `pick`, or dropped).
#[tauri::command]
pub async fn import_scan(app: AppHandle, state: State<'_, AppState>, folder: Option<String>) -> CmdResult<Option<Vec<FoundView>>> {
    let folder = match folder {
        Some(f) => PathBuf::from(f),
        None => match app.dialog().file().blocking_pick_folder().and_then(|p| p.into_path().ok()) {
            Some(f) => f,
            None => return Ok(None),
        },
    };
    let found = tokio::task::spawn_blocking(move || launchers::scan(launchers::Source::Folder, &folder)).await.map_err(plain)?;
    Ok(Some(remember(&state, found, 0)))
}

#[tauri::command]
pub async fn import_size(state: State<'_, AppState>, index: usize) -> CmdResult<u64> {
    let f = state.packs.scanned.lock().unwrap().get(index).cloned().ok_or_else(|| plain("unknown instance"))?;
    tokio::task::spawn_blocking(move || launchers::size(&f, true)).await.map_err(plain)
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct ImportProgress {
    name: String,
    index: usize,
    count: usize,
    done: usize,
    total: usize,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportResult {
    imported: Vec<InstanceInfo>,
    /// "name: reason"
    failed: Vec<String>,
}

/// Copies the chosen instances (indices of the last scan) into new instances, one after another.
#[tauri::command]
pub async fn import_found(app: AppHandle, state: State<'_, AppState>, indices: Vec<usize>, worlds: bool) -> CmdResult<ImportResult> {
    let chosen: Vec<launchers::Found> = {
        let all = state.packs.scanned.lock().unwrap();
        indices.iter().filter_map(|i| all.get(*i).cloned()).collect()
    };
    let token = CancellationToken::new();
    *state.packs.import.lock().unwrap() = Some(token.clone());
    let mut out = ImportResult { imported: vec![], failed: vec![] };
    let count = chosen.len();
    for (k, f) in chosen.iter().enumerate() {
        if token.is_cancelled() {
            break;
        }
        let app = app.clone();
        let name = f.name.clone();
        let progress = move |done: usize, total: usize| {
            if done == total || done.is_multiple_of(25) {
                let _ = app.emit("import-progress", ImportProgress { name: name.clone(), index: k + 1, count, done, total });
            }
        };
        let t = token.clone();
        match tokio::task::block_in_place(|| state.game.import_found(f, worlds, &progress, &|| t.is_cancelled())) {
            Ok(i) => out.imported.push(i),
            Err(e) => {
                log::warn!("Import of {} failed: {}", f.name, e.args.join(" "));
                out.failed.push(format!("{}: {}", f.name, crate::i18n::t(e.key, &e.args.iter().map(String::as_str).collect::<Vec<_>>())));
            }
        }
    }
    Ok(out)
}

#[tauri::command]
pub fn import_cancel(state: State<'_, AppState>) {
    if let Some(t) = state.packs.import.lock().unwrap().as_ref() {
        t.cancel();
    }
    state.content.cancel_install();
}

// ---- export

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExportRequest {
    instance: String,
    /// "mrpack" or "archive"
    format: String,
    name: String,
    version: String,
    #[serde(default)]
    options: export::MrpackOptions,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ExportResult {
    file: String,
    downloads: usize,
    overrides: usize,
}

/// Asks where to save, then exports; None when the save dialog was cancelled.
#[tauri::command]
pub async fn instance_export(app: AppHandle, state: State<'_, AppState>, request: ExportRequest) -> CmdResult<Option<ExportResult>> {
    let t = state.game.tool_target(&request.instance)?;
    let mrpack = request.format == "mrpack";
    if !mrpack && t.standard {
        return Err(GameError::new("backup.error.standard", &[]).into());
    }
    if mrpack && t.instance.kind() == crate::game::instances::Kind::Lumora {
        return Err(GameError::new("export.error.lumora", &[]).into());
    }
    let ext = if mrpack { "mrpack" } else { "zip" };
    let Some(target) = app
        .dialog()
        .file()
        .set_file_name(export::suggested_name(&t.instance.name, ext))
        .add_filter(ext, &[ext])
        .blocking_save_file()
        .and_then(|p| p.into_path().ok())
    else {
        return Ok(None);
    };
    let r = if mrpack {
        let loader = state.game.export_loader_version(&t.instance).await;
        let game = t.game_dir.clone();
        let items = tokio::task::spawn_blocking(move || export::content_items(&game)).await.map_err(plain)?;
        let unknown = export::unknown_origins(&items);
        let looked_up: HashMap<_, _> = if unknown.is_empty() {
            HashMap::new()
        } else {
            state.content.repo.modrinth.versions_by_hash(&unknown).await.unwrap_or_else(|e| {
                log::warn!("Export: Modrinth lookup failed, files go into overrides: {}", e.args.join(" "));
                HashMap::new()
            })
        };
        tokio::task::block_in_place(|| state.game.export_mrpack(&t, loader.as_deref(), &request.name, &request.version, request.options, &items, &looked_up, &target))?
    } else {
        tokio::task::block_in_place(|| state.game.export_archive(&t, &target))?
    };
    Ok(Some(ExportResult { file: r.file.file_name().unwrap_or_default().to_string_lossy().into(), downloads: r.downloads, overrides: r.overrides }))
}

// ---- backups

/// False for a built-in instance playing in the shared standard folder.
#[tauri::command]
pub fn backup_supported(state: State<'_, AppState>, instance: String) -> CmdResult<bool> {
    Ok(!state.game.tool_target(&instance)?.standard)
}

#[tauri::command]
pub fn backup_list(state: State<'_, AppState>, instance: String) -> CmdResult<Vec<backup::Backup>> {
    Ok(state.game.backups(&instance)?)
}

#[tauri::command]
pub async fn backup_create(state: State<'_, AppState>, instance: String) -> CmdResult<backup::Backup> {
    Ok(tokio::task::block_in_place(|| state.game.backup_create(&instance))?)
}

#[tauri::command]
pub async fn backup_restore(state: State<'_, AppState>, instance: String, name: String) -> CmdResult<()> {
    Ok(tokio::task::block_in_place(|| state.game.backup_restore(&instance, &name))?)
}

#[tauri::command]
pub fn backup_delete(state: State<'_, AppState>, instance: String, name: String) -> CmdResult<()> {
    Ok(state.game.backup_delete(&instance, &name)?)
}

#[tauri::command]
pub fn backup_open_folder(app: AppHandle, state: State<'_, AppState>, instance: String) -> CmdResult<()> {
    use tauri_plugin_opener::OpenerExt;
    let dir = state.game.backup_folder(&instance)?;
    app.opener().open_path(dir.display().to_string(), None::<&str>).map_err(|_| UiError { key: "error.open_folder".into(), args: vec![] })
}

// ---- instance on instance

#[tauri::command]
pub fn merge_settings_overwrites(state: State<'_, AppState>, from: String, to: String) -> CmdResult<Vec<String>> {
    Ok(state.game.merge_settings_overwrites(&from, &to)?)
}

#[tauri::command]
pub async fn merge_settings(state: State<'_, AppState>, from: String, to: String) -> CmdResult<()> {
    if from == to {
        return Ok(());
    }
    Ok(tokio::task::block_in_place(|| state.game.merge_settings(&from, &to))?)
}

/// Copies every mod and pack of `from` (not data packs) into `to`, checked for the target's loader and version.
#[tauri::command]
pub async fn merge_content(state: State<'_, AppState>, from: String, to: String) -> CmdResult<FilesResult> {
    let (_, _, src) = state.game.kind_of(&from)?;
    let (kind, mc, dst) = state.game.kind_of(&to)?;
    if src == dst {
        return Err(UiError { key: "transfer.same_folder".into(), args: vec![] });
    }
    Ok(tokio::task::spawn_blocking(move || {
        let manifest = crate::content::manifest::Manifest::load(&src);
        let items: Vec<_> = [ProjectType::Mod, ProjectType::Resourcepack, ProjectType::Shader].into_iter().flat_map(|t| installed::scan(&src, t, Some(&manifest))).collect();
        files::transfer(&items, &src, kind, &mc, &dst)
    })
    .await
    .map_err(plain)??)
}
