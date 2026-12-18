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

    fn get<T: DeserializeOwned>(&self, key: &str) -> Option<T> {
        self.doc.get(key).filter(|v| !v.is_null()).and_then(|v| serde_json::from_value(v.clone()).ok())
    }

    pub fn set<T: Serialize>(&mut self, key: &str, value: T) {
        self.doc.insert(key.into(), serde_json::to_value(value).unwrap_or(Value::Null));
    }

    fn string(&self, key: &str) -> Option<String> {
        self.get::<String>(key).map(|s| s.trim().to_string()).filter(|s| !s.is_empty())
    }

    fn bool_or(&self, key: &str, default: bool) -> bool {
        self.get(key).unwrap_or(default)
    }

    fn list(&self, key: &str) -> Vec<String> {
        self.get::<Vec<Option<String>>>(key).unwrap_or_default().into_iter().flatten().collect()
    }

    pub fn install_dir(&self) -> Option<PathBuf> {
        self.string("installDir").map(PathBuf::from)
    }

    pub fn selected_profile(&self) -> Option<String> {
        self.string("selectedProfile")
    }

    pub fn selected_flavor(&self) -> String {
        self.string("selectedFlavor").filter(|f| f == "vanilla").unwrap_or_else(|| "lumora".into())
    }

    pub fn visible_profiles(&self) -> Vec<String> {
        self.list("visibleProfiles")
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

#[cfg(test)]
mod tests {
    use super::*;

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
