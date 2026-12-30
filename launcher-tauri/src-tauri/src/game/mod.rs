//! Starting Minecraft (stage 3): install or repair, sign-in check, command line, process and its end, ported from the
//! Java launcher's `PlayService`. Independent of Tauri: the UI gets [`PlayEvent`]s through a callback.

pub mod bundled;
pub mod catalog;
pub mod components;
pub mod config;
pub mod download;
pub mod error;
pub mod hashing;
pub mod install;
pub mod instances;
pub mod java;
pub mod launch;
pub mod loader;
pub mod mojang;
pub mod natives;
pub mod packs;
pub mod process;
pub mod resource_packs;
pub mod stats;

use std::future::Future;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use serde::Serialize;
use serde_json::Value;
use tokio_util::sync::CancellationToken;

use catalog::Catalog;
use config::Config;
use download::Downloader;
use error::{GResult, GameError};
use launch::Identity;
use mojang::Os;

use crate::builds::{BuildRef, Builds};
use crate::i18n::t;
use crate::paths::LauncherPaths;

/// What the UI shows about a start and a running game.
#[derive(Serialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct PlayEvent {
    pub instance_id: String,
    /// preparing, signing_in, launching, running, exited, failed
    pub state: &'static str,
    pub stage: String,
    /// 0..1, or -1 while unknown
    pub fraction: f64,
    pub detail: String,
    pub pid: Option<u32>,
    pub exit_code: Option<i32>,
    pub crash_report: Option<String>,
    pub output_log: Option<String>,
    pub error: Option<(String, Vec<String>)>,
    /// The Lumora build did not reach its menu several times in a row: a build to go back to.
    pub fallback: Option<String>,
}

pub type Emit = Arc<dyn Fn(PlayEvent) + Send + Sync>;

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct RunningGame {
    pub instance_id: String,
    pub pid: u32,
    /// Where the Lumora game reports menu, world or server (for Discord).
    #[serde(skip)]
    pub status_file: PathBuf,
    /// Epoch milliseconds.
    #[serde(skip)]
    pub started: i64,
    #[serde(skip)]
    pub minecraft_version: String,
    #[serde(skip)]
    pub label: &'static str,
    /// The installed Lumora build it uses; none: the shipped files.
    #[serde(skip)]
    pub build: Option<BuildRef>,
}

/// Game folder choice of a built-in instance for its settings page.
#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct FolderChoice {
    pub own: bool,
    pub shared_settings: bool,
    pub game_dir: String,
    pub config_dir: String,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DiscoverSettings {
    pub view: String,
    pub card_size: u32,
    pub show_categories: bool,
    pub favorites: Vec<String>,
    pub recent_searches: Vec<String>,
}

/// An instance as the content pages see it.
#[derive(Clone, Debug)]
pub struct ContentTarget {
    pub name: String,
    pub kind: instances::Kind,
    pub mc: String,
    pub game_dir: PathBuf,
    pub addons_dir: PathBuf,
}

/// A Minecraft version of the Lumora catalog and its (first) profile, the built-in instance of that version.
#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct LumoraVersion {
    pub minecraft_version: String,
    pub profile: String,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Selection {
    /// The instance the play button starts.
    pub selected: instances::InstanceInfo,
    /// Several games at once (Einstellungen › Spiel): the play button stays usable while one runs.
    pub multiple_instances: bool,
}

/// A server of the start page's Quick Play bar; `icon` is the favicon the game stored, as a PNG data URL.
#[derive(Clone, Debug, Serialize)]
pub struct QuickPlayServer {
    pub name: String,
    pub address: String,
    pub icon: Option<String>,
}

pub struct Game {
    bootstrap: LauncherPaths,
    http: reqwest::Client,
    catalog: Catalog,
    bundled_dir: PathBuf,
    builds: std::sync::OnceLock<Arc<Builds>>,
    os: Os,
    preparing: Mutex<Option<CancellationToken>>,
    running: Arc<Mutex<Vec<RunningGame>>>,
    /// Games the player ended with "Beenden": their exit code (the forced end) is no crash.
    stopped: Arc<Mutex<std::collections::HashSet<u32>>>,
    /// The data folder chosen at the first use; a new `installDir` takes effect after a restart, as in the Java launcher.
    data_root: std::sync::OnceLock<PathBuf>,
    /// Where the client writes its report in the smoke test (`cli`); such a run leaves no play time and history.
    pub(crate) smoke_report: Option<PathBuf>,
}

/// A stored favicon (base64 PNG) as a data URL, only if it really is a small PNG.
fn png_data_url(b64: &str) -> Option<String> {
    use base64::Engine;
    let b64 = b64.trim();
    if b64.len() > 96 * 1024 {
        return None;
    }
    let bytes = base64::engine::general_purpose::STANDARD.decode(b64).ok()?;
    bytes.starts_with(b"\x89PNG\r\n\x1a\n").then(|| format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(&bytes)))
}

