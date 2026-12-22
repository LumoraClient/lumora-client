//! The launcher's resource packs in Minecraft's options.txt (`resourcePacks:[...]`), as the Java launcher's
//! `ResourcePackOptions`: a pack file is switched on once, when it first appears; what the player switches off in the
//! game stays off (`resourcepacks/.lumora-packs.json` remembers what was switched on). Packs go directly above
//! "vanilla"/"fabric", below the player's own; entries of older copies of the same pack are replaced.

use std::path::Path;

use serde::{Deserialize, Serialize};

use super::catalog::Artifact;
use super::error::GResult;
use crate::fsutil;

const STATE_FILE: &str = ".lumora-packs.json";
const KEY: &str = "resourcePacks:";
/// Entries of the former built-in theme and font packs.
const LEGACY_PREFIX: &str = "lumora:lumora_";

#[derive(Serialize, Deserialize, Default)]
struct State {
    #[serde(default)]
    activated: Vec<String>,
}

fn parse(json: &str) -> Vec<String> {
    match serde_json::from_str::<Vec<serde_json::Value>>(json) {
        Ok(a) => a.iter().filter_map(|v| v.as_str().map(str::to_string)).collect(),
        Err(e) => {
            log::warn!("Unreadable resourcePacks line in options.txt, keeping vanilla only: {e}");
            vec!["vanilla".into()]
        }
    }
}

pub fn apply(game_dir: &Path, enabled: &[Artifact]) -> GResult<()> {
    let options = game_dir.join("options.txt");
    let state_file = game_dir.join("resourcepacks").join(STATE_FILE);
    let mut state: State = std::fs::read_to_string(&state_file).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
    state.activated.retain(|x| x.starts_with("file/"));
    let mut lines: Vec<String> = match std::fs::read_to_string(&options) {
        Ok(s) => s.lines().map(str::to_string).collect(),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Vec::new(),
        // never replace a file that could not be read
        Err(e) => return Err(e.into()),
    };
    let idx = lines.iter().position(|l| l.starts_with(KEY));
    let mut packs = idx.map_or_else(|| vec!["vanilla".to_string()], |i| parse(&lines[i][KEY.len()..]));
    let before = packs.clone();

    // Minecraft empties the list after a resource loading error; that is no choice of the player (who keeps at least
    // "vanilla" when switching packs off): start over
    if packs.is_empty() {
        state.activated.clear();
    }
    let count = packs.len();
    packs.retain(|p| !p.starts_with(LEGACY_PREFIX));
    if packs.len() < count && packs.is_empty() {
        packs.push("vanilla".into());
    }
    let entry = |a: &Artifact| format!("file/{}", a.file_name);
    // packs the launcher put there earlier but no longer installs
    let wanted: Vec<String> = enabled.iter().map(entry).collect();
    packs.retain(|p| wanted.contains(p) || !state.activated.contains(p));
    state.activated.retain(|p| wanted.contains(p));
    let mut at = packs.iter().rposition(|p| p == "vanilla" || p == "fabric").map_or(0, |i| i + 1);
    for a in enabled {
        let entry = entry(a);
        if state.activated.contains(&entry) {
            continue; // switched on before: what the player chose in the game since counts
        }
        if let Some(old) = a.replaces.as_deref().filter(|r| !r.trim().is_empty()) {
            let old = format!("file/{old}");
            packs.retain(|p| !p.starts_with(&old) || *p == entry);
        }
        if !packs.contains(&entry) {
            packs.insert(at.min(packs.len()), entry.clone());
            at += 1;
        }
        state.activated.push(entry);
    }
    if packs != before || idx.is_none() {
        let line = format!("{KEY}{}", serde_json::to_string(&packs)?);
        match idx {
            Some(i) => lines[i] = line,
            None => lines.push(line),
        }
        fsutil::write_atomically(&options, format!("{}\n", lines.join("\n")).as_bytes())?;
        log::info!("Resource packs in options.txt: {packs:?}");
    }
    fsutil::write_atomically(&state_file, serde_json::to_string_pretty(&state)?.as_bytes())?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pack(file: &str, replaces: Option<&str>) -> Artifact {
        serde_json::from_value(serde_json::json!({"id": file, "source": "MODRINTH", "fileName": file, "replaces": replaces})).unwrap()
    }

    fn line(d: &Path) -> String {
        std::fs::read_to_string(d.join("options.txt")).unwrap().lines().find(|l| l.starts_with(KEY)).unwrap()[KEY.len()..].to_string()
    }

    #[test]
    fn packs_are_switched_on_once_below_the_players_own() {
        let t = tempfile::tempdir().unwrap();
        let d = t.path();
        std::fs::write(d.join("options.txt"), "fov:0.5\nresourcePacks:[\"vanilla\",\"lumora:lumora_theme\",\"file/Leaves-1.zip\",\"file/Mine.zip\"]\n").unwrap();
        let packs = [pack("leaves-2.zip", Some("Leaves-")), pack("icons.zip", None)];
        apply(d, &packs).unwrap();
        assert_eq!(line(d), r#"["vanilla","file/leaves-2.zip","file/icons.zip","file/Mine.zip"]"#);
        assert!(std::fs::read_to_string(d.join("options.txt")).unwrap().starts_with("fov:0.5\n"));
        // switched off in the game: stays off
        std::fs::write(d.join("options.txt"), "resourcePacks:[\"vanilla\",\"file/leaves-2.zip\"]\n").unwrap();
        apply(d, &packs).unwrap();
        assert_eq!(line(d), r#"["vanilla","file/leaves-2.zip"]"#);
        // emptied by the game after an error: switched on again
        std::fs::write(d.join("options.txt"), "resourcePacks:[]\n").unwrap();
        apply(d, &packs).unwrap();
        assert_eq!(line(d), r#"["file/leaves-2.zip","file/icons.zip"]"#);
        // an update of a pack, and one that is no longer installed
        apply(d, &[pack("leaves-3.zip", None)]).unwrap();
        assert_eq!(line(d), r#"["file/leaves-3.zip"]"#);
    }

    #[test]
    fn a_new_instance_gets_the_line() {
        let t = tempfile::tempdir().unwrap();
        apply(t.path(), &[pack("a.zip", None)]).unwrap();
        assert_eq!(line(t.path()), r#"["vanilla","file/a.zip"]"#);
    }
}
