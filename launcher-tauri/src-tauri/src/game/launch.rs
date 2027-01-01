//! The game command line and the settings that become part of it, ported from the Java launcher's
//! `LaunchCommandBuilder`, `LaunchOptions`, `GraphicsBackend`, `GameThemeSeeder` and `InstanceLayout`.

use std::collections::HashMap;
use std::path::{Path, PathBuf};

use serde_json::{Map, Value};

use super::config::{minecraft_dir, Config};
use super::mojang::{allowed, Os, Resolved, Rule};
use crate::fsutil;
use crate::paths::LauncherPaths;

pub const LOADER_MAIN: &str = "dev.lumora.loader.Main";
const PERFORMANCE_FLAGS: &[&str] = &["-XX:+UseG1GC", "-XX:+ParallelRefProcEnabled", "-XX:MaxGCPauseMillis=50"];

/// Folders of an instance (standard folder or its own, shared or own Lumora settings).
#[derive(Clone, Debug)]
pub struct Layout {
    pub game_dir: PathBuf,
    pub version_dir: PathBuf,
    pub lumora_dir: PathBuf,
}

impl Layout {
    pub fn of(paths: &LauncherPaths, config: &Config, instance_id: &str) -> Self {
        let c = config.instance_choice(instance_id);
        let data = |id: &str| paths.root().join("data").join(id);
        let version_dir = if c.own { paths.instance(instance_id) } else { data(instance_id) };
        let standard = config.standard_game_dir().unwrap_or_else(minecraft_dir);
        Self {
            game_dir: if c.own { version_dir.clone() } else { standard },
            lumora_dir: if c.shared_settings { data("shared") } else { version_dir.clone() },
            version_dir,
        }
    }

    /// The game folder is this instance's own, not the standard folder shared with other versions.
    pub fn own(&self) -> bool {
        self.game_dir.starts_with(&self.version_dir)
    }

    pub fn client_dir(&self) -> PathBuf {
        self.version_dir.join(".lumora").join("client")
    }

    pub fn natives_dir(&self) -> PathBuf {
        self.version_dir.join(".natives")
    }

    /// File in which the game reports menu / singleplayer / server.
    pub fn status_file(&self, slot_suffix: &str) -> PathBuf {
        self.version_dir.join(".lumora").join(format!("status{slot_suffix}.json"))
    }
}

pub struct Identity {
    pub username: String,
    pub uuid: String,
    pub access_token: String,
    pub xuid: Option<String>,
    /// Minecraft's official demo mode (smoke test).
    pub demo: bool,
}

impl Drop for Identity {
    fn drop(&mut self) {
        zeroize::Zeroize::zeroize(&mut self.access_token);
    }
}

pub struct Loader {
    pub jar: PathBuf,
    pub jars: Vec<PathBuf>,
    pub mappings: Option<PathBuf>,
}

/// Minecraft's official Quick Play (since 1.20): straight into a world (folder name in saves/) or onto a server
/// ("host[:port]"); older versions get --server/--port for servers.
#[derive(Clone, Debug, PartialEq, Eq, serde::Deserialize)]
#[serde(tag = "kind", content = "target", rename_all = "lowercase")]
pub enum QuickPlay {
    Singleplayer(String),
    Multiplayer(String),
    /// Into the world of a friend (UUID): the game joins over Lumora as soon as it is connected, Minecraft knows nothing of it.
    World(String),
}

impl QuickPlay {
    pub fn target(&self) -> &str {
        match self {
            QuickPlay::Singleplayer(t) | QuickPlay::Multiplayer(t) | QuickPlay::World(t) => t,
        }
    }

    /// No empty target, nothing that looks like an option, no line breaks (as the Java record checks it).
    pub fn valid(&self) -> bool {
        let t = self.target();
        if matches!(self, QuickPlay::World(_)) {
            return crate::social::rules::uuid(t).is_some();
        }
        !t.trim().is_empty() && !t.starts_with('-') && !t.contains(['\n', '\r'])
    }
}

pub struct Request<'a> {
    pub version: &'a Resolved,
    pub java: &'a Path,
    pub libraries: &'a Path,
    pub client_jar: &'a Path,
    pub assets: &'a Path,
    pub game_dir: &'a Path,
    pub natives: &'a Path,
    pub logging_config: Option<&'a Path>,
    pub identity: &'a Identity,
    pub min_memory_mb: u32,
    pub max_memory_mb: u32,
    pub extra_jvm_args: Vec<String>,
    pub window: Option<(u32, u32)>,
    pub system_properties: Vec<String>,
    pub loader: Option<&'a Loader>,
    pub quick_play: Option<&'a QuickPlay>,
}

fn sep() -> &'static str {
    if cfg!(windows) {
        ";"
    } else {
        ":"
    }
}

