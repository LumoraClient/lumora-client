//! All instances of the launcher, ported from the Java launcher's `Instance`, `InstanceKind` and `InstanceManager`:
//! the built-in Lumora instances (one per Lumora version, plus Vanilla where the player used it) and the player's own
//! instances below `custom-instances/<id>/instance.json`. Own instances are independent folders: an action on one never
//! touches another. Every write of `instance.json` is atomic and keeps fields this launcher does not know.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::sync::LazyLock;

use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use super::catalog::{Catalog, Profile};
use super::config::{Config, MAX_MEMORY_MB, MIN_MEMORY_MB};
use super::error::{GResult, GameError};
use super::launch::Layout;
use super::{instance_id, loader};
use crate::fsutil;
use crate::paths::LauncherPaths;

pub const FILE: &str = "instance.json";
pub const FORMAT: u32 = 1;
pub const MAX_NAME: usize = 64;
/// Prefix of the selection key of own instances (`custom:<id>`); built-in instances use their instance id.
pub const CUSTOM_PREFIX: &str = "custom:";

static ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[a-z0-9][a-z0-9-]{0,47}$").expect("valid regex"));
static MC_VERSION: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z._-]{1,32}$").expect("valid regex"));
static ICON: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^icon\.(png|jpg|jpeg)$").expect("valid regex"));
/// Left behind when an instance is copied: locks, logs and crash reports belong to the original's runs.
static COPY_SKIP: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^(?:(minecraft/)?(logs|crash-reports)(/.*)?|.*\.lumora-running[^/]*\.lock|(minecraft/)?\.lumora/status[^/]*\.json|\.natives(/.*)?)$")
        .expect("valid regex")
});
/// Worlds of the launcher's start and smoke tests (demo mode), not the player's.
const TEST_WORLDS: &[&str] = &["Lumora_SmokeTest", "Demo_World"];

/// What an instance starts: Lumora (client and addons, no mod loader), Vanilla, or Minecraft with a mod loader.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    Lumora,
    Vanilla,
    Loader(loader::Kind),
}

impl Kind {
    pub fn of(id: &str) -> Option<Self> {
        match id.to_lowercase().as_str() {
            "lumora" => Some(Kind::Lumora),
            "vanilla" => Some(Kind::Vanilla),
            other => loader::Kind::of(other).map(Kind::Loader),
        }
    }

    pub fn id(self) -> &'static str {
        match self {
            Kind::Lumora => "lumora",
            Kind::Vanilla => "vanilla",
            Kind::Loader(l) => l.id(),
        }
    }

    /// Product name (not translated).
    pub fn label(self) -> &'static str {
        match self {
            Kind::Lumora => "Lumora",
            Kind::Vanilla => "Vanilla",
            Kind::Loader(l) => l.display_name(),
        }
    }

    pub fn loader(self) -> Option<loader::Kind> {
        match self {
            Kind::Loader(l) => Some(l),
            _ => None,
        }
    }
}

/// One instance; the serialized fields are the `instance.json` format (null settings = as in the launcher settings).
#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Instance {
    #[serde(default)]
    pub format: u32,
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub kind: String,
    #[serde(default)]
    pub minecraft_version: String,
    /// Loader version; None = the loader's recommended version at start.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub loader_version: Option<String>,
    /// Keep `loader_version` even if a newer recommended one appears.
    #[serde(default)]
    pub loader_pinned: bool,
    /// Fabric/Quilt/Forge/NeoForge instances: also start the Lumora Client (only where Lumora supports the version).
    #[serde(default)]
    pub lumora_client: bool,
    /// Icon file name inside the instance folder (`icon.png`), None = generated icon.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub icon: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub java_path: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub min_memory_mb: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub max_memory_mb: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub window_width: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub window_height: Option<u32>,
    #[serde(default)]
    pub jvm_args: Vec<String>,
    /// Where it came from: None (created by hand), "mrpack", "modrinth", "curseforge", "import:<launcher>", "lumora".
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub source: Option<String>,
    /// Creator shown on the card (modpack author); None = created by the player.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub author: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub source_project: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub source_version: Option<String>,
    /// Free-form group name for the instance page.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub group: Option<String>,
    /// ISO-8601 creation time.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub created: Option<String>,
    /// Fields of newer launchers, written back unchanged.
    #[serde(flatten)]
    pub extra: Map<String, Value>,
    /// Built-in instance: the Lumora profile behind it.
    #[serde(skip)]
    pub profile_id: Option<String>,
    #[serde(skip)]
    pub built_in: bool,
    /// Own instances: the instance folder (instance.json, icon, minecraft/).
    #[serde(skip)]
    pub dir: Option<PathBuf>,
}

