//! Directory layout of the launcher data, identical to the Java launcher's `LauncherPaths`, so both launchers
//! share accounts, instances and settings.

use std::path::{Path, PathBuf};

pub const APP_DIR_NAME: &str = "LumoraClient";

#[derive(Clone, Debug)]
pub struct LauncherPaths {
    root: PathBuf,
}

impl LauncherPaths {
    pub fn new(root: PathBuf) -> Self {
        Self { root }
    }

    /// `LUMORA_HOME` if set, otherwise the platform default (Windows: `%APPDATA%\LumoraClient`).
    pub fn default_root() -> PathBuf {
        if let Some(v) = std::env::var_os("LUMORA_HOME").filter(|v| !v.is_empty()) {
            return PathBuf::from(v);
        }
        let home = dirs_home();
        if cfg!(windows) {
            std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or(home).join(APP_DIR_NAME)
        } else if cfg!(target_os = "macos") {
            home.join("Library").join("Application Support").join(APP_DIR_NAME)
        } else {
            std::env::var_os("XDG_DATA_HOME")
                .filter(|v| !v.is_empty())
                .map(PathBuf::from)
                .unwrap_or_else(|| home.join(".local").join("share"))
                .join("lumora-client")
        }
    }

    pub fn root(&self) -> &Path {
        &self.root
    }

    pub fn config_file(&self) -> PathBuf {
        self.root.join("config").join("launcher.json")
    }

    /// Updates of the catalog's files the player accepted (`game::components`).
    pub fn catalog_changes(&self) -> PathBuf {
        self.root.join("config").join("profiles.override.json")
    }

    /// Verified downloads of the catalog's files, by id.
    pub fn mod_cache(&self) -> PathBuf {
        self.root.join("cache").join("mods")
    }

    pub fn auth_dir(&self) -> PathBuf {
        self.root.join("auth")
    }

    pub fn logs(&self) -> PathBuf {
        self.root.join("logs")
    }

    pub fn libraries(&self) -> PathBuf {
        self.root.join("libraries")
    }

    pub fn assets(&self) -> PathBuf {
        self.root.join("assets")
    }

    pub fn versions(&self) -> PathBuf {
        self.root.join("versions")
    }

    pub fn runtimes(&self) -> PathBuf {
        self.root.join("runtime")
    }

    pub fn instance(&self, profile_id: &str) -> PathBuf {
        self.root.join("instances").join(profile_id)
    }

    pub fn custom_instances(&self) -> PathBuf {
        self.root.join("custom-instances")
    }

    /// Play time per instance (`config/playstats.json` of the game data folder).
    pub fn play_stats(&self) -> PathBuf {
        self.root.join("config").join("playstats.json")
    }

    pub fn addon_library(&self) -> PathBuf {
        self.root.join("addons")
    }
}

fn dirs_home() -> PathBuf {
    std::env::var_os(if cfg!(windows) { "USERPROFILE" } else { "HOME" })
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn layout_matches_java_launcher() {
        let p = LauncherPaths::new(PathBuf::from("R"));
        assert_eq!(p.config_file(), PathBuf::from("R").join("config").join("launcher.json"));
        assert_eq!(p.auth_dir(), PathBuf::from("R").join("auth"));
        assert_eq!(p.instance("x"), PathBuf::from("R").join("instances").join("x"));
        assert_eq!(p.runtimes(), PathBuf::from("R").join("runtime"));
    }
}