fn abs(p: &Path) -> String {
    std::path::absolute(p).unwrap_or_else(|_| p.to_path_buf()).display().to_string()
}

pub fn build(r: &Request, os: &Os) -> Vec<String> {
    let mut vars: HashMap<&str, String> = HashMap::new();
    vars.insert("auth_player_name", r.identity.username.clone());
    vars.insert("version_name", r.version.id.clone());
    vars.insert("game_directory", abs(r.game_dir));
    vars.insert("assets_root", abs(r.assets));
    vars.insert("game_assets", abs(r.assets));
    vars.insert("assets_index_name", r.version.asset_index.id.clone());
    vars.insert("auth_uuid", r.identity.uuid.clone());
    vars.insert("auth_access_token", r.identity.access_token.clone());
    vars.insert("auth_session", r.identity.access_token.clone());
    // 1.8.9 - 1.12.2 pass Twitch-era user properties; an empty JSON object is what the official launcher sends
    vars.insert("user_properties", "{}".into());
    vars.insert("clientid", String::new());
    vars.insert("auth_xuid", r.identity.xuid.clone().unwrap_or_else(|| "0".into()));
    vars.insert("user_type", "msa".into());
    vars.insert("version_type", r.version.kind.clone().unwrap_or_else(|| "release".into()));
    vars.insert("natives_directory", abs(r.natives));
    vars.insert("launcher_name", "lumora-launcher".into());
    vars.insert("launcher_version", crate::VERSION.into());
    vars.insert("classpath_separator", sep().into());
    vars.insert("library_directory", abs(r.libraries));
    vars.insert("classpath", classpath(r));
    if let Some((w, h)) = r.window {
        vars.insert("resolution_width", w.to_string());
        vars.insert("resolution_height", h.to_string());
    }
    let mut features: HashMap<&str, bool> = HashMap::from([("is_demo_user", r.identity.demo), ("has_custom_resolution", r.window.is_some())]);
    match r.quick_play {
        Some(QuickPlay::Singleplayer(t)) => {
            features.insert("is_quick_play_singleplayer", true);
            vars.insert("quickPlaySingleplayer", t.clone());
        }
        Some(QuickPlay::Multiplayer(t)) => {
            features.insert("is_quick_play_multiplayer", true);
            vars.insert("quickPlayMultiplayer", t.clone());
        }
        Some(QuickPlay::World(_)) | None => {}
    }

    let mut cmd = vec![abs(r.java), format!("-Xms{}M", r.min_memory_mb), format!("-Xmx{}M", r.max_memory_mb)];
    cmd.extend(r.system_properties.iter().cloned());
    if let Some(l) = r.loader {
        cmd.push(format!("-Dlumora.loader.game={}", abs(r.client_jar)));
        cmd.push(format!("-Dlumora.loader.jars={}", l.jars.iter().map(|p| abs(p)).collect::<Vec<_>>().join(sep())));
        cmd.push(format!("-Dlumora.loader.target={}", r.version.main_class));
        if let Some(m) = &l.mappings {
            // obfuscated Minecraft: Mojang's official names, applied by the loader before the game starts
            cmd.push(format!("-Dlumora.loader.mappings={}", abs(m)));
        }
    }
    cmd.extend(r.extra_jvm_args.iter().cloned());
    if let Some(QuickPlay::World(friend)) = r.quick_play {
        cmd.push(format!("-Dlumora.joinWorld={friend}"));
    }
    if let (Some(cfg), Some(arg)) = (r.logging_config, r.version.logging.as_ref().and_then(|l| l.argument.as_ref())) {
        cmd.push(arg.replace("${path}", &abs(cfg)));
    }
    cmd.extend(expand(&r.version.jvm_args, &vars, os, &features));
    cmd.push(if r.loader.is_some() { LOADER_MAIN.into() } else { r.version.main_class.clone() });
    let mut game = expand(&r.version.game_args, &vars, os, &features);
    if let Some(QuickPlay::Multiplayer(target)) = r.quick_play {
        if !game.iter().any(|a| a == "--quickPlayMultiplayer") {
            // versions before 1.20 have no Quick Play, but every version since 1.6 understands --server/--port
            let (host, port) = split_host_port(target);
            game.extend(["--server".into(), host, "--port".into(), port]);
        }
    }
    if r.identity.demo && !game.iter().any(|a| a == "--demo") {
        // the old argument format has no feature rules
        game.push("--demo".into());
    }
    cmd.extend(game);
    cmd
}

/// "host:port" with exactly one colon and a numeric port, otherwise the whole target and 25565.
fn split_host_port(target: &str) -> (String, String) {
    if let Some((h, p)) = target.rsplit_once(':') {
        if !h.is_empty() && !h.contains(':') && (1..=5).contains(&p.len()) && p.bytes().all(|b| b.is_ascii_digit()) {
            return (h.into(), p.into());
        }
    }
    (target.into(), "25565".into())
}