/// The Minecraft version and loader variant of the Lumora Client an instance uses; none without Lumora.
fn lumora_need(i: &instances::Instance) -> Option<(String, Option<String>)> {
    let mc = i.minecraft_version.clone();
    match i.kind() {
        instances::Kind::Lumora => Some((mc, None)),
        k => k.loader().filter(|_| i.lumora_client).map(|l| (mc, Some(l.lumora_variant().to_string()))),
    }
}

pub fn instance_id(profile: &str, lumora: bool) -> String {
    if lumora {
        profile.to_string()
    } else {
        format!("{profile}-vanilla")
    }
}

impl Game {
    pub fn new(bootstrap: LauncherPaths, http: reqwest::Client, bundled_dir: PathBuf) -> Self {
        Self {
            catalog: Catalog::load(Some(&bootstrap.catalog_changes())),
            bootstrap,
            http,
            bundled_dir,
            builds: std::sync::OnceLock::new(),
            os: Os::current(),
            preparing: Mutex::new(None),
            running: Arc::new(Mutex::new(Vec::new())),
            stopped: Arc::new(Mutex::new(Default::default())),
            data_root: std::sync::OnceLock::new(),
            smoke_report: None,
        }
    }

    /// The settings (read fresh) and the data folder of this session.
    pub(crate) fn config(&self) -> (Config, LauncherPaths) {
        let mut config = Config::load(&self.bootstrap.config_file());
        let root = self.data_root.get_or_init(|| config::data_paths(&self.bootstrap, &mut config).root().to_path_buf());
        (config, LauncherPaths::new(root.clone()))
    }

    /// The installed Lumora builds, in the data folder of this session.
    pub fn builds(&self) -> &Arc<Builds> {
        self.builds.get_or_init(|| Arc::new(Builds::open(self.config().1.root(), &self.bundled_dir)))
    }

    /// What a Lumora build needs for the instances on the list: Minecraft versions, with the mod loader's variant.
    pub fn lumora_needs(&self) -> Vec<(String, Option<String>)> {
        let (mut config, paths) = self.config();
        let mut out: Vec<_> = self.instances(&paths).list(&mut config).iter().filter_map(lumora_need).collect();
        out.sort();
        out.dedup();
        out
    }

    /// The settings file and the launcher folder it lives in (accounts, settings), not the data folder.
    pub(crate) fn bootstrap(&self) -> &LauncherPaths {
        &self.bootstrap
    }

    pub(crate) fn catalog(&self) -> &Catalog {
        &self.catalog
    }

    fn instances<'a>(&'a self, paths: &'a LauncherPaths) -> instances::Instances<'a> {
        instances::Instances { paths, catalog: &self.catalog }
    }

    /// The first five servers of the selected instance's game folder (Quick Play), none when switched off.
    pub fn quick_play_servers(&self) -> Vec<QuickPlayServer> {
        let (config, paths) = self.config();
        if !config.quick_play() {
            return Vec::new();
        }
        let inst = self.instances(&paths);
        let layout = inst.layout(&config, &inst.selected(&config));
        crate::nbt::servers(&layout.game_dir)
            .into_iter()
            .take(5)
            .map(|s| QuickPlayServer { icon: s.icon_png_base64.as_deref().and_then(png_data_url), name: s.name, address: s.address })
            .collect()
    }

    pub fn appearance(&self) -> config::Appearance {
        Config::load(&self.bootstrap.config_file()).appearance()
    }

    fn info(&self, inst: &instances::Instances, config: &Config, i: &instances::Instance, stats: &std::collections::BTreeMap<String, stats::Entry>) -> instances::InstanceInfo {
        let layout = inst.layout(config, i);
        instances::InstanceInfo::of(i, stats, Some(&layout.game_dir))
    }

    /// The selected instance (the play button's target).
    pub fn selection(&self) -> Selection {
        let (config, paths) = self.config();
        let inst = self.instances(&paths);
        let stats = stats::all(&paths.play_stats());
        Selection { selected: self.info(&inst, &config, &inst.selected(&config), &stats), multiple_instances: config.multiple_instances() }
    }

    /// All instances on the list (built-in ones first, then own ones by name).
    pub fn instance_list(&self) -> Vec<instances::InstanceInfo> {
        let (mut config, paths) = self.config();
        let inst = self.instances(&paths);
        let stats = stats::all(&paths.play_stats());
        inst.list(&mut config).iter().map(|i| self.info(&inst, &config, i, &stats)).collect()
    }

    /// Makes the instance with `key` the selected one.
    pub fn select(&self, key: &str) -> GResult<()> {
        let (mut config, paths) = self.config();
        let Some(i) = self.instances(&paths).find(key) else { error::bail!("Unknown instance {key}") };
        instances::select(&mut config, &i);
        config.save()?;
        Ok(())
    }

    fn info_of(&self, i: &instances::Instance) -> instances::InstanceInfo {
        let (config, paths) = self.config();
        let inst = self.instances(&paths);
        self.info(&inst, &config, i, &stats::all(&paths.play_stats()))
    }

    fn own(&self, key: &str) -> GResult<instances::Instance> {
        let (_, paths) = self.config();
        self.instances(&paths).find(key).ok_or_else(|| GameError::new("instances.error.missing", &[&key]))
    }

