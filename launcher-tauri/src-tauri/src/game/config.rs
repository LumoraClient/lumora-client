//! The launcher settings (`config/launcher.json`), shared with the Java launcher. The file is kept as a JSON object:
//! fields this launcher does not know yet stay exactly as they are when it writes a change.

use std::collections::HashMap;
use std::path::{Path, PathBuf};

use serde::de::DeserializeOwned;
use serde::Serialize;
use serde_json::{Map, Value};

use crate::fsutil;
use crate::paths::{LauncherPaths, APP_DIR_NAME};

pub const MIN_MEMORY_MB: u32 = 1024;
pub const MAX_MEMORY_MB: u32 = 65536;
pub const DEFAULT_ACCENT: &str = "#3B82F6";

/// Look of the launcher (Einstellungen › Darstellung), as the Swing launcher's Theme reads it.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Appearance {
    pub accent_color: String,
    pub pixel_style: bool,
    pub reduce_motion: bool,
    pub quick_play: bool,
}

#[derive(Clone, Debug)]
pub struct Config {
    file: PathBuf,
    doc: Map<String, Value>,
}

/// Folder choice of an instance (Einstellungen › Spiel › Ordner).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct InstanceChoice {
    pub own: bool,
    pub shared_settings: bool,
}

impl Config {
    /// Reads the settings; a missing or unreadable file gives the defaults (an unreadable one is kept as `.broken`
    /// before it would be overwritten, as the Java launcher does).
    pub fn load(file: &Path) -> Self {
        let doc = match std::fs::read_to_string(file) {
            Ok(s) => match serde_json::from_str::<Value>(&s) {
                Ok(Value::Object(m)) => m,
                _ => {
                    log::warn!("Settings file is not valid JSON, starting with defaults");
                    let _ = std::fs::copy(file, file.with_extension("json.broken"));
                    Map::new()
                }
            },
            Err(_) => Map::new(),
        };
        Self { file: file.to_path_buf(), doc }
    }

    pub fn exists(&self) -> bool {
        self.file.is_file()
    }

    pub fn save(&self) -> std::io::Result<()> {
        let mut doc = self.doc.clone();
        doc.entry("schemaVersion").or_insert(Value::from(3));
        fsutil::write_atomically(&self.file, serde_json::to_string_pretty(&Value::Object(doc))?.as_bytes())
    }

    pub(crate) fn get<T: DeserializeOwned>(&self, key: &str) -> Option<T> {
        self.doc.get(key).filter(|v| !v.is_null()).and_then(|v| serde_json::from_value(v.clone()).ok())
    }

    pub fn set<T: Serialize>(&mut self, key: &str, value: T) {
        self.doc.insert(key.into(), serde_json::to_value(value).unwrap_or(Value::Null));
    }

    /// Whether `instances.<id>` holds a folder choice.
    pub fn has_instance_choice(&self, id: &str) -> bool {
        self.doc.get("instances").and_then(|m| m.get(id)).is_some_and(Value::is_object)
    }

    pub(crate) fn string(&self, key: &str) -> Option<String> {
        self.get::<String>(key).map(|s| s.trim().to_string()).filter(|s| !s.is_empty())
    }

    pub(crate) fn bool_or(&self, key: &str, default: bool) -> bool {
        self.get(key).unwrap_or(default)
    }

    pub(crate) fn list(&self, key: &str) -> Vec<String> {
        self.get::<Vec<Option<String>>>(key).unwrap_or_default().into_iter().flatten().collect()
    }

    pub fn install_dir(&self) -> Option<PathBuf> {
        self.string("installDir").map(PathBuf::from)
    }

    pub fn selected_profile(&self) -> Option<String> {
        self.string("selectedProfile")
    }

    /// Selection key of the selected instance (`custom:<id>` or a built-in id), if one was chosen.
    pub fn selected_instance(&self) -> Option<String> {
        static KEY: std::sync::LazyLock<regex::Regex> =
            std::sync::LazyLock::new(|| regex::Regex::new(r"^(custom:)?[a-z0-9][a-z0-9.-]{0,47}$").expect("valid regex"));
        self.string("selectedInstance").filter(|s| KEY.is_match(s))
    }

