//! The change from the Java launcher (up to 0.3.107). Both use the same folder, so settings, accounts, instances, worlds
//! and play time are simply there. What the Java launcher converted at its own start is converted here, once
//! ([`take_over`]), and afterwards its program files go ([`remove_program`]). Player data is never deleted.

use std::path::{Path, PathBuf};
use std::time::SystemTime;

use serde_json::Value;

use crate::accounts::{AccountStore, Session};
use crate::game::config::{self, Config, DEFAULT_ACCENT};
use crate::paths::LauncherPaths;
use crate::{secret, shell};

/// Settings format of the last Java launcher.
const SCHEMA: i64 = 3;
/// Default accent colour before the blue redesign (settings format 1).
const OLD_ACCENT: &str = "#8B5CF6";
/// Up to 0.1.0 Minecraft 26.1.2 had these two profiles.
const OLD_PROFILES: [&str; 2] = ["vulkan", "opengl"];
const OLD_PROFILES_NOW: &str = "26.1.2";
/// Choices of the old Windows installer for the first start.
const SETUP_FILE: &str = "setup.json";
/// Marker of the old portable starter in every folder it extracted.
const EXTRACTED: &str = ".lumora-extracted";
/// A folder on its way out (an interrupted deletion is finished at the next start).
const LEAVING: &str = ".leaving";

/// Brings the data of an older launcher up to date; does nothing when that already happened. Runs before anything else
/// reads the folder, while the lock is held. Returns what was done (the log is not open yet). `profiles`: known ids.
pub fn take_over<S: AsRef<str>>(bootstrap: &LauncherPaths, profiles: &[S]) -> Vec<String> {
    let profiles: Vec<&str> = profiles.iter().map(AsRef::as_ref).collect();
    let mut notes = Vec::new();
    session(bootstrap, &mut notes);
    let mut config = Config::load(&bootstrap.config_file());
    // a new installation gets its data folder here
    let mut paths = config::data_paths(bootstrap, &mut config);
    let mut changed = upgrade(&mut config, &mut notes);
    let setup = bootstrap.config_file().with_file_name(SETUP_FILE);
    if let Ok(text) = std::fs::read_to_string(&setup) {
        match serde_json::from_str::<Value>(&text) {
            Ok(choices) if choices.is_object() => {
                installer_choices(&choices, &mut config, &profiles);
                changed = true;
                notes.push("choices of the old installer taken over".into());
                paths = LauncherPaths::new(config.install_dir().unwrap_or_else(|| bootstrap.root().to_path_buf()));
            }
            _ => notes.push(format!("{SETUP_FILE} is not valid, ignored")),
        }
    }
    old_profile_folder(&paths, &mut notes);
    changed |= adopt_instances(&paths, &mut config, &mut notes);
    let saved = !changed || config.save().map_err(|e| notes.push(format!("settings could not be saved: {e}"))).is_ok();
    if saved && setup.is_file() {
        let _ = std::fs::remove_file(&setup);
    }
    notes
}

/// Up to 0.1.x there was one account in `auth/session.bin`; it moves into the account list.
fn session(bootstrap: &LauncherPaths, notes: &mut Vec<String>) {
    let file = bootstrap.auth_dir().join("session.bin");
    if !file.is_file() {
        return;
    }
    let plain = match secret::load(&file, &secret::SESSION) {
        Ok(p) => p,
        Err(e) => {
            // for example encrypted for another Windows user: of no use here, but not ours to delete
            notes.push(format!("the stored sign-in could not be read: {e}"));
            return;
        }
    };
    let old = plain.and_then(|p| serde_json::from_slice::<Session>(&p).ok()).filter(|s| !s.username.is_empty() && !s.uuid.is_empty());
    if let Some(s) = old {
        let store = AccountStore::new(&bootstrap.auth_dir());
        // an account that signed in again since then has the newer tokens
        if !store.list().accounts.iter().any(|a| a.uuid.replace('-', "").eq_ignore_ascii_case(&s.uuid.replace('-', ""))) {
            if let Err(e) = store.save(&s) {
                notes.push(format!("the stored sign-in could not be moved: {e}"));
                return;
            }
            notes.push("stored sign-in moved into the account list".into());
        }
        let _ = std::fs::remove_file(&file);
    }
}