    pub fn is_playing(&self) -> bool {
        !self.running().is_empty()
    }

    fn is_running(&self, key: &str) -> bool {
        self.running().iter().any(|g| g.instance_id == key)
    }

    /// Built-in instances that can still be added to the list (Lumora / Vanilla of each version).
    pub fn instances_addable(&self) -> Vec<instances::InstanceInfo> {
        let (mut config, paths) = self.config();
        let inst = self.instances(&paths);
        let stats = stats::all(&paths.play_stats());
        inst.addable_built_ins(&mut config).iter().map(|i| self.info(&inst, &config, i, &stats)).collect()
    }

    pub fn instance_add_built_in(&self, profile: &str, lumora: bool) -> GResult<instances::InstanceInfo> {
        let (mut config, paths) = self.config();
        let i = self.instances(&paths).add_built_in(&mut config, profile, lumora)?;
        config.save()?;
        Ok(self.info_of(&i))
    }

    /// Takes a built-in instance off the list (its folders stay). If it was selected, the next listed instance is.
    pub fn instance_remove_built_in(&self, key: &str) -> GResult<()> {
        let (mut config, paths) = self.config();
        let i = self.own(key)?;
        let inst = self.instances(&paths);
        let was_selected = instances::selected_key(&config) == key;
        inst.remove_built_in(&mut config, &i);
        if was_selected {
            if let Some(next) = inst.list(&mut config).into_iter().find(|o| o.key() != key) {
                instances::select(&mut config, &next);
            }
        }
        config.save()?;
        Ok(())
    }

    pub fn instance_create(&self, spec: &instances::Instance) -> GResult<instances::InstanceInfo> {
        let (_, paths) = self.config();
        let i = self.instances(&paths).create(spec)?;
        Ok(self.info_of(&i))
    }

    pub fn instance_rename(&self, key: &str, name: &str) -> GResult<instances::InstanceInfo> {
        let (_, paths) = self.config();
        let i = self.instances(&paths).rename(&self.own(key)?, name)?;
        Ok(self.info_of(&i))
    }

    /// Saves the settings a player can change on an own instance (everything but id, folder and origin).
    pub fn instance_update(&self, key: &str, changes: &instances::Instance) -> GResult<instances::InstanceInfo> {
        let (_, paths) = self.config();
        let mut i = self.own(key)?;
        if i.built_in {
            return Err(GameError::new("instances.error.builtin", &[]));
        }
        if (changes.kind != i.kind || changes.minecraft_version != i.minecraft_version) && self.is_running(key) {
            return Err(GameError::new("instances.error.running", &[]));
        }
        i.name = changes.name.trim().to_string();
        i.kind = changes.kind.clone();
        i.minecraft_version = changes.minecraft_version.clone();
        i.loader_version = changes.loader_version.clone();
        i.loader_pinned = changes.loader_pinned;
        i.lumora_client = changes.lumora_client;
        i.java_path = changes.java_path.clone().filter(|j| !j.trim().is_empty());
        i.min_memory_mb = changes.min_memory_mb;
        i.max_memory_mb = changes.max_memory_mb;
        i.window_width = changes.window_width;
        i.window_height = changes.window_height;
        i.jvm_args = changes.jvm_args.iter().map(|a| a.trim().to_string()).filter(|a| !a.is_empty()).collect();
        i.group = changes.group.clone().map(|g| g.trim().to_string()).filter(|g| !g.is_empty());
        self.instances(&paths).save(&mut i)?;
        Ok(self.info_of(&i))
    }

    pub fn instance_duplicate(&self, key: &str, name: &str) -> GResult<instances::InstanceInfo> {
        let (config, paths) = self.config();
        let i = self.instances(&paths).duplicate(&config, &self.own(key)?, name)?;
        Ok(self.info_of(&i))
    }

    /// Deletes an own instance for good (the UI asks first); a selected one falls back to the default selection.
    pub fn instance_delete(&self, key: &str) -> GResult<()> {
        if self.is_running(key) {
            return Err(GameError::new("instances.error.running", &[]));
        }
        let (mut config, paths) = self.config();
        self.instances(&paths).delete(&self.own(key)?)?;
        if config.selected_instance().as_deref() == Some(key) {
            config.set("selectedInstance", Value::Null);
            config.save()?;
        }
        Ok(())
    }

    pub fn instance_set_icon(&self, key: &str, image: &std::path::Path) -> GResult<instances::InstanceInfo> {
        let (_, paths) = self.config();
        let i = self.instances(&paths).set_icon(&self.own(key)?, image)?;
        Ok(self.info_of(&i))
    }

    /// Game folder of an instance (saves, mods, options), created when missing so it can be opened.
    pub fn instance_game_dir(&self, key: &str) -> GResult<std::path::PathBuf> {
        let (config, paths) = self.config();
        let inst = self.instances(&paths);
        let dir = inst.layout(&config, &self.own(key)?).game_dir;
        std::fs::create_dir_all(&dir)?;
        Ok(dir)
    }