    /// Built-in instances on the instance list; None until the list was first set up.
    pub fn added_instances(&self) -> Option<Vec<String>> {
        self.doc.get("addedInstances").filter(|v| v.is_array()).map(|_| self.list("addedInstances"))
    }

    pub fn selected_flavor(&self) -> String {
        self.string("selectedFlavor").filter(|f| f == "vanilla").unwrap_or_else(|| "lumora".into())
    }

    pub fn max_memory_mb(&self) -> u32 {
        self.get::<u32>("maxMemoryMb").unwrap_or(4096).clamp(MIN_MEMORY_MB, MAX_MEMORY_MB)
    }

    pub fn min_memory_mb(&self) -> u32 {
        self.get::<u32>("minMemoryMb").unwrap_or(1024).clamp(256, MAX_MEMORY_MB).min(self.max_memory_mb())
    }

    pub fn java_path(&self) -> Option<String> {
        self.string("javaPath")
    }

    pub fn extra_jvm_args(&self) -> Vec<String> {
        self.list("extraJvmArgs")
    }

    pub fn window_size(&self) -> Option<(u32, u32)> {
        match (self.get::<u32>("windowWidth"), self.get::<u32>("windowHeight")) {
            (Some(w), Some(h)) if w > 0 && h > 0 => Some((w, h)),
            _ => None,
        }
    }

    /// Sort of the instances page: "recent" (default), "name", "version" or "loader".
    pub fn instances_sort(&self) -> String {
        self.get::<String>("instancesSort").filter(|s| ["recent", "name", "version", "loader"].contains(&s.as_str())).unwrap_or_else(|| "recent".into())
    }

    /// View of the instances page: "grid" (default) or "list".
    pub fn instances_view(&self) -> String {
        self.get::<String>("instancesView").filter(|s| s == "grid" || s == "list").unwrap_or_else(|| "grid".into())
    }

    /// The Discover page: view ("list" default, "grid", "compact"), card size 1..3, category chips on cards.
    pub fn discover_view(&self) -> (String, u32, bool) {
        let view = self.get::<String>("discoverView").filter(|s| ["grid", "list", "compact"].contains(&s.as_str())).unwrap_or_else(|| "list".into());
        (view, self.get::<u32>("discoverCardSize").unwrap_or(2).clamp(1, 3), self.bool_or("discoverShowCategories", true))
    }

    /// Favourite projects as `platform:id`, newest first.
    pub fn favorite_projects(&self) -> Vec<String> {
        static RE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
        let re = RE.get_or_init(|| regex::Regex::new("^[a-z]{2,16}:[A-Za-z0-9_-]{1,64}$").unwrap());
        self.list("favoriteProjects").into_iter().filter(|f| re.is_match(f)).collect()
    }

    /// The last ten searches of the Discover page.
    pub fn recent_searches(&self) -> Vec<String> {
        self.list("recentSearches").into_iter().filter(|s| !s.trim().is_empty() && s.chars().count() <= 100).take(10).collect()
    }

    /// Own servers of the server page.
    pub fn custom_servers(&self) -> Vec<String> {
        self.list("customServers")
    }

    pub fn multiple_instances(&self) -> bool {
        self.bool_or("multipleInstances", false)
    }

    pub fn standard_game_dir(&self) -> Option<PathBuf> {
        self.string("standardGameDir").map(PathBuf::from)
    }

    pub fn instance_choice(&self, id: &str) -> InstanceChoice {
        let entry = self.doc.get("instances").and_then(|m| m.get(id)).and_then(Value::as_object);
        match entry {
            Some(o) => InstanceChoice {
                own: o.get("own").and_then(Value::as_bool).unwrap_or(false),
                shared_settings: o.get("sharedSettings").and_then(Value::as_bool).unwrap_or(true),
            },
            None => InstanceChoice { own: false, shared_settings: true },
        }
    }

    /// Stores a built-in instance's game folder choice (`instances.<id>` = {own, sharedSettings}).
    pub fn set_instance_choice(&mut self, id: &str, choice: InstanceChoice) {
        let map = self.doc.entry("instances").or_insert_with(|| Value::Object(Map::new()));
        if !map.is_object() {
            *map = Value::Object(Map::new());
        }
        if let Value::Object(m) = map {
            m.insert(id.into(), serde_json::json!({ "own": choice.own, "sharedSettings": choice.shared_settings }));
        }
    }