impl Instance {
    pub fn kind(&self) -> Kind {
        Kind::of(&self.kind).unwrap_or(Kind::Vanilla)
    }

    /// Selection key stored in the launcher settings.
    pub fn key(&self) -> String {
        if self.built_in {
            self.id.clone()
        } else {
            format!("{CUSTOM_PREFIX}{}", self.id)
        }
    }

    /// Game folder of an own instance (`--gameDir`).
    pub fn game_dir(&self) -> Option<PathBuf> {
        self.dir.as_ref().map(|d| d.join("minecraft"))
    }

    pub fn icon_file(&self) -> Option<PathBuf> {
        Some(self.dir.as_ref()?.join(self.icon.as_ref()?))
    }
}

/// What the UI shows of an instance (with its key, icon and play statistics).
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InstanceInfo {
    pub key: String,
    pub id: String,
    pub name: String,
    pub kind: String,
    pub kind_label: &'static str,
    pub minecraft_version: String,
    pub loader_version: Option<String>,
    pub loader_pinned: bool,
    pub lumora_client: bool,
    pub built_in: bool,
    pub profile_id: Option<String>,
    /// PNG/JPEG data URL of an own icon.
    pub icon: Option<String>,
    pub source: Option<String>,
    pub author: Option<String>,
    pub group: Option<String>,
    pub created: Option<String>,
    pub java_path: Option<String>,
    pub min_memory_mb: Option<u32>,
    pub max_memory_mb: Option<u32>,
    pub window_width: Option<u32>,
    pub window_height: Option<u32>,
    pub jvm_args: Vec<String>,
    /// Epoch ms of the last start, 0 = never.
    pub last_played: u64,
    pub play_seconds: u64,
    pub launches: u64,
    pub folder: Option<String>,
}

fn icon_data_url(file: &Path) -> Option<String> {
    use base64::Engine;
    let meta = std::fs::metadata(file).ok()?;
    if meta.len() > 2 * 1024 * 1024 {
        return None;
    }
    let bytes = std::fs::read(file).ok()?;
    let mime = if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        "image/png"
    } else if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        "image/jpeg"
    } else {
        return None;
    };
    Some(format!("data:{mime};base64,{}", base64::engine::general_purpose::STANDARD.encode(bytes)))
}

impl InstanceInfo {
    pub fn of(i: &Instance, stats: &BTreeMap<String, super::stats::Entry>, layout_dir: Option<&Path>) -> Self {
        let key = i.key();
        let s = stats.get(&key).copied().unwrap_or_default();
        Self {
            id: i.id.clone(),
            name: i.name.clone(),
            kind: i.kind().id().into(),
            kind_label: i.kind().label(),
            minecraft_version: i.minecraft_version.clone(),
            loader_version: i.loader_version.clone(),
            loader_pinned: i.loader_pinned,
            lumora_client: i.lumora_client,
            built_in: i.built_in,
            profile_id: i.profile_id.clone(),
            icon: i.icon_file().as_deref().and_then(icon_data_url),
            source: i.source.clone(),
            author: i.author.clone(),
            group: i.group.clone(),
            created: i.created.clone(),
            java_path: i.java_path.clone(),
            min_memory_mb: i.min_memory_mb,
            max_memory_mb: i.max_memory_mb,
            window_width: i.window_width,
            window_height: i.window_height,
            jvm_args: i.jvm_args.clone(),
            last_played: s.last_played,
            play_seconds: s.seconds,
            launches: s.launches,
            folder: layout_dir.map(|d| d.display().to_string()),
            key,
        }
    }
}

pub struct Instances<'a> {
    pub paths: &'a LauncherPaths,
    pub catalog: &'a Catalog,
}

fn err(key: &'static str) -> GameError {
    GameError::new(key, &[])
}