    /// Game folder of the selected instance (Diagnose › Spielordner), created when missing.
    pub fn selected_game_dir(&self) -> GResult<std::path::PathBuf> {
        let (config, paths) = self.config();
        let inst = self.instances(&paths);
        let dir = inst.layout(&config, &inst.selected(&config)).game_dir;
        std::fs::create_dir_all(&dir)?;
        Ok(dir)
    }

    /// Every instance on the list with its game folder and the jar names that belong to Lumora (crash page).
    pub fn crash_targets(&self) -> Vec<crate::crash::Target> {
        let (mut config, paths) = self.config();
        let inst = self.instances(&paths);
        inst.list(&mut config)
            .iter()
            .map(|i| {
                let core_files = match (&i.profile_id, i.lumora_client) {
                    (Some(p), true) => self
                        .catalog
                        .profile(p)
                        .map(|p| self.catalog.profile_artifacts(p).into_iter().map(|a| a.file_name.clone()).collect())
                        .unwrap_or_default(),
                    _ => Default::default(),
                };
                crate::crash::Target {
                    key: i.key(),
                    name: i.name.clone(),
                    minecraft_version: i.minecraft_version.clone(),
                    game_dir: inst.layout(&config, i).game_dir,
                    core_files,
                }
            })
            .collect()
    }

    /// What the content pages need of an instance: kind, Minecraft version and folders (created when missing).
    pub fn content_target(&self, key: &str) -> GResult<ContentTarget> {
        let (config, paths) = self.config();
        let i = self.own(key)?;
        let layout = self.instances(&paths).layout(&config, &i);
        std::fs::create_dir_all(&layout.game_dir)?;
        Ok(ContentTarget {
            name: i.name.clone(),
            kind: i.kind(),
            mc: i.minecraft_version.clone(),
            addons_dir: layout.lumora_dir.join("addons"),
            game_dir: layout.game_dir,
        })
    }

    /// View, card size, category chips, favourites and recent searches of the Discover page.
    pub fn discover_settings(&self) -> DiscoverSettings {
        let (config, _) = self.config();
        let (view, card_size, show_categories) = config.discover_view();
        DiscoverSettings { view, card_size, show_categories, favorites: config.favorite_projects(), recent_searches: config.recent_searches() }
    }

    pub fn set_discover_view(&self, view: &str, card_size: u32) -> GResult<DiscoverSettings> {
        if !["grid", "list", "compact"].contains(&view) {
            return Err(GameError::plain(format!("unknown view {view}")));
        }
        let (mut config, _) = self.config();
        config.set("discoverView", view);
        config.set("discoverCardSize", card_size.clamp(1, 3));
        config.save()?;
        Ok(self.discover_settings())
    }

    /// Marks or unmarks a project (`platform:id`) as favourite; the newest first.
    pub fn toggle_favorite(&self, key: &str) -> GResult<DiscoverSettings> {
        let (mut config, _) = self.config();
        let mut favs = config.favorite_projects();
        if let Some(i) = favs.iter().position(|f| f == key) {
            favs.remove(i);
        } else {
            favs.insert(0, key.to_string());
        }
        config.set("favoriteProjects", &favs);
        config.save()?;
        Ok(self.discover_settings())
    }

    /// Remembers a search (at least two characters, ten at most); `None` clears the list.
    pub fn remember_search(&self, text: Option<&str>) -> GResult<DiscoverSettings> {
        let (mut config, _) = self.config();
        let mut recent = config.recent_searches();
        match text.map(str::trim) {
            Some(s) if s.chars().count() >= 2 && s.chars().count() <= 100 => {
                recent.retain(|r| !r.eq_ignore_ascii_case(s));
                recent.insert(0, s.to_string());
                recent.truncate(10);
            }
            Some(_) => return Ok(self.discover_settings()),
            None => recent.clear(),
        }
        config.set("recentSearches", &recent);
        config.save()?;
        Ok(self.discover_settings())
    }

    /// Parallel downloads (Einstellungen › Downloads).
    pub fn parallel_downloads(&self) -> usize {
        self.config().0.parallel_downloads()
    }

    /// True while a game runs from this instance's game folder.
    pub fn game_running_in(&self, game_dir: &std::path::Path) -> bool {
        instances::running(game_dir)
    }

    /// Sort ("recent", "name", "version", "loader") and view ("grid", "list") of the instances page.
    pub fn instances_view(&self) -> (String, String, (u32, u32)) {
        let (config, _) = self.config();
        (config.instances_sort(), config.instances_view(), (config.max_memory_mb(), config.min_memory_mb()))
    }

    pub fn set_instances_view(&self, sort: &str, view: &str) -> GResult<()> {
        let (mut config, _) = self.config();
        if ["recent", "name", "version", "loader"].contains(&sort) {
            config.set("instancesSort", sort);
        }
        if ["grid", "list"].contains(&view) {
            config.set("instancesView", view);
        }
        config.save()?;
        Ok(())
    }