    pub fn parallel_downloads(&self) -> usize {
        self.get::<usize>("parallelDownloads").unwrap_or(8).clamp(1, 16)
    }

    /// Valid `KEY=VALUE` entries (Einstellungen › Spiel › Umgebungsvariablen).
    pub fn environment(&self) -> HashMap<String, String> {
        let re = regex::Regex::new(r"^[A-Za-z_][A-Za-z0-9_]{0,127}=[^\r\n\x00]{0,4096}$").expect("valid regex");
        self.list("environmentVariables")
            .into_iter()
            .filter(|e| re.is_match(e))
            .filter_map(|e| e.split_once('=').map(|(k, v)| (k.to_string(), v.to_string())))
            .collect()
    }

    pub fn force_fullscreen(&self) -> bool {
        self.bool_or("forceFullscreen", false)
    }

    pub fn performance_flags(&self) -> bool {
        self.bool_or("performanceFlags", true)
    }

    pub fn graphics_backend(&self) -> String {
        self.string("graphicsBackend").unwrap_or_else(|| "default".into())
    }

    pub fn heap_dump_on_oom(&self) -> bool {
        self.bool_or("heapDumpOnOom", false)
    }

    pub fn hang_dump(&self) -> bool {
        self.bool_or("hangDump", false)
    }

    pub fn debug_mode(&self) -> String {
        self.string("debugMode").unwrap_or_else(|| "off".into())
    }

    /// Debugger address, only loopback (as the Java launcher checks it).
    pub fn debug_address(&self) -> Option<String> {
        let a = self.string("debugAddress").unwrap_or_else(|| "127.0.0.1:5005".into());
        let re = regex::Regex::new(r"^(localhost|127\.0\.0\.1|\[::1]):([0-9]{1,5})$").expect("valid regex");
        let port = re.captures(&a).and_then(|c| c[2].parse::<u32>().ok())?;
        (1..=65535).contains(&port).then_some(a)
    }

    pub fn social_share_server(&self) -> bool {
        self.bool_or("socialShareServer", true)
    }

    fn schema_version(&self) -> u32 {
        self.get("schemaVersion").unwrap_or(0)
    }

    /// Accent colour `#RRGGBB` (Einstellungen › Darstellung); the old default violet of schema 1 became blue.
    pub fn accent_color(&self) -> String {
        let valid = regex::Regex::new(r"^#[0-9a-fA-F]{6}$").expect("valid regex");
        match self.string("accentColor") {
            Some(c) if self.schema_version() < 2 && c.eq_ignore_ascii_case("#8B5CF6") => DEFAULT_ACCENT.into(),
            Some(c) if valid.is_match(&c) => c,
            _ => DEFAULT_ACCENT.into(),
        }
    }

    /// Lumora pixel design; it became the default with schema 3 (then it can be switched off again).
    pub fn pixel_style(&self) -> bool {
        self.schema_version() < 3 || self.bool_or("pixelStyle", true)
    }

    pub fn reduce_motion(&self) -> bool {
        self.bool_or("reduceMotion", false)
    }

    /// Quick Play bar of the start page.
    pub fn quick_play(&self) -> bool {
        self.bool_or("quickPlay", true)
    }

    pub fn appearance(&self) -> Appearance {
        Appearance {
            accent_color: self.accent_color(),
            pixel_style: self.pixel_style(),
            reduce_motion: self.reduce_motion(),
            quick_play: self.quick_play(),
        }
    }

    pub fn game_theme(&self) -> Option<String> {
        self.string("gameTheme")
    }

    pub fn game_theme_seed(&self) -> Option<String> {
        self.string("gameThemeSeed")
    }
}