fn classpath(r: &Request) -> String {
    let mut entries = Vec::new();
    if let Some(l) = r.loader {
        // the loader first; the Minecraft jar is loaded by the loader itself (with the mixins applied)
        entries.push(abs(&l.jar));
    }
    entries.extend(r.version.libraries.iter().map(|lib| abs(&r.libraries.join(&lib.path))));
    if r.loader.is_none() {
        entries.push(abs(r.client_jar));
    }
    entries.join(sep())
}

fn expand(args: &[Value], vars: &HashMap<&str, String>, os: &Os, features: &HashMap<&str, bool>) -> Vec<String> {
    let mut out = Vec::new();
    for a in args {
        match a {
            Value::String(s) => add_expanded(&mut out, s, vars),
            Value::Object(o) => {
                let rules: Vec<Rule> = o.get("rules").and_then(|r| serde_json::from_value(r.clone()).ok()).unwrap_or_default();
                if !allowed(Some(&rules), os, features) {
                    continue;
                }
                match o.get("value") {
                    Some(Value::Array(vs)) => vs.iter().filter_map(Value::as_str).for_each(|v| add_expanded(&mut out, v, vars)),
                    Some(Value::String(v)) => add_expanded(&mut out, v, vars),
                    _ => {}
                }
            }
            _ => {}
        }
    }
    out
}

/// Replaces `${name}`; an argument that consisted only of unknown placeholders is dropped (its option name was
/// already gated by a feature rule).
fn add_expanded(out: &mut Vec<String>, template: &str, vars: &HashMap<&str, String>) {
    let re = regex::Regex::new(r"\$\{([a-zA-Z0-9_]+)\}").expect("valid regex");
    let mut unresolved = false;
    let s = re.replace_all(template, |c: &regex::Captures| match vars.get(&c[1]) {
        Some(v) => v.clone(),
        None => {
            unresolved = true;
            String::new()
        }
    });
    if unresolved && s.is_empty() {
        return;
    }
    out.push(s.into_owned());
}

/// Extra JVM arguments from the settings (after the player's own).
pub fn option_jvm_args(config: &Config, diagnostics: &Path) -> Vec<String> {
    let mut out = Vec::new();
    let own = config.extra_jvm_args();
    if config.performance_flags() && !own.iter().any(|a| a.starts_with("-XX:+Use") && a.ends_with("GC")) {
        out.extend(PERFORMANCE_FLAGS.iter().map(|s| s.to_string()));
    }
    if config.heap_dump_on_oom() {
        out.push("-XX:+HeapDumpOnOutOfMemoryError".into());
        out.push(format!("-XX:HeapDumpPath={}", abs(diagnostics)));
    }
    let mode = config.debug_mode();
    if mode != "off" {
        if let Some(addr) = config.debug_address() {
            // listen: the game waits until a debugger connects; attach: the game connects to the running debugger
            let server = if mode == "listen" { "y" } else { "n" };
            out.push(format!("-agentlib:jdwp=transport=dt_socket,server={server},suspend=y,address={addr}"));
        }
    }
    out
}

/// Whether the version has the render backend setting (26.2 and newer).
pub fn graphics_backend_supported(version: &str) -> bool {
    let p: Vec<&str> = version.split(['.', '-']).collect();
    match (p.first().and_then(|s| s.parse::<u32>().ok()), p.get(1).map(|s| s.parse::<u32>()).unwrap_or(Ok(0))) {
        (Some(major), Ok(minor)) => major > 26 || (major == 26 && minor >= 2),
        _ => false,
    }
}

/// Writes `preferredGraphicsBackend` into options.txt for "vulkan"/"opengl" on 26.2+; "default" leaves it alone.
pub fn apply_graphics_backend(game_dir: &Path, version: &str, backend: &str) -> std::io::Result<bool> {
    if !matches!(backend, "vulkan" | "opengl") || !graphics_backend_supported(version) {
        return Ok(false);
    }
    let file = game_dir.join("options.txt");
    let line = format!("preferredGraphicsBackend:\"{backend}\"");
    let text = std::fs::read_to_string(&file).unwrap_or_default();
    let (mut found, mut changed) = (false, false);
    let mut out: Vec<String> = Vec::new();
    for l in text.lines() {
        if l.starts_with("preferredGraphicsBackend:") {
            found = true;
            changed |= l != line;
            out.push(line.clone());
        } else {
            out.push(l.to_string());
        }
    }
    if !found {
        out.push(line);
        changed = true;
    }
    if changed {
        fsutil::write_atomically(&file, format!("{}\n", out.join("\n")).as_bytes())?;
    }
    Ok(changed)
}

/// Same list as dev.lumora.core.hub.HubView.THEME_ADDONS.
const THEME_ADDONS: &[&str] = &["lumora-browser", "lumora-connection", "lumora-buttons"];