    /// Game folder choice of a built-in instance (standard / own folder, shared Lumora settings) and where that leads.
    pub fn folder_choice(&self, key: &str) -> GResult<FolderChoice> {
        let (config, paths) = self.config();
        let i = self.own(key)?;
        if !i.built_in {
            return Err(GameError::new("instances.error.builtin", &[]));
        }
        let c = config.instance_choice(&i.id);
        let l = launch::Layout::of(&paths, &config, &i.id);
        Ok(FolderChoice {
            own: c.own,
            shared_settings: c.shared_settings,
            game_dir: l.game_dir.display().to_string(),
            config_dir: l.lumora_dir.join("config").display().to_string(),
        })
    }

    /// Stores a built-in instance's game folder choice; its Lumora settings come along into a new, empty settings
    /// folder. Not while a game runs (its files are in use).
    pub fn set_folder_choice(&self, key: &str, own: bool, shared: bool) -> GResult<FolderChoice> {
        let (mut config, paths) = self.config();
        let i = self.own(key)?;
        if !i.built_in {
            return Err(GameError::new("instances.error.builtin", &[]));
        }
        let before = config.instance_choice(&i.id);
        if before.own != own || before.shared_settings != shared {
            if !self.running().is_empty() {
                return Err(GameError::new("instance.game_running", &[]));
            }
            let from = launch::Layout::of(&paths, &config, &i.id);
            config.set_instance_choice(&i.id, config::InstanceChoice { own, shared_settings: shared });
            config.save()?;
            let to = launch::Layout::of(&paths, &config, &i.id);
            match launch::carry_settings(&from, &to) {
                Ok(copied) => log::info!("Instance {}: {}{}{}", i.id, if own { "own" } else { "standard" }, if shared { ", shared settings" } else { ", own settings" }, if copied.is_empty() { String::new() } else { format!(", copied {copied:?}") }),
                Err(e) => log::warn!("Could not carry the Lumora settings of {}: {e}", i.id),
            }
        }
        self.folder_choice(key)
    }

    fn metadata_downloader(&self) -> Downloader {
        let (config, _) = self.config();
        Downloader::new(self.http.clone(), config.parallel_downloads(), CancellationToken::new())
    }

    /// Minecraft versions for a new instance (releases, snapshots too if asked), newest first.
    /// Minecraft versions, newest first; with a loader only those it exists for (Quilt from 1.14, NeoForge from 1.20.1).
    pub async fn game_versions(&self, snapshots: bool, loader: Option<&str>) -> GResult<Vec<mojang::GameVersion>> {
        let (_, paths) = self.config();
        let mut list = mojang::game_versions(&self.metadata_downloader(), &paths.versions(), snapshots).await?;
        if let Some(kind) = loader.and_then(loader::Kind::of) {
            list.retain(|v| kind.supports(&v.id));
        }
        Ok(list)
    }

    /// Versions of a mod loader for a Minecraft version, newest first (the recommended one is marked).
    pub async fn loader_versions(&self, loader: &str, mc: &str) -> GResult<Vec<loader::LoaderVersion>> {
        let Some(kind) = loader::Kind::of(loader) else { return Err(GameError::new("loader.error.unknown", &[&loader])) };
        if !kind.supports(mc) {
            return Ok(Vec::new());
        }
        let (_, paths) = self.config();
        loader::versions(&self.metadata_downloader(), &paths.versions(), kind, mc).await
    }

    /// Minecraft versions the Lumora Client runs on (Lumora kind, "with Lumora" next to a loader).
    pub fn lumora_versions(&self) -> Vec<LumoraVersion> {
        let mut out: Vec<LumoraVersion> = Vec::new();
        for p in &self.catalog.profiles {
            if !out.iter().any(|v| v.minecraft_version == p.minecraft_version) {
                out.push(LumoraVersion { minecraft_version: p.minecraft_version.clone(), profile: p.id.clone() });
            }
        }
        out
    }

    /// Whether the current build has the Lumora Client for this mod loader and Minecraft version.
    pub fn lumora_on_loader(&self, loader: &str, mc: &str) -> bool {
        loader::Kind::of(loader).is_some_and(|k| self.builds().current(&self.config().0).open().is_ok_and(|b| b.contains(&install::variant_jar_name(mc, k.lumora_variant()))))
    }

    /// The profile whose resource packs the selected instance uses: Lumora in a game folder of its own.
    pub(crate) fn pack_profile(&self) -> Option<&catalog::Profile> {
        let (config, paths) = self.config();
        let inst = self.instances(&paths);
        let i = inst.selected(&config);
        if i.kind() != instances::Kind::Lumora || !inst.layout(&config, &i).own() {
            return None;
        }
        self.catalog.profiles.iter().find(|p| p.minecraft_version == i.minecraft_version)
    }

    /// A game is being installed or started.
    pub fn is_preparing(&self) -> bool {
        self.preparing.lock().unwrap_or_else(|e| e.into_inner()).is_some()
    }

