//! Performance page (stage 5), ported from the Java launcher's `PerformancePage` and `GraphicsPresets`: graphics
//! profiles for an instance's options.txt (only keys that already exist are changed; the original is kept as
//! `options.txt.lumora-backup` before the first change), the Java runtime and the last F9 benchmark.

use std::path::Path;

use serde::Serialize;
use tauri::State;

use crate::game::error::GameError;
use crate::{AppState, UiError};

type CmdResult<T> = Result<T, UiError>;

pub const BACKUP: &str = "options.txt.lumora-backup";
pub const PRESETS: &[&str] = &["max_fps", "balanced", "quality"];

/// The option values of a preset (keys as in options.txt). Since 1.21.11 `graphicsMode` is gone: its parts have their own keys, and
/// `graphicsPreset` must say "custom", as Minecraft writes it when they are changed one by one.
fn values(preset: &str) -> &'static [(&'static str, &'static str)] {
    match preset {
        "max_fps" => &[
            ("renderDistance", "8"),
            ("simulationDistance", "6"),
            ("maxFps", "260"),
            ("enableVsync", "false"),
            ("particles", "2"),
            ("entityShadows", "false"),
            ("graphicsMode", "0"),
            ("graphicsPreset", "\"custom\""),
            ("cutoutLeaves", "false"),
            ("improvedTransparency", "false"),
            ("weatherRadius", "5"),
            ("cloudRange", "32"),
            ("maxAnisotropyBit", "1"),
            ("fancyGraphics", "false"),
            ("biomeBlendRadius", "0"),
            ("renderClouds", "\"false\""),
            ("entityDistanceScaling", "0.75"),
        ],
        "balanced" => &[
            ("renderDistance", "12"),
            ("simulationDistance", "8"),
            ("maxFps", "144"),
            ("enableVsync", "false"),
            ("particles", "1"),
            ("entityShadows", "true"),
            ("graphicsMode", "1"),
            ("graphicsPreset", "\"custom\""),
            ("cutoutLeaves", "true"),
            ("improvedTransparency", "false"),
            ("weatherRadius", "7"),
            ("cloudRange", "64"),
            ("maxAnisotropyBit", "1"),
            ("fancyGraphics", "true"),
            ("biomeBlendRadius", "2"),
            ("renderClouds", "\"fast\""),
            ("entityDistanceScaling", "1.0"),
        ],
        "quality" => &[
            ("renderDistance", "16"),
            ("simulationDistance", "12"),
            ("maxFps", "260"),
            ("enableVsync", "true"),
            ("particles", "0"),
            ("entityShadows", "true"),
            ("graphicsMode", "1"),
            ("graphicsPreset", "\"custom\""),
            ("cutoutLeaves", "true"),
            ("improvedTransparency", "false"),
            ("weatherRadius", "10"),
            ("cloudRange", "128"),
            ("maxAnisotropyBit", "2"),
            ("fancyGraphics", "true"),
            ("biomeBlendRadius", "3"),
            ("renderClouds", "\"true\""),
            ("entityDistanceScaling", "1.25"),
        ],
        _ => &[],
    }
}

/// Applies a preset; returns the changed keys (empty when options.txt does not exist yet).
pub fn apply(game_dir: &Path, preset: &str) -> std::io::Result<Vec<String>> {
    let file = game_dir.join("options.txt");
    if !file.is_file() {
        return Ok(Vec::new());
    }
    let backup = game_dir.join(BACKUP);
    if !backup.exists() {
        std::fs::copy(&file, &backup)?;
    }
    let text = std::fs::read_to_string(&file)?;
    let wanted = values(preset);
    let mut changed = Vec::new();
    let mut out = Vec::new();
    for line in text.lines() {
        let key = line.find(':').filter(|c| *c > 0).map(|c| &line[..c]);
        match key.and_then(|k| wanted.iter().find(|(w, _)| *w == k)) {
            Some((k, v)) => {
                // renderClouds is quoted since 1.13 ("fast"), plain before (fast)
                let quoted = line[k.len() + 1..].starts_with('"');
                let value = if *k == "renderClouds" && !quoted { v.replace('"', "") } else { v.to_string() };
                let next = format!("{k}:{value}");
                if next != line {
                    changed.push(k.to_string());
                }
                out.push(next);
            }
            None => out.push(line.to_string()),
        }
    }
    if !changed.is_empty() {
        crate::fsutil::write_atomically(&file, (out.join("\n") + "\n").as_bytes())?;
    }
    Ok(changed)
}

/// Restores options.txt from the backup taken before the first preset; false without one.
pub fn restore(game_dir: &Path) -> std::io::Result<bool> {
    let backup = game_dir.join(BACKUP);
    if !backup.is_file() {
        return Ok(false);
    }
    std::fs::copy(&backup, game_dir.join("options.txt"))?;
    std::fs::remove_file(backup)?;
    Ok(true)
}

/// The preset the current options.txt matches exactly (all its known keys), or None.
pub fn current(game_dir: &Path) -> Option<&'static str> {
    let text = std::fs::read_to_string(game_dir.join("options.txt")).ok()?;
    let now: std::collections::HashMap<&str, String> =
        text.lines().filter_map(|l| l.find(':').filter(|c| *c > 0).map(|c| (&l[..c], l[c + 1..].replace('"', "")))).collect();
    PRESETS.iter().copied().find(|p| {
        let mut seen = 0;
        let all = values(p).iter().all(|(k, v)| match now.get(k) {
            Some(n) => {
                seen += 1;
                *n == v.replace('"', "")
            }
            None => true,
        });
        all && seen > 0
    })
}