/// Older settings formats, step by step as the Java launcher did it.
fn upgrade(config: &mut Config, notes: &mut Vec<String>) -> bool {
    let mut changed = false;
    let schema = config.get::<i64>("schemaVersion").unwrap_or(SCHEMA);
    if schema < 2 && config.string("accentColor").is_some_and(|c| c.eq_ignore_ascii_case(OLD_ACCENT)) {
        config.set("accentColor", DEFAULT_ACCENT);
    }
    if schema < 3 {
        // the pixel design became the default once; it can be switched off again
        config.set("pixelStyle", true);
        config.set("schemaVersion", SCHEMA);
        notes.push(format!("settings format {schema} -> {SCHEMA}"));
        changed = true;
    }
    if config.selected_profile().is_some_and(|p| OLD_PROFILES.contains(&p.as_str())) {
        config.set("selectedProfile", OLD_PROFILES_NOW);
        changed = true;
    }
    if config.bool_or("closeLauncherOnGameStart", false) {
        config.set("closeLauncherOnGameStart", false);
        config.set("afterLaunch", "hide");
        changed = true;
    }
    changed
}

fn installer_choices(o: &Value, config: &mut Config, known: &[&str]) {
    let text = |k: &str| o[k].as_str().map(str::trim);
    if let Some(dir) = text("dataDir") {
        config.set("installDir", Some(dir).filter(|d| !d.is_empty() && *d != "default"));
    }
    if let Some(list) = o["profiles"].as_array() {
        let mut visible: Vec<&str> = Vec::new();
        for id in list.iter().filter_map(Value::as_str) {
            if known.contains(&id) && !visible.contains(&id) {
                visible.push(id);
            }
        }
        let default = text("defaultProfile").filter(|d| known.contains(d) && (visible.is_empty() || visible.contains(d)));
        let selected = config.selected_profile();
        if let Some(d) = default {
            config.set("selectedProfile", d);
        } else if !visible.is_empty() && !selected.is_some_and(|s| visible.contains(&s.as_str())) {
            config.set("selectedProfile", visible[0]);
        }
        // all versions = no filter, so versions of later updates appear too
        if visible.len() >= known.len() {
            visible.clear();
        }
        config.set("visibleProfiles", visible);
    }
    if let Some(theme) = text("theme").filter(|t| ["lumora", "vanilla"].contains(t)) {
        let valid = |s: &&str| (1..=64).contains(&s.len()) && s.chars().all(|c| c.is_ascii_alphanumeric() || "_.-".contains(c));
        let seed = text("seed").filter(valid).map_or_else(|| crate::game::stats::now_millis().to_string(), str::to_string);
        config.set("gameTheme", theme);
        config.set("gameThemeSeed", seed);
    }
}

/// The more recently played one of the two old 26.1.2 profiles becomes `instances/26.1.2`; the other one stays.
fn old_profile_folder(paths: &LauncherPaths, notes: &mut Vec<String>) {
    let target = paths.instance(OLD_PROFILES_NOW);
    if target.exists() {
        return;
    }
    let newest = OLD_PROFILES.iter().filter(|id| paths.instance(id).is_dir()).max_by_key(|id| last_played(&paths.instance(id)));
    if let Some(id) = newest {
        match std::fs::rename(paths.instance(id), &target) {
            Ok(()) => notes.push(format!("instance {id} is now {OLD_PROFILES_NOW}")),
            Err(e) => notes.push(format!("instance {id} could not be renamed: {e}")),
        }
    }
}

fn last_played(instance: &Path) -> SystemTime {
    let files = [instance.join("logs").join("latest.log"), instance.join("options.txt"), instance.to_path_buf()];
    files.iter().find_map(|p| p.metadata().and_then(|m| m.modified()).ok()).unwrap_or(SystemTime::UNIX_EPOCH)
}

/// Before 0.3.42 every version had its own folder; those that exist keep it, together with their own settings.
fn adopt_instances(paths: &LauncherPaths, config: &mut Config, notes: &mut Vec<String>) -> bool {
    if config.get::<i64>("instanceLayout").unwrap_or(0) >= 1 {
        return false;
    }
    let mut choices = config.get::<serde_json::Map<String, Value>>("instances").unwrap_or_default();
    for dir in std::fs::read_dir(paths.root().join("instances")).into_iter().flatten().flatten().filter(|d| d.path().is_dir()) {
        let id = dir.file_name().to_string_lossy().into_owned();
        let valid = id.len() <= 64 && id.starts_with(|c: char| c.is_ascii_alphanumeric()) && id.chars().all(|c| c.is_ascii_alphanumeric() || "_.-".contains(c));
        if valid && !choices.contains_key(&id) {
            notes.push(format!("instance {id} keeps its own folder"));
            choices.insert(id, serde_json::json!({ "own": true, "sharedSettings": false }));
        }
    }
    config.set("instances", choices);
    config.set("instanceLayout", 1);
    true
}