/// Carries the design chosen in the installer into the Lumora settings once per choice (marker `.lumora-theme-seed`).
pub fn seed_theme(lumora_dir: &Path, config: &Config) {
    let (Some(seed), Some(theme)) = (config.game_theme_seed(), config.game_theme()) else { return };
    let dir = lumora_dir.join("config");
    let marker = dir.join(".lumora-theme-seed");
    if std::fs::read_to_string(&marker).is_ok_and(|s| s.trim() == seed) {
        return;
    }
    let vanilla = theme == "vanilla";
    let result = (|| -> std::io::Result<()> {
        let client_file = dir.join("lumora-client.json");
        let mut client = read_object(&client_file);
        client.insert("theme".into(), Value::from(if vanilla { "vanilla" } else { "lumora" }));
        for k in ["customMainMenu", "menuBackground", "customLoadingScreen"] {
            client.insert(k.into(), Value::from(!vanilla));
        }
        client.insert("menuShaders".into(), Value::from(if vanilla { "off" } else { "auto" }));
        if vanilla {
            client.insert("lumoraFont".into(), Value::from(false));
        }
        write_object(&client_file, client)?;
        let addons_file = dir.join("lumora").join("addons.json");
        let mut addons = read_object(&addons_file);
        let mut disabled: Vec<Value> = addons
            .get("disabled")
            .and_then(Value::as_array)
            .map(|a| a.iter().filter(|v| v.as_str().is_some_and(|s| !THEME_ADDONS.contains(&s))).cloned().collect())
            .unwrap_or_default();
        if vanilla {
            disabled.extend(THEME_ADDONS.iter().map(|s| Value::from(*s)));
        }
        addons.insert("disabled".into(), Value::Array(disabled));
        write_object(&addons_file, addons)?;
        fsutil::write_atomically(&marker, seed.as_bytes())
    })();
    match result {
        Ok(()) => log::info!("Design '{theme}' from the installer applied"),
        Err(e) => log::warn!("Could not apply the design from the installer: {e}"),
    }
}

fn read_object(file: &Path) -> Map<String, Value> {
    std::fs::read_to_string(file).ok().and_then(|s| serde_json::from_str::<Value>(&s).ok()).and_then(|v| v.as_object().cloned()).unwrap_or_default()
}

fn write_object(file: &Path, o: Map<String, Value>) -> std::io::Result<()> {
    fsutil::write_atomically(file, serde_json::to_string_pretty(&Value::Object(o))?.as_bytes())
}

/// A copy of the command for the log: the access token is masked.
pub fn redact_command(cmd: &[String], token: &str) -> String {
    let mut out = Vec::with_capacity(cmd.len());
    let mut mask_next = false;
    for a in cmd {
        if mask_next || (!token.is_empty() && a.contains(token)) {
            out.push("<redacted>".to_string());
        } else {
            out.push(a.clone());
        }
        mask_next = a == "--accessToken";
    }
    out.join(" ")
}

#[cfg(test)]
mod tests;

/// When a built-in instance's settings folder changes (own ↔ standard folder, shared ↔ own settings), its Lumora
/// `config` and `addons` come along into the new folder if that has none yet (InstanceLayout.carrySettings). The copy
/// goes to `<name>.copying` first and is renamed when complete, so an interrupted copy never looks finished.
pub fn carry_settings(from: &Layout, to: &Layout) -> std::io::Result<Vec<&'static str>> {
    let mut copied = Vec::new();
    let same = |a: &Path, b: &Path| a == b || matches!((a.canonicalize(), b.canonicalize()), (Ok(x), Ok(y)) if x == y);
    if same(&from.lumora_dir, &to.lumora_dir) {
        return Ok(copied);
    }
    for name in ["config", "addons"] {
        let src = from.lumora_dir.join(name);
        let dst = to.lumora_dir.join(name);
        if !src.is_dir() || dst.exists() {
            continue;
        }
        let tmp = to.lumora_dir.join(format!("{name}.copying"));
        if tmp.exists() {
            std::fs::remove_dir_all(&tmp)?; // left over from an interrupted copy
        }
        copy_dir(&src, &tmp)?;
        std::fs::rename(&tmp, &dst)?;
        copied.push(name);
    }
    Ok(copied)
}

fn copy_dir(from: &Path, to: &Path) -> std::io::Result<()> {
    std::fs::create_dir_all(to)?;
    for e in std::fs::read_dir(from)? {
        let e = e?;
        let ft = e.file_type()?;
        if ft.is_symlink() {
            continue;
        }
        let target = to.join(e.file_name());
        if ft.is_dir() {
            copy_dir(&e.path(), &target)?;
        } else {
            std::fs::copy(e.path(), &target)?;
        }
    }
    Ok(())
}