impl Instances<'_> {
    fn root(&self) -> PathBuf {
        self.paths.custom_instances()
    }

    // ---------------------------------------------------------------- listing

    /// Built-in instances first (in the order of the Lumora versions), then own instances by name.
    pub fn list(&self, config: &mut Config) -> Vec<Instance> {
        let mut out = self.built_ins(config);
        out.extend(self.own());
        out
    }

    /// The built-in instances on the list, plus the selected one so the play button's target is always listed.
    pub fn built_ins(&self, config: &mut Config) -> Vec<Instance> {
        let added = self.added(config);
        let selected = selected_key(config);
        let mut out = Vec::new();
        for p in &self.catalog.profiles {
            for lumora in [true, false] {
                let id = instance_id(&p.id, lumora);
                if added.contains(&id) || id == selected {
                    out.push(built_in(p, lumora));
                }
            }
        }
        out
    }

    /// Built-in instances that can still be added, newest version first.
    pub fn addable_built_ins(&self, config: &mut Config) -> Vec<Instance> {
        let listed: Vec<String> = self.built_ins(config).into_iter().map(|i| i.id).collect();
        let mut out = Vec::new();
        for p in &self.catalog.profiles {
            for lumora in [true, false] {
                if !listed.contains(&instance_id(&p.id, lumora)) {
                    out.push(built_in(p, lumora));
                }
            }
        }
        out
    }

    /// Adds a built-in instance (Lumora or Vanilla of one version) to the list.
    pub fn add_built_in(&self, config: &mut Config, profile_id: &str, lumora: bool) -> GResult<Instance> {
        let p = self.catalog.profile(profile_id).ok_or_else(|| err("instances.error.version"))?;
        let id = instance_id(&p.id, lumora);
        let mut added = self.added(config);
        if !added.contains(&id) {
            added.push(id);
            config.set("addedInstances", &added);
        }
        Ok(built_in(p, lumora))
    }

    /// Takes a built-in instance off the list; its folders and worlds stay untouched.
    pub fn remove_built_in(&self, config: &mut Config, i: &Instance) {
        if i.built_in {
            let mut added = self.added(config);
            added.retain(|a| *a != i.id);
            config.set("addedInstances", &added);
        }
    }

    /// The added built-in ids. The first time: the selected version and the versions with an own game folder that
    /// holds worlds (they are not in the shared folder, so they must stay reachable).
    fn added(&self, config: &mut Config) -> Vec<String> {
        if let Some(a) = config.added_instances() {
            return a;
        }
        let mut used = vec![selected_key(config)];
        for p in &self.catalog.profiles {
            for lumora in [true, false] {
                let id = instance_id(&p.id, lumora);
                if config.instance_choice(&id).own && has_worlds(&Layout::of(self.paths, config, &id).game_dir) && !used.contains(&id) {
                    used.push(id);
                }
            }
        }
        config.set("addedInstances", &used);
        if let Err(e) = config.save() {
            log::warn!("Could not save the settings: {e}");
        }
        used
    }

    /// Own instances, sorted by name. Unreadable folders are skipped with a log entry, never deleted.
    pub fn own(&self) -> Vec<Instance> {
        let mut out = Vec::new();
        let Ok(dirs) = std::fs::read_dir(self.root()) else { return out };
        let mut dirs: Vec<PathBuf> = dirs.flatten().map(|d| d.path()).collect();
        dirs.sort();
        for d in dirs {
            let name = d.file_name().unwrap_or_default().to_string_lossy().to_string();
            if !d.join(FILE).is_file() || !ID.is_match(&name) {
                continue;
            }
            match read(&d) {
                Ok(i) => out.push(i),
                Err(e) => log::warn!("Instance {name} unreadable: {e}"),
            }
        }
        out.sort_by_key(|i| i.name.to_lowercase());
        out
    }

    pub fn find(&self, key: &str) -> Option<Instance> {
        if let Some(id) = key.strip_prefix(CUSTOM_PREFIX) {
            if !ID.is_match(id) {
                return None;
            }
            let dir = self.root().join(id);
            if !dir.join(FILE).is_file() {
                return None;
            }
            return read(&dir).inspect_err(|e| log::warn!("Instance {id} unreadable: {e}")).ok();
        }
        for p in &self.catalog.profiles {
            for lumora in [true, false] {
                if instance_id(&p.id, lumora) == key {
                    return Some(built_in(p, lumora));
                }
            }
        }
        None
    }

    /// The selected instance: `selectedInstance`, else the built-in one of the selected version.
    pub fn selected(&self, config: &Config) -> Instance {
        if let Some(i) = config.selected_instance().and_then(|k| self.find(&k)) {
            return i;
        }
        let p = config
            .selected_profile()
            .and_then(|id| self.catalog.profile(&id))
            .or_else(|| self.catalog.profile(&self.catalog.default_profile))
            .or_else(|| self.catalog.profiles.first())
            .expect("the catalog lists at least one profile");
        built_in(p, config.selected_flavor() != "vanilla")
    }

    /// Folders of an instance: the built-in layout, or the own instance's folder with its own Lumora settings.
    pub fn layout(&self, config: &Config, i: &Instance) -> Layout {
        match &i.dir {
            Some(dir) if !i.built_in => Layout { game_dir: dir.join("minecraft"), version_dir: dir.clone(), lumora_dir: dir.join("lumora") },
            _ => Layout::of(self.paths, config, &i.id),
        }
    }

    // ---------------------------------------------------------------- changes

    /// Checks the fields a player can set.
    pub fn validate(&self, i: &Instance) -> GResult<()> {
        let name = i.name.trim();
        if name.is_empty() {
            return Err(err("instances.error.name_empty"));
        }
        if name.chars().count() > MAX_NAME || name.chars().any(char::is_control) {
            return Err(GameError::new("instances.error.name_invalid", &[&MAX_NAME]));
        }
        let Some(kind) = Kind::of(&i.kind) else { return Err(err("instances.error.kind")) };
        if !MC_VERSION.is_match(&i.minecraft_version) {
            return Err(err("instances.error.version"));
        }
        if kind == Kind::Lumora && !self.catalog.profiles.iter().any(|p| p.minecraft_version == i.minecraft_version) {
            return Err(GameError::new("instances.error.lumora_version", &[&i.minecraft_version]));
        }
        if i.loader_version.as_deref().is_some_and(|v| !loader::valid_version(v)) {
            return Err(err("instances.error.loader_version"));
        }
        if i.max_memory_mb.is_some_and(|m| !(MIN_MEMORY_MB..=MAX_MEMORY_MB).contains(&m)) {
            return Err(GameError::new("instances.error.memory", &[&MIN_MEMORY_MB, &MAX_MEMORY_MB]));
        }
        if i.min_memory_mb.is_some_and(|m| m < 256 || i.max_memory_mb.is_some_and(|max| m > max)) {
            return Err(GameError::new("instances.error.memory", &[&256, &i.max_memory_mb.unwrap_or(MAX_MEMORY_MB)]));
        }
        if let Some(j) = i.java_path.as_deref().filter(|j| !j.trim().is_empty()) {
            if !Path::new(j).is_file() {
                return Err(GameError::new("instances.error.java", &[&j]));
            }
        }
        if i.icon.as_deref().is_some_and(|c| !ICON.is_match(c)) {
            return Err(err("instances.error.icon"));
        }
        Ok(())
    }

    /// Creates a new own instance from `spec` (name, kind, version, optional settings).
    pub fn create(&self, spec: &Instance) -> GResult<Instance> {
        let mut i = spec.clone();
        i.built_in = false;
        i.profile_id = None;
        i.name = spec.name.trim().to_string();
        i.author = clean_author(spec.author.as_deref());
        i.icon = None;
        self.validate(&i)?;
        i.id = self.free_id(&i.name);
        i.dir = Some(self.root().join(&i.id));
        i.created = Some(loader::now_iso());
        i.format = FORMAT;
        std::fs::create_dir_all(i.game_dir().expect("own instance"))?;
        self.save(&mut i)?;
        log::info!("Instance created: {} ({} {})", i.key(), i.kind, i.minecraft_version);
        Ok(i)
    }

    /// Writes `instance.json` of an own instance (atomic).
    pub fn save(&self, i: &mut Instance) -> GResult<()> {
        let Some(dir) = i.dir.clone().filter(|_| !i.built_in) else { return Err(err("instances.error.builtin")) };
        i.author = clean_author(i.author.as_deref());
        if i.format == 0 {
            i.format = FORMAT;
        }
        self.validate(i)?;
        fsutil::write_atomically(&dir.join(FILE), serde_json::to_string_pretty(i)?.as_bytes())?;
        Ok(())
    }

    pub fn rename(&self, i: &Instance, name: &str) -> GResult<Instance> {
        let mut c = i.clone();
        c.name = name.trim().to_string();
        self.save(&mut c)?;
        Ok(c)
    }

    /// Copies an instance into a new, independent own instance named `name`: mods, settings, resource packs, worlds
    /// and the Lumora settings. A built-in instance in the shared standard folder only takes its own parts (options,
    /// server list, Lumora settings), not the whole shared folder.
    pub fn duplicate(&self, config: &Config, source: &Instance, name: &str) -> GResult<Instance> {
        let mut spec = source.clone();
        spec.name = name.trim().to_string();
        spec.built_in = false;
        spec.profile_id = None;
        if source.built_in {
            spec.source = None;
        }
        spec.icon = None;
        self.validate(&spec)?;
        let id = self.free_id(&spec.name);
        let target = self.root().join(&id);
        let work = self.root().join(format!(".{id}.copying"));
        let _ = std::fs::remove_dir_all(&work);
        let result = (|| -> GResult<()> {
            if !source.built_in {
                let from = source.dir.as_ref().ok_or_else(|| err("instances.error.builtin"))?;
                copy_tree(from, &work, &|rel| COPY_SKIP.is_match(rel) || rel == FILE)?;
                if let Some(icon) = &source.icon {
                    if work.join(icon).is_file() {
                        spec.icon = Some(icon.clone());
                    }
                }
            } else {
                let l = self.layout(config, source);
                let game = work.join("minecraft");
                if config.instance_choice(&source.id).own {
                    copy_tree(&l.game_dir, &game, &|rel| {
                        COPY_SKIP.is_match(rel) || rel.starts_with(".lumora/client") || rel.starts_with(".lumora/packs") || rel.starts_with(".lumora/addon-assets")
                    })?;
                } else {
                    std::fs::create_dir_all(&game)?;
                    for f in ["options.txt", "servers.dat"] {
                        if l.game_dir.join(f).is_file() {
                            std::fs::copy(l.game_dir.join(f), game.join(f))?;
                        }
                    }
                }
                for sub in ["config", "addons"] {
                    let from = l.lumora_dir.join(sub);
                    if from.is_dir() {
                        copy_tree(&from, &work.join("lumora").join(sub), &|_| false)?;
                    }
                }
            }
            std::fs::create_dir_all(work.join("minecraft"))?;
            spec.id = id.clone();
            spec.created = Some(loader::now_iso());
            spec.format = FORMAT;
            fsutil::write_atomically(&work.join(FILE), serde_json::to_string_pretty(&spec)?.as_bytes())?;
            std::fs::rename(&work, &target)?;
            Ok(())
        })();
        if let Err(e) = result {
            let _ = std::fs::remove_dir_all(&work);
            return Err(e);
        }
        log::info!("Instance copied: {} -> {id}", source.key());
        read(&target)
    }

    /// Deletes an own instance folder for good (worlds included). The caller asks first; built-in instances cannot
    /// be deleted and a running instance is refused.
    pub fn delete(&self, i: &Instance) -> GResult<()> {
        if i.built_in || i.dir.is_none() || !ID.is_match(&i.id) {
            return Err(err("instances.error.builtin"));
        }
        let dir = self.root().join(&i.id);
        if running(&dir.join("minecraft")) {
            return Err(err("instances.error.running"));
        }
        // move aside first so a half-deleted folder never looks like an instance
        let trash = self.root().join(format!(".{}.deleting-{}", i.id, super::stats::now_millis()));
        std::fs::rename(&dir, &trash)?;
        std::fs::remove_dir_all(&trash)?;
        log::info!("Instance deleted: {}", i.id);
        Ok(())
    }

    /// Sets a PNG/JPEG file as the instance icon (copied into the folder, at most 2 MB).
    pub fn set_icon(&self, i: &Instance, image: &Path) -> GResult<Instance> {
        if i.built_in {
            return Err(err("instances.error.builtin"));
        }
        let name = image.file_name().unwrap_or_default().to_string_lossy().to_lowercase();
        let ext = ["png", "jpg", "jpeg"].into_iter().find(|e| name.ends_with(&format!(".{e}")));
        let size = std::fs::metadata(image)?.len();
        let Some(ext) = ext.filter(|_| size <= 2 * 1024 * 1024) else { return Err(err("instances.error.icon")) };
        let data = std::fs::read(image)?;
        if !(data.starts_with(b"\x89PNG\r\n\x1a\n") || data.starts_with(&[0xFF, 0xD8, 0xFF])) {
            return Err(err("instances.error.icon"));
        }
        let mut c = i.clone();
        let dir = c.dir.clone().ok_or_else(|| err("instances.error.builtin"))?;
        if let Some(old) = &c.icon {
            let _ = std::fs::remove_file(dir.join(old));
        }
        let icon = format!("icon.{ext}");
        fsutil::write_atomically(&dir.join(&icon), &data)?;
        c.icon = Some(icon);
        self.save(&mut c)?;
        Ok(c)
    }

    /// Folder name for a new instance: the name in lower case letters, digits and dashes, unique.
    pub fn free_id(&self, name: &str) -> String {
        let base = slug(name);
        let mut id = base.clone();
        let mut n = 2;
        while self.root().join(&id).exists() || self.root().join(format!(".{id}.copying")).exists() {
            id = format!("{base}-{n}");
            n += 1;
        }
        id
    }
}