fn java_name(component: &str) -> String {
    match component {
        "jre-legacy" => "Java 8",
        "java-runtime-alpha" => "Java 16",
        "java-runtime-beta" | "java-runtime-gamma" | "java-runtime-gamma-snapshot" => "Java 17",
        "java-runtime-delta" => "Java 21",
        "java-runtime-epsilon" => "Java 25",
        other => other,
    }
    .to_string()
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PerfInfo {
    preset: Option<&'static str>,
    has_options: bool,
    has_backup: bool,
    cpu_threads: usize,
    /// "Java 21" for Lumora's own runtime, None = the one Mojang names for the version
    java: Option<String>,
    performance_flags: bool,
    max_memory_mb: u32,
    last_benchmark: Option<crate::library::Run>,
}

/// Graphics adapters and total RAM (the GPU query takes a moment: PowerShell on Windows).
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemInfo {
    gpus: Vec<String>,
    total_ram_mb: u64,
}

#[tauri::command]
pub async fn perf_system() -> SystemInfo {
    let gpus = tauri::async_runtime::spawn_blocking(crate::diagnostics::gpu_names).await.unwrap_or_default();
    SystemInfo { gpus, total_ram_mb: crate::settings::total_ram_mb() }
}

#[tauri::command]
pub fn perf_info(state: State<'_, AppState>, instance: String) -> CmdResult<PerfInfo> {
    let dir = state.game.instance_game_dir(&instance)?;
    let (config, paths) = state.game.config();
    let last_benchmark = crate::library::benchmarks(&paths.root().join("diagnostics"), &instance).pop();
    let info = state.game.instance_list().into_iter().find(|i| i.key == instance);
    let java = info
        .filter(|i| i.lumora_client && i.built_in)
        .and_then(|i| state.game.catalog().profiles.iter().find(|p| Some(&p.id) == i.profile_id.as_ref()).and_then(|p| p.java_component.clone()))
        .map(|c| java_name(&c));
    Ok(PerfInfo {
        preset: current(&dir),
        has_options: dir.join("options.txt").is_file(),
        has_backup: dir.join(BACKUP).is_file(),
        cpu_threads: std::thread::available_parallelism().map(|n| n.get()).unwrap_or(1),
        java,
        performance_flags: config.bool_or("performanceFlags", true),
        max_memory_mb: config.max_memory_mb(),
        last_benchmark,
    })
}

/// Applies a graphics preset (refused while the game of this instance runs: it rewrites options.txt on exit).
#[tauri::command]
pub fn perf_apply(state: State<'_, AppState>, instance: String, preset: String) -> CmdResult<Vec<String>> {
    if !PRESETS.contains(&preset.as_str()) {
        return Err(GameError::plain(format!("unknown preset {preset}")).into());
    }
    let dir = state.game.instance_game_dir(&instance)?;
    if state.game.game_running_in(&dir) {
        return Err(UiError { key: "perf.profile.quit_game".into(), args: vec![] });
    }
    let changed = apply(&dir, &preset).map_err(|e| UiError::from(GameError::from(e)))?;
    log::info!("Graphics preset {preset} applied to {}: {changed:?}", dir.display());
    Ok(changed)
}

#[tauri::command]
pub fn perf_restore(state: State<'_, AppState>, instance: String) -> CmdResult<bool> {
    let dir = state.game.instance_game_dir(&instance)?;
    if state.game.game_running_in(&dir) {
        return Err(UiError { key: "perf.profile.quit_game".into(), args: vec![] });
    }
    restore(&dir).map_err(|e| UiError::from(GameError::from(e)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn applies_detects_and_restores_presets() {
        let d = tempfile::tempdir().unwrap();
        let original = "version:3955\nrenderDistance:12\nrenderClouds:true\nmaxFps:120\nfov:0.0\n";
        std::fs::write(d.path().join("options.txt"), original).unwrap();
        assert_eq!(current(d.path()), None);
        let changed = apply(d.path(), "max_fps").unwrap();
        assert_eq!(changed, vec!["renderDistance", "renderClouds", "maxFps"]);
        let now = std::fs::read_to_string(d.path().join("options.txt")).unwrap();
        assert_eq!(now, "version:3955\nrenderDistance:8\nrenderClouds:false\nmaxFps:260\nfov:0.0\n", "unquoted clouds stay unquoted");
        assert_eq!(current(d.path()), Some("max_fps"));
        apply(d.path(), "quality").unwrap();
        assert_eq!(current(d.path()), Some("quality"));
        assert!(restore(d.path()).unwrap());
        assert_eq!(std::fs::read_to_string(d.path().join("options.txt")).unwrap(), original, "the backup is the first original");
        assert!(!restore(d.path()).unwrap());
        assert!(apply(&d.path().join("missing"), "balanced").unwrap().is_empty());
    }

    /// 1.21.11 and newer: the parts of the former graphics mode.
    #[test]
    fn sets_the_new_graphics_keys() {
        let d = tempfile::tempdir().unwrap();
        let file = d.path().join("options.txt");
        std::fs::write(&file, "graphicsPreset:\"fancy\"\ncutoutLeaves:true\nweatherRadius:10\ncloudRange:128\nimprovedTransparency:true\n").unwrap();
        apply(d.path(), "max_fps").unwrap();
        assert_eq!(
            std::fs::read_to_string(&file).unwrap(),
            "graphicsPreset:\"custom\"\ncutoutLeaves:false\nweatherRadius:5\ncloudRange:32\nimprovedTransparency:false\n"
        );
        assert_eq!(current(d.path()), Some("max_fps"));
    }
}