/// Removes the program files of the Java launcher in the background: its own installation (with its own uninstaller,
/// which keeps the game data) and what the portable starter extracted. Only the installed launcher does this, and only
/// for the player's normal folder; files that are in use stay until a later start.
pub fn remove_program(launcher_dir: &Path) {
    if !shell::installed_for_player() {
        return;
    }
    let updates = launcher_dir.join("cache").join("launcher-update");
    std::thread::spawn(move || {
        // first, so that the old uninstaller finds nothing of its own in the Run entry
        shell::adopt_autostart();
        let Some(local) = std::env::var_os("LOCALAPPDATA").filter(|v| !v.is_empty()).map(PathBuf::from) else { return };
        uninstall(&local);
        let gone = remove_extracted(&local.join("LumoraClient").join("portable"));
        if gone > 0 {
            log::info!("{gone} program folder(s) of the old launcher removed");
        }
        remove_downloads(&updates);
    });
}

/// The old Windows installer registered itself; its uninstaller without `--purge` keeps the game data.
fn uninstall(local: &Path) {
    const KEY: &str = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Uninstall\LumoraClient";
    let Some((true, out)) = shell::reg(&["query", KEY, "/v", "InstallLocation"]) else { return };
    let named = out.lines().find_map(|l| l.split_once("REG_SZ").map(|(_, v)| PathBuf::from(v.trim())));
    let folders = [named, Some(local.join("Programs").join("LumoraClient"))];
    let Some(exe) = folders.into_iter().flatten().map(|d| d.join("Deinstallieren.exe")).find(|e| e.is_absolute() && e.is_file()) else { return };
    match std::process::Command::new(&exe).arg("/S").status() {
        Ok(s) if s.success() => log::info!("The old launcher was uninstalled"),
        Ok(s) => log::warn!("The old launcher's uninstaller ended with {s}"),
        Err(e) => log::warn!("The old launcher could not be uninstalled: {e}"),
    }
}

/// Deletes `<16 hex digits>` folders with the starter's marker. Renaming comes first: Windows refuses it while the
/// launcher or a game started by it still uses a file in there, and then nothing is touched.
fn remove_extracted(base: &Path) -> usize {
    let mut gone = 0;
    for dir in std::fs::read_dir(base).into_iter().flatten().flatten().map(|d| d.path()) {
        let Some(name) = dir.file_name().map(|n| n.to_string_lossy().into_owned()) else { continue };
        let id = name.strip_suffix(LEAVING).unwrap_or(&name);
        if id.len() != 16 || !id.chars().all(|c| matches!(c, '0'..='9' | 'a'..='f')) || dir.is_symlink() || !dir.join(EXTRACTED).is_file() {
            continue;
        }
        let leaving = base.join(format!("{id}{LEAVING}"));
        if dir != leaving && std::fs::rename(&dir, &leaving).is_err() {
            continue;
        }
        // the marker goes last, so that an interrupted deletion is recognised
        let marker = leaving.join(EXTRACTED);
        let rest: Vec<_> = std::fs::read_dir(&leaving).into_iter().flatten().flatten().map(|e| e.path()).filter(|p| *p != marker).collect();
        let failed = rest.iter().filter(|p| if p.is_dir() && !p.is_symlink() { std::fs::remove_dir_all(p) } else { std::fs::remove_file(p) }.is_err()).count();
        if failed == 0 && std::fs::remove_dir_all(&leaving).is_ok() {
            gone += 1;
        }
    }
    if !base.join("starter-path.txt").exists() || only_record_left(base) {
        let _ = std::fs::remove_file(base.join("starter-path.txt"));
        let _ = std::fs::remove_dir(base); // only when empty
    }
    gone
}

fn only_record_left(base: &Path) -> bool {
    std::fs::read_dir(base).is_ok_and(|d| d.flatten().all(|e| e.file_name() == "starter-path.txt"))
}