/// Makes `instance` the selected one; for a built-in instance the version and start type are set as well.
pub fn select(config: &mut Config, instance: &Instance) {
    config.set("selectedInstance", instance.key());
    if instance.built_in {
        if let Some(mut added) = config.added_instances() {
            if !added.contains(&instance.id) {
                added.push(instance.id.clone()); // what is selected is in the list
                config.set("addedInstances", &added);
            }
        }
        if let Some(p) = &instance.profile_id {
            config.set("selectedProfile", p);
        }
        config.set("selectedFlavor", if instance.kind() == Kind::Vanilla { "vanilla" } else { "lumora" });
    }
}

/// Selection key of the selected instance (own: custom:<id>, built-in: its instance id).
pub fn selected_key(config: &Config) -> String {
    config.selected_instance().unwrap_or_else(|| instance_id(&config.selected_profile().unwrap_or_default(), config.selected_flavor() != "vanilla"))
}

pub fn built_in(p: &Profile, lumora: bool) -> Instance {
    Instance {
        format: FORMAT,
        id: instance_id(&p.id, lumora),
        name: format!("{} {}", if lumora { "Lumora" } else { "Vanilla" }, p.minecraft_version),
        kind: if lumora { "lumora" } else { "vanilla" }.into(),
        minecraft_version: p.minecraft_version.clone(),
        source: Some("lumora".into()),
        profile_id: Some(p.id.clone()),
        built_in: true,
        ..Default::default()
    }
}