    pub fn running(&self) -> Vec<RunningGame> {
        self.running.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn cancel(&self) {
        if let Some(c) = self.preparing.lock().unwrap_or_else(|e| e.into_inner()).as_ref() {
            c.cancel();
        }
    }

    pub fn stop(&self, pid: u32) {
        if self.running().iter().any(|g| g.pid == pid) {
            log::info!("Stopping the game (PID {pid}) on request");
            self.stopped.lock().unwrap_or_else(|e| e.into_inner()).insert(pid);
            process::stop(pid);
        }
    }

    /// The system Minecraft `mc` runs as (on Apple Silicon possibly an Intel one); an error if it cannot run here.
    async fn os_for(&self, dl: &Downloader, paths: &LauncherPaths, mc: &str, java_path: Option<&str>, config: &Config) -> GResult<Os> {
        if !self.os.apple_silicon() {
            return Ok(self.os.clone());
        }
        let own_java = java_path.map(str::trim).filter(|j| !j.is_empty()).map(PathBuf::from).or_else(|| config.java_path().map(PathBuf::from));
        java::os_for(&self.os, &mojang::vanilla(dl, &paths.versions(), mc).await?, own_java.as_deref()).await
    }

    /// Downloads and checks everything of a built-in Lumora instance without starting it; the Java it would use.
    pub async fn install_only(&self, profile: &str, repair: bool, emit: Emit) -> GResult<PathBuf> {
        let (config, paths) = self.config();
        let Some(p) = self.catalog.profile(profile) else { error::bail!("Unknown profile {profile}") };
        let inst = self.instances(&paths);
        let Some(instance) = inst.find(profile) else { error::bail!("Unknown instance {profile}") };
        let dl = Downloader::new(self.http.clone(), config.parallel_downloads(), CancellationToken::new());
        let report: install::Report = Arc::new(move |s: Option<String>, _, _| {
            if let Some(stage) = s {
                emit(PlayEvent { state: "preparing", stage, ..Default::default() });
            }
        });
        let used = self.builds().for_start(&config, Some((p.minecraft_version.clone(), None)), &report, dl.cancel_token()).await?;
        let os = self.os_for(&dl, &paths, &p.minecraft_version, None, &config).await?;
        let installer = install::Install { paths: &paths, dl: &dl, catalog: &self.catalog, lumora: &used.source, os: &os, report };
        Ok(installer.prepare(p, true, inst.layout(&config, &instance), None, &config, repair).await?.java)
    }

    /// Prepares and starts the game; resolves once the process runs (its end arrives as an `exited` event).
    /// `session` gives the player's identity with a fresh token; it is asked after the installation, as in Java.
    pub async fn play<F, Fut>(&self, key: &str, repair: bool, quick_play: Option<launch::QuickPlay>, emit: Emit, session: F) -> GResult<u32>
    where
        F: FnOnce() -> Fut,
        Fut: Future<Output = GResult<Identity>>,
    {
        let cancel = CancellationToken::new();
        {
            let mut slot = self.preparing.lock().unwrap_or_else(|e| e.into_inner());
            if slot.is_some() {
                return Err(GameError::new("play.preparing", &[]));
            }
            *slot = Some(cancel.clone());
        }
        let id = key.to_string();
        // every step also goes to the live log of this start
        let log = crate::livelog::begin(key);
        let emit: Emit = Arc::new(move |e| {
            crate::livelog::event(log, &e);
            emit(e);
        });
        let result = self.play_inner(key, repair, quick_play, emit.clone(), session, cancel.clone(), log).await;
        *self.preparing.lock().unwrap_or_else(|e| e.into_inner()) = None;
        if result.is_err() && cancel.is_cancelled() {
            // the player's own decision is no failed start
            log::info!("Start of {id} cancelled");
            emit(PlayEvent { instance_id: id, state: "cancelled", stage: t("content.cancelled", &[]), ..Default::default() });
        } else if let Err(e) = &result {
            log::warn!("Start of {id} failed: {e}");
            emit(PlayEvent { instance_id: id, state: "failed", error: Some((e.key.to_string(), e.args.clone())), ..Default::default() });
        }
        result
    }

    #[allow(clippy::too_many_arguments)]
    async fn play_inner<F, Fut>(&self, id: &str, repair: bool, quick_play: Option<launch::QuickPlay>, emit: Emit, session: F, cancel: CancellationToken, log: u64) -> GResult<u32>
    where
        F: FnOnce() -> Fut,
        Fut: Future<Output = GResult<Identity>>,
    {
        let (config, paths) = self.config();
        let inst = self.instances(&paths);
        let Some(instance) = inst.find(id) else { error::bail!("Unknown instance {id}") };
        if !self.running().is_empty() && !config.multiple_instances() {
            return Err(GameError::new("play.already_running", &[]));
        }
        let event = |state: &'static str, stage: String| PlayEvent { instance_id: id.to_string(), state, stage, fraction: -1.0, ..Default::default() };
        emit(event("preparing", t("play.status.checking", &[])));
        let report: install::Report = {
            let (emit, id) = (emit.clone(), id.to_string());
            let stage = Arc::new(Mutex::new(String::new()));
            Arc::new(move |s: Option<String>, fraction: f64, detail: String| {
                let mut cur = stage.lock().unwrap_or_else(|e| e.into_inner());
                if let Some(s) = s {
                    *cur = s;
                }
                emit(PlayEvent { instance_id: id.clone(), state: "preparing", stage: cur.clone(), fraction, detail, ..Default::default() });
            })
        };
        let dl = Downloader::new(self.http.clone(), config.parallel_downloads(), cancel);
        let mut layout = inst.layout(&config, &instance);
        let used = self.builds().for_start(&config, lumora_need(&instance), &report, dl.cancel_token()).await?;
        layout.lumora_dir = self.builds().data_dir(&config, &used, &layout.lumora_dir)?;
        let mc = instance.minecraft_version.as_str();
        // built-in instances have no Java of their own
        let java_path = instance.java_path.as_deref().filter(|_| !instance.built_in);
        let os = self.os_for(&dl, &paths, mc, java_path, &config).await?;
        let installer = install::Install { paths: &paths, dl: &dl, catalog: &self.catalog, lumora: &used.source, os: &os, report };
        let lumora_profile = || self.catalog.profiles.iter().find(|p| p.minecraft_version == mc);
        let mut extra_props = Vec::new();
        let (prepared, lumora) = match instance.kind() {
            _ if instance.built_in => {
                let Some(profile) = instance.profile_id.as_deref().and_then(|p| self.catalog.profile(p)) else { error::bail!("Unknown profile of {id}") };
                let lumora = instance.kind() == instances::Kind::Lumora;
                (installer.prepare(profile, lumora, layout, None, &config, repair).await?, lumora)
            }
            instances::Kind::Lumora => {
                let Some(profile) = lumora_profile() else { return Err(GameError::new("instances.error.lumora_version", &[&mc])) };
                (installer.prepare(profile, true, layout, java_path, &config, repair).await?, true)
            }
            kind => {
                // the Lumora Client next to the mod loader, with the Java of its Lumora version
                let loader = kind.loader();
                let with_lumora = loader.filter(|l| instance.lumora_client && installer.has_lumora_for(*l, mc)).and(lumora_profile());
                let component = with_lumora.and_then(|p| p.java_component.as_deref());
                let p = installer.prepare_game(mc, loader, instance.loader_version.as_deref(), layout, java_path, &config, repair, component).await?;
                if let Some(l) = loader {
                    let jar = if with_lumora.is_some() { Some(installer.lumora_for(l, mc)?) } else { None };
                    extra_props = install::lumora_addon(&p.layout.game_dir, l, jar.as_deref())?;
                }
                (p, with_lumora.is_some())
            }
        };

        let slot = process::lock(&prepared.layout.game_dir, config.multiple_instances())?;
        if let Err(e) = launch::apply_graphics_backend(&prepared.layout.game_dir, &prepared.minecraft_version, &config.graphics_backend()) {
            log::warn!("Could not set the graphics backend: {e}");
        }
        if lumora {
            launch::seed_theme(&prepared.layout.lumora_dir, &config);
        }

        emit(event("signing_in", t("play.status.signing_in", &[])));
        let identity = session().await?;
        let history = (self.smoke_report.is_none() && config.bool_or("connectionHistory", true)).then(|| Arc::new(crate::history::History::new(paths.root())));
        if let Some(h) = &history {
            h.record("GAME_START", &identity.uuid, &identity.username, id);
        }

        emit(event("launching", t("play.status.launching", &[])));
        let layout = &prepared.layout;
        let diagnostics = paths.root().join("diagnostics");
        let abs = |p: &std::path::Path| std::path::absolute(p).unwrap_or_else(|_| p.to_path_buf()).display().to_string();
        let mut props = vec![
            format!("-Dlumora.launcher.version={}", crate::VERSION),
            format!("-Dlumora.profile={id}"),
            format!("-Dlumora.dir={}", abs(&layout.lumora_dir)),
            format!("-Dlumora.instanceDir={}", abs(&layout.version_dir)),
        ];
        if config.hang_dump() {
            props.push("-Dlumora.hangDump=true".into());
        }
        props.push(format!("-Dlumora.diagnosticsDir={}", abs(&diagnostics)));
        props.push(format!("-Dlumora.socialDir={}", abs(&crate::social::notes_dir(paths.root()))));
        // the game reports menu / singleplayer / server there; a stale file of the last run goes first
        let status_file = layout.status_file(&slot.suffix());
        let _ = std::fs::remove_file(&status_file);
        props.push(format!("-Dlumora.statusFile={}", abs(&status_file)));
        if let Some(report) = &self.smoke_report {
            props.push(format!("-Dlumora.smokeTest={}", abs(report)));
        }
        props.extend(extra_props);
        props.push(format!("-Dlumora.social.shareServer={}", config.social_share_server()));
        let mut library = false;
        if lumora {
            if let Ok(b) = used.source.open() {
                props.extend(bundled::builtin_addons_prop(&b, &layout.lumora_dir));
                let native = bundled::native_props(&b, &layout.lumora_dir, self.running().is_empty());
                library = !native.is_empty();
                props.extend(native);
            }
        }
        // the keys of the account that starts, whichever is active by now
        let keys = lumora.then(|| crate::e2ee::files::for_game(paths.root(), &identity.uuid, library)).flatten();
        if let Some(k) = &keys {
            props.push(format!("-Dlumora.e2ee.dir={}", abs(&k.dir)));
            props.push("-Dlumora.e2ee.keys=stdin".into());
        }
        let mut jvm = config.extra_jvm_args();
        jvm.extend(instance.jvm_args.iter().cloned());
        jvm.extend(launch::option_jvm_args(&config, &diagnostics));
        let max_memory = instance.max_memory_mb.unwrap_or(config.max_memory_mb());
        let window = match (instance.window_width.or(config.window_size().map(|w| w.0)), instance.window_height.or(config.window_size().map(|w| w.1))) {
            (Some(w), Some(h)) if w > 0 && h > 0 => Some((w, h)),
            _ => None,
        };
        let mut cmd = launch::build(
            &launch::Request {
                version: &prepared.version,
                java: &prepared.java,
                libraries: &paths.libraries(),
                client_jar: &prepared.client_jar,
                assets: &paths.assets(),
                game_dir: &layout.game_dir,
                natives: &layout.natives_dir(),
                logging_config: prepared.logging_config.as_deref(),
                identity: &identity,
                min_memory_mb: max_memory.min(instance.min_memory_mb.unwrap_or(config.min_memory_mb())),
                max_memory_mb: max_memory,
                extra_jvm_args: jvm,
                window,
                system_properties: props,
                loader: prepared.loader.as_ref(),
                quick_play: quick_play.as_ref(),
            },
            &os,
        );
        if config.force_fullscreen() {
            cmd.push("--fullscreen".into());
        }
        log::info!(
            "Launching{}: {}",
            if slot.number > 1 { format!(" (run {})", slot.number) } else { String::new() },
            launch::redact_command(&cmd, &identity.access_token)
        );
        let redactor = Arc::new(process::Redactor::new(vec![identity.access_token.clone()]));
        // the masked game output also goes to the live log
        // and server joins go to the connection history (Konto › Verlauf)
        let (player, instance_key) = (identity.username.clone(), id.to_string());
        let on_line: Arc<dyn Fn(String) + Send + Sync> = Arc::new(move |line| {
            if let Some(h) = &history {
                if let Some(server) = crate::history::server_from_log(&line) {
                    h.record_server(&server, &player, &instance_key);
                }
            }
            crate::livelog::output(log, &line);
        });
        let input = keys.as_ref().and_then(|k| k.input.as_ref()).map(|k| k.as_slice());
        let started = process::start(&cmd, &layout.game_dir, &slot, &config.environment(), input, redactor, on_line)?;
        drop(cmd);
        let pid = started.pid;
        log::info!("Minecraft started (PID {pid})");
        self.running.lock().unwrap_or_else(|e| e.into_inner()).push(RunningGame {
            instance_id: id.to_string(),
            pid,
            status_file: status_file.clone(),
            started: stats::now_millis() as i64,
            minecraft_version: instance.minecraft_version.clone(),
            label: instance.kind().label(),
            build: used.build.clone(),
        });
        drop(keys);
        emit(PlayEvent {
            instance_id: id.to_string(),
            state: "running",
            stage: t("play.status.running", &[&pid.to_string()]),
            pid: Some(pid),
            output_log: Some(started.output_log.display().to_string()),
            ..Default::default()
        });
        let (running, stopped, game_dir, id) = (self.running.clone(), self.stopped.clone(), layout.game_dir.clone(), id.to_string());
        let (stats_file, started_at) = (paths.play_stats(), stats::now_millis());
        let record = self.smoke_report.is_none();
        let builds = self.builds().clone();
        tokio::spawn(async move {
            let mut exit = process::wait(started, slot, game_dir.clone()).await;
            if record {
                stats::record(&stats_file, &id, started_at);
            }
            running.lock().unwrap_or_else(|e| e.into_inner()).retain(|g| g.pid != pid);
            let by_player = stopped.lock().unwrap_or_else(|e| e.into_inner()).remove(&pid);
            let ok = exit.code == 0 || by_player;
            // the game writes the status file once its menu is there; a game the player ended is no failed start
            let fallback = used.build.as_ref().and_then(|b| builds.ended(b, ok || status_file.is_file()));
            if !ok && exit.crash_report.is_none() {
                // no crash report from Minecraft: keep the end of the output so the crash page can show it
                match crate::crash::record_exit(&game_dir, &id, exit.code, &exit.output_log) {
                    Ok(f) => exit.crash_report = Some(f),
                    Err(e) => log::warn!("Could not record crash: {e}"),
                }
            }
            emit(PlayEvent {
                instance_id: id,
                state: "exited",
                stage: if ok { t("play.status.exited", &[]) } else { t("play.status.exit_code", &[&exit.code.to_string()]) },
                pid: Some(pid),
                exit_code: Some(if ok { 0 } else { exit.code }),
                crash_report: exit.crash_report.filter(|_| !ok).map(|p| p.display().to_string()),
                output_log: Some(exit.output_log.display().to_string()),
                fallback,
                ..Default::default()
            });
        });
        Ok(pid)
    }
}