/// Old self-updates: `LumoraClient-<version>.exe`.
fn remove_downloads(dir: &Path) {
    for f in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        let name = f.file_name().to_string_lossy().into_owned();
        if name.starts_with("LumoraClient-") && name.ends_with(".exe") {
            let _ = std::fs::remove_file(f.path());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::fs;

    const KNOWN: &[&str] = &["26.3", "26.1.2", "1.21.11", "1.8.9"];

    /// A Lumora folder; the data stays inside it (`installDir` is written on purpose, `data_paths` would else choose
    /// the player's real `.minecraft`).
    fn home(config: Value) -> (tempfile::TempDir, LauncherPaths) {
        let d = tempfile::tempdir().unwrap();
        let p = LauncherPaths::new(d.path().to_path_buf());
        fs::create_dir_all(d.path().join("config")).unwrap();
        fs::create_dir_all(d.path().join("instances")).unwrap();
        fs::write(p.config_file(), config.to_string()).unwrap();
        (d, p)
    }

    fn load(p: &LauncherPaths) -> Config {
        Config::load(&p.config_file())
    }

    #[test]
    fn upgrades_the_oldest_settings_and_keeps_everything_else() {
        let (d, p) = home(json!({"schemaVersion": 1, "accentColor": "#8b5cf6", "pixelStyle": false, "selectedProfile": "vulkan",
            "closeLauncherOnGameStart": true, "maxMemoryMb": 6144, "customServers": ["play.example.org"]}));
        for (id, world) in [("vulkan", "old"), ("opengl", "older")] {
            fs::create_dir_all(d.path().join("instances").join(id).join("saves").join(world)).unwrap();
            fs::write(d.path().join("instances").join(id).join("options.txt"), "x").unwrap();
        }
        let past = SystemTime::now() - std::time::Duration::from_secs(86_400);
        fs::File::options().write(true).open(d.path().join("instances/opengl/options.txt")).unwrap().set_modified(past).unwrap();
        assert!(!take_over(&p, KNOWN).is_empty());
        let c = load(&p);
        assert_eq!(c.string("accentColor").as_deref(), Some(DEFAULT_ACCENT));
        assert!(c.bool_or("pixelStyle", false));
        assert_eq!(c.selected_profile().as_deref(), Some("26.1.2"));
        assert_eq!(c.string("afterLaunch").as_deref(), Some("hide"));
        assert_eq!((c.max_memory_mb(), c.list("customServers")), (6144, vec!["play.example.org".to_string()]));
        // the world of the newer one is in 26.1.2, the other one is untouched, both stay own instances
        assert!(d.path().join("instances/26.1.2/saves/old").is_dir() && d.path().join("instances/opengl/saves/older").is_dir());
        let own = c.instance_choice("26.1.2");
        assert!(own.own && !own.shared_settings);
        // once only
        let before = fs::read(p.config_file()).unwrap();
        assert!(take_over(&p, KNOWN).is_empty());
        assert_eq!(fs::read(p.config_file()).unwrap(), before);
    }

    #[test]
    fn current_settings_stay_as_they_are() {
        let (d, p) = home(json!({"schemaVersion": 3, "pixelStyle": false, "accentColor": "#8B5CF6", "instanceLayout": 1, "instances": {}}));
        fs::create_dir_all(d.path().join("instances/1.8.9")).unwrap();
        let before = fs::read(p.config_file()).unwrap();
        assert!(take_over(&p, KNOWN).is_empty());
        assert_eq!(fs::read(p.config_file()).unwrap(), before);
    }

    #[test]
    fn keeps_a_folder_choice_the_player_made() {
        let (d, p) = home(json!({"instances": {"1.8.9": {"own": false, "sharedSettings": true}}}));
        fs::create_dir_all(d.path().join("instances/1.8.9")).unwrap();
        fs::create_dir_all(d.path().join("instances/26.3-vanilla")).unwrap();
        take_over(&p, KNOWN);
        let c = load(&p);
        assert!(!c.instance_choice("1.8.9").own && c.instance_choice("26.3-vanilla").own);
    }

    #[test]
    fn takes_the_old_installers_choices_once() {
        let (d, p) = home(json!({"selectedProfile": "26.3"}));
        let data = d.path().join("data folder");
        let setup = d.path().join("config").join(SETUP_FILE);
        fs::write(&setup, json!({"dataDir": data, "profiles": ["1.8.9", "nope", "26.1.2", "1.8.9"], "defaultProfile": "26.3", "theme": "vanilla", "seed": "20261113-1"}).to_string()).unwrap();
        take_over(&p, KNOWN);
        let c = load(&p);
        assert_eq!(c.install_dir(), Some(data));
        assert_eq!(c.list("visibleProfiles"), vec!["1.8.9", "26.1.2"]);
        assert_eq!(c.selected_profile().as_deref(), Some("1.8.9"), "a hidden version cannot be the selected one");
        assert_eq!((c.string("gameTheme").as_deref(), c.string("gameThemeSeed").as_deref()), (Some("vanilla"), Some("20261113-1")));
        assert!(!setup.exists());

        fs::write(&setup, json!({"dataDir": "", "profiles": KNOWN, "theme": "other"}).to_string()).unwrap();
        take_over(&p, KNOWN);
        assert_eq!((load(&p).install_dir(), load(&p).list("visibleProfiles").len()), (None, 0));
        fs::write(&setup, "{broken").unwrap();
        let before = fs::read(p.config_file()).unwrap();
        take_over(&p, KNOWN);
        assert!(!setup.exists() && fs::read(p.config_file()).unwrap() == before);
    }

    #[test]
    fn moves_the_single_old_sign_in() {
        let (d, p) = home(json!({"instanceLayout": 1}));
        let file = d.path().join("auth/session.bin");
        let uuid = "0123456789abcdef0123456789abcdef";
        let old = json!({"username": "Alex", "uuid": uuid, "accessToken": "secret-token", "accessTokenExpiresAt": 7, "msRefreshToken": "r"}).to_string();
        secret::save(&file, &secret::SESSION, old.as_bytes()).unwrap();
        let notes = take_over(&p, KNOWN).join("\n");
        assert!(!notes.contains("secret-token") && !notes.contains("Alex"), "{notes}");
        let store = AccountStore::new(&p.auth_dir());
        assert_eq!(store.list().active.as_deref(), Some(uuid));
        assert_eq!(store.active_session().unwrap().access_token.as_deref(), Some("secret-token"));
        assert!(!file.exists());
        // unreadable: stays
        fs::write(&file, b"LMD1garbage").unwrap();
        take_over(&p, KNOWN);
        assert!(file.exists());
    }

    #[test]
    fn removes_only_what_the_starter_extracted() {
        let d = tempfile::tempdir().unwrap();
        let base = d.path();
        for (name, marker) in [("0123456789abcdef", true), ("fedcba9876543210", false), ("my worlds", true), ("aaaaaaaaaaaaaaaa.leaving", true)] {
            fs::create_dir_all(base.join(name).join("LumoraLauncher")).unwrap();
            fs::write(base.join(name).join("LumoraLauncher/LumoraLauncher.exe"), "x").unwrap();
            if marker {
                fs::write(base.join(name).join(EXTRACTED), "x").unwrap();
            }
        }
        fs::write(base.join("starter-path.txt"), "x").unwrap();
        assert_eq!(remove_extracted(base), 2);
        assert!(!base.join("0123456789abcdef").exists() && !base.join("aaaaaaaaaaaaaaaa.leaving").exists());
        assert!(base.join("fedcba9876543210/LumoraLauncher/LumoraLauncher.exe").is_file() && base.join("my worlds").is_dir());
        assert!(base.join("starter-path.txt").exists());
        fs::remove_dir_all(base.join("fedcba9876543210")).unwrap();
        fs::remove_dir_all(base.join("my worlds")).unwrap();
        remove_extracted(base);
        assert!(!base.exists());
    }

    #[cfg(windows)]
    #[test]
    fn a_running_old_launcher_keeps_its_folder() {
        use std::os::windows::fs::OpenOptionsExt;
        let d = tempfile::tempdir().unwrap();
        let dir = d.path().join("0123456789abcdef");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join(EXTRACTED), "x").unwrap();
        fs::write(dir.join("a.jar"), "x").unwrap();
        // opened as a running program is: no deleting
        let held = fs::OpenOptions::new().read(true).share_mode(1).open(dir.join("a.jar")).unwrap();
        assert_eq!(remove_extracted(d.path()), 0);
        assert!(dir.join("a.jar").is_file() && dir.join(EXTRACTED).is_file());
        drop(held);
        assert_eq!(remove_extracted(d.path()), 1);
    }
}