fn read(dir: &Path) -> GResult<Instance> {
    let text = std::fs::read_to_string(dir.join(FILE))?;
    let mut i: Instance = serde_json::from_str(&text)?;
    i.id = dir.file_name().unwrap_or_default().to_string_lossy().to_string();
    i.dir = Some(dir.to_path_buf());
    i.built_in = false;
    if i.name.trim().is_empty() {
        i.name = i.id.clone();
    }
    i.author = clean_author(i.author.as_deref());
    if Kind::of(&i.kind).is_none() || !MC_VERSION.is_match(&i.minecraft_version) {
        error_bail("invalid kind or Minecraft version")?;
    }
    if i.icon.as_deref().is_some_and(|c| !ICON.is_match(c)) {
        i.icon = None;
    }
    Ok(i)
}

fn error_bail(msg: &str) -> GResult<()> {
    Err(GameError::tech(msg))
}

/// Author shown on the card: one line, no control characters, at most 64 characters; None if blank.
fn clean_author(author: Option<&str>) -> Option<String> {
    let a: String = author?.chars().map(|c| if c.is_control() { ' ' } else { c }).collect();
    let a = a.trim();
    (!a.is_empty()).then(|| a.chars().take(MAX_NAME).collect())
}

/// The name in lower case letters, digits and dashes (umlauts spelled out), at most 40 characters.
pub fn slug(name: &str) -> String {
    let mut s = String::new();
    for c in name.to_lowercase().chars() {
        match c {
            'ä' => s.push_str("ae"),
            'ö' => s.push_str("oe"),
            'ü' => s.push_str("ue"),
            'ß' => s.push_str("ss"),
            'à' | 'á' | 'â' | 'ã' | 'å' => s.push('a'),
            'è' | 'é' | 'ê' | 'ë' => s.push('e'),
            'ì' | 'í' | 'î' | 'ï' => s.push('i'),
            'ò' | 'ó' | 'ô' | 'õ' => s.push('o'),
            'ù' | 'ú' | 'û' => s.push('u'),
            'ç' => s.push('c'),
            'ñ' => s.push('n'),
            c if c.is_ascii_alphanumeric() => s.push(c),
            _ => s.push('-'),
        }
    }
    let mut out = String::new();
    for part in s.split('-').filter(|p| !p.is_empty()) {
        if !out.is_empty() {
            out.push('-');
        }
        out.push_str(part);
    }
    if out.len() > 40 {
        out.truncate(40);
        while out.ends_with('-') {
            out.pop();
        }
    }
    if out.is_empty() {
        "instance".into()
    } else {
        out
    }
}