/// Minecraft's own folder (or `$LUMORA_HOME/minecraft` for tests), as the Java launcher's `InstanceLayout.minecraftDir`.
pub fn minecraft_dir() -> PathBuf {
    if let Some(v) = std::env::var_os("LUMORA_HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(v).join("minecraft");
    }
    let home = std::env::var_os(if cfg!(windows) { "USERPROFILE" } else { "HOME" }).map(PathBuf::from).unwrap_or_default();
    if cfg!(windows) {
        std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or(home).join(".minecraft")
    } else if cfg!(target_os = "macos") {
        home.join("Library").join("Application Support").join("minecraft")
    } else {
        home.join(".minecraft")
    }
}

/// The game data folder: `installDir` if set, else the bootstrap folder. A new installation (no settings, no game
/// data yet) puts its data next to Minecraft's own (`.minecraft/LumoraClient`) and records that, like the Java launcher.
pub fn data_paths(bootstrap: &LauncherPaths, config: &mut Config) -> LauncherPaths {
    let root = bootstrap.root();
    let fresh = !config.exists() && !root.join("instances").exists() && !root.join("libraries").exists();
    if fresh && config.install_dir().is_none() {
        config.set("installDir", minecraft_dir().join(APP_DIR_NAME).display().to_string());
        if let Err(e) = config.save() {
            log::warn!("Could not save the settings: {e}");
        }
    }
    LauncherPaths::new(config.install_dir().unwrap_or_else(|| root.to_path_buf()))
}

/// The data folder meant by the folder the player picked: an existing Lumora folder inside of it (`.minecraft` or the
/// folder above was picked) instead of starting anew next to it.
pub fn picked_data_dir(picked: PathBuf) -> PathBuf {
    let is_data = |d: &Path| ["instances", "custom-instances", "libraries"].iter().any(|n| d.join(n).is_dir());
    let inside = picked.join(APP_DIR_NAME);
    // Minecraft's own folder has "libraries" too
    let minecraft = picked.join("launcher_profiles.json").is_file() || picked.file_name().is_some_and(|n| n == ".minecraft");
    if is_data(&inside) && (minecraft || !is_data(&picked)) {
        inside
    } else {
        picked
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_the_lumora_folder_inside_the_picked_one() {
        let d = tempfile::tempdir().unwrap();
        let mc = d.path().join(".minecraft");
        let lumora = mc.join(APP_DIR_NAME);
        std::fs::create_dir_all(mc.join("libraries")).unwrap();
        std::fs::create_dir_all(&lumora).unwrap();
        assert_eq!(picked_data_dir(mc.clone()), mc, "an empty folder is no Lumora folder");
        std::fs::create_dir_all(lumora.join("instances")).unwrap();
        assert_eq!(picked_data_dir(mc), lumora);
        assert_eq!(picked_data_dir(lumora.clone()), lumora);
        assert_eq!(picked_data_dir(d.path().to_path_buf()), d.path(), "only directly inside");
        // a Lumora folder that has another one inside stays what was picked
        std::fs::create_dir_all(lumora.join(APP_DIR_NAME).join("instances")).unwrap();
        assert_eq!(picked_data_dir(lumora.clone()), lumora);
    }

    #[test]
    fn keeps_unknown_fields_and_reads_defaults() {
        let d = tempfile::tempdir().unwrap();
        let f = d.path().join("launcher.json");
        std::fs::write(&f, r##"{"accentColor":"#123456","maxMemoryMb":99999,"instances":{"26.3":{"own":true,"sharedSettings":false}},
            "environmentVariables":["OK=1","bad name=2"],"debugAddress":"10.0.0.1:5005"}"##)
        .unwrap();
        let mut c = Config::load(&f);
        assert_eq!(c.max_memory_mb(), MAX_MEMORY_MB);
        assert_eq!(c.min_memory_mb(), 1024);
        assert_eq!(c.instance_choice("26.3"), InstanceChoice { own: true, shared_settings: false });
        assert_eq!(c.instance_choice("1.8.9"), InstanceChoice { own: false, shared_settings: true });
        assert_eq!(c.environment().len(), 1);
        assert_eq!(c.debug_address(), None);
        assert!(c.performance_flags());
        c.set("selectedProfile", "1.21.11");
        c.save().unwrap();
        let again: Value = serde_json::from_str(&std::fs::read_to_string(&f).unwrap()).unwrap();
        assert_eq!(again["accentColor"], "#123456");
        assert_eq!(again["selectedProfile"], "1.21.11");
    }
}