/// True if the game folder has at least one world of the player (not the start tests' demo worlds).
pub fn has_worlds(game_dir: &Path) -> bool {
    let Ok(d) = std::fs::read_dir(game_dir.join("saves")) else { return false };
    d.flatten().any(|w| w.path().join("level.dat").is_file() && !TEST_WORLDS.contains(&w.file_name().to_string_lossy().as_ref()))
}

/// A game runs in this folder (its lock file is held by a launcher).
pub fn running(game_dir: &Path) -> bool {
    let lock = game_dir.join(".lumora-running.lock");
    let Ok(f) = std::fs::OpenOptions::new().write(true).open(&lock) else { return false };
    match f.try_lock() {
        Ok(()) => {
            let _ = f.unlock();
            false
        }
        Err(_) => true,
    }
}

/// Copies a folder; `skip` gets the path relative to `from` with `/` separators.
fn copy_tree(from: &Path, to: &Path, skip: &dyn Fn(&str) -> bool) -> GResult<()> {
    fn walk(base: &Path, dir: &Path, to: &Path, skip: &dyn Fn(&str) -> bool) -> GResult<()> {
        for e in std::fs::read_dir(dir)? {
            let e = e?;
            let path = e.path();
            let rel = path.strip_prefix(base).unwrap_or(&path).to_string_lossy().replace('\\', "/");
            if skip(&rel) {
                continue;
            }
            let ft = e.file_type()?;
            if ft.is_symlink() {
                continue; // never follow links out of the instance
            }
            let target = to.join(path.strip_prefix(base).unwrap_or(&path));
            if ft.is_dir() {
                std::fs::create_dir_all(&target)?;
                walk(base, &path, to, skip)?;
            } else {
                if let Some(parent) = target.parent() {
                    std::fs::create_dir_all(parent)?;
                }
                std::fs::copy(&path, &target)?;
            }
        }
        Ok(())
    }
    std::fs::create_dir_all(to)?;
    if from.is_dir() {
        walk(from, from, to, skip)?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn slugs_like_java() {
        assert_eq!(slug("Mein Größtes Modpack!"), "mein-groesstes-modpack");
        assert_eq!(slug("  "), "instance");
        assert_eq!(slug("Café Créme"), "cafe-creme");
        assert!(slug(&"x".repeat(80)).len() <= 40);
    }

    #[test]
    fn keeps_unknown_fields_and_skips_nulls() {
        let i: Instance = serde_json::from_str(r#"{"format":1,"id":"a","name":"A","kind":"fabric","minecraftVersion":"1.21.1","future":{"x":1}}"#).unwrap();
        let s = serde_json::to_string(&i).unwrap();
        assert!(s.contains("\"future\":{\"x\":1}") && !s.contains("loaderVersion") && s.contains("\"jvmArgs\":[]"));
        assert_eq!(i.kind(), Kind::Loader(loader::Kind::Fabric));
    }

    #[test]
    fn copy_skips_logs_and_locks() {
        assert!(COPY_SKIP.is_match("minecraft/logs/latest.log") && COPY_SKIP.is_match("minecraft/.lumora-running-2.lock"));
        assert!(COPY_SKIP.is_match(".natives/x.dll") && !COPY_SKIP.is_match("minecraft/saves/w/level.dat"));
    }
}
