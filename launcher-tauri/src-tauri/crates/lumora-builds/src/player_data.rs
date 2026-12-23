//! The Lumora settings of a player when builds with different data formats use them. Only the folders in [`PARTS`] are
//! ever touched, and nothing is replaced without a backup next to it.

use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use crate::error::{Error, Result};
use crate::layout::write_atomically;

/// The parts of a Lumora data folder that belong to the settings.
pub const PARTS: [&str; 2] = ["config", "addons"];
const VERSION: &str = ".lumora-data-version";
/// Data written before versions were recorded.
const FIRST: u32 = 1;
const KEEP_BACKUPS: usize = 5;

/// What to do when the settings are newer than the build.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Downgrade {
    /// Go back to the newest backup this build can read (the current settings are backed up first).
    Backup,
    /// Leave the settings alone and use separate ones for builds of this format.
    Separate,
}

/// Starts separate settings (snapshots) as a copy of the normal ones. Existing ones are never overwritten.
pub fn seed(from: &Path, to: &Path) -> Result<()> {
    if to.exists() {
        return Ok(());
    }
    std::fs::create_dir_all(to.parent().unwrap_or(to))?;
    let tmp = tempfile::Builder::new().prefix(".seed-").tempdir_in(to.parent().unwrap_or(to))?;
    copy_parts(from, tmp.path())?;
    if from.join(VERSION).is_file() {
        std::fs::copy(from.join(VERSION), tmp.path().join(VERSION))?;
    }
    std::fs::rename(tmp.keep(), to)?;
    Ok(())
}

/// The data folder a build with data format `schema` may use. Settings of an older format are backed up into `backups`
/// before the build converts them; for newer ones `choice` decides.
pub fn prepare(dir: &Path, backups: &Path, schema: u32, choice: Option<Downgrade>) -> Result<PathBuf> {
    let have = version(dir);
    if have == schema {
        mark(dir, schema)?;
        return Ok(dir.to_path_buf());
    }
    if have < schema {
        if PARTS.iter().any(|p| dir.join(p).is_dir()) {
            backup(dir, backups, have)?;
        }
        mark(dir, schema)?;
        return Ok(dir.to_path_buf());
    }
    let separate = dir.join(format!("data-v{schema}"));
    if separate.is_dir() && choice != Some(Downgrade::Backup) {
        return Ok(separate);
    }
    match choice {
        None => Err(Error::DataNewer { have, need: schema }),
        Some(Downgrade::Separate) => {
            mark(&separate, schema)?;
            Ok(separate)
        }
        Some(Downgrade::Backup) => {
            let (from, old) = list(backups).into_iter().rfind(|(_, v)| *v <= schema).ok_or(Error::NoBackup)?;
            backup(dir, backups, have)?;
            restore(&from, dir)?;
            mark(dir, old)?;
            prepare(dir, backups, schema, None)
        }
    }
}

fn version(dir: &Path) -> u32 {
    std::fs::read_to_string(dir.join(VERSION)).ok().and_then(|s| s.trim().parse().ok()).unwrap_or(FIRST)
}

fn mark(dir: &Path, schema: u32) -> Result<()> {
    if std::fs::read_to_string(dir.join(VERSION)).is_ok_and(|s| s.trim() == schema.to_string()) {
        return Ok(());
    }
    write_atomically(&dir.join(VERSION), schema.to_string().as_bytes())
}

/// Backups (`<number>-v<format>`), oldest first.
fn list(backups: &Path) -> Vec<(PathBuf, u32)> {
    let mut all: Vec<(u128, PathBuf, u32)> = std::fs::read_dir(backups)
        .into_iter()
        .flatten()
        .flatten()
        .filter_map(|e| {
            let name = e.file_name().into_string().ok()?;
            let (time, v) = name.split_once("-v")?;
            Some((time.parse().ok()?, e.path(), v.parse().ok()?))
        })
        .collect();
    all.sort();
    all.into_iter().map(|(_, p, v)| (p, v)).collect()
}

fn backup(dir: &Path, backups: &Path, have: u32) -> Result<()> {
    std::fs::create_dir_all(backups)?;
    let tmp = tempfile::Builder::new().prefix(".new-").tempdir_in(backups)?;
    copy_parts(dir, tmp.path())?;
    let now = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0);
    std::fs::rename(tmp.keep(), backups.join(format!("{now}-v{have}")))?;
    log::info!("Lumora settings (format {have}) backed up");
    let same: Vec<_> = list(backups).into_iter().filter(|(_, v)| *v == have).collect();
    for (old, _) in same.iter().take(same.len().saturating_sub(KEEP_BACKUPS)) {
        let _ = std::fs::remove_dir_all(old);
    }
    Ok(())
}

/// Every part is complete before it replaces the current one.
fn restore(from: &Path, dir: &Path) -> Result<()> {
    let tmp = tempfile::Builder::new().prefix(".restore-").tempdir_in(dir)?;
    copy_parts(from, &tmp.path().join("new"))?;
    std::fs::create_dir_all(tmp.path().join("old"))?;
    for p in PARTS {
        let (new, cur, old) = (tmp.path().join("new").join(p), dir.join(p), tmp.path().join("old").join(p));
        if cur.exists() {
            std::fs::rename(&cur, &old)?;
        }
        if new.exists() {
            if let Err(e) = std::fs::rename(&new, &cur) {
                let _ = std::fs::rename(&old, &cur);
                return Err(e.into());
            }
        }
    }
    Ok(())
}

fn copy_parts(from: &Path, to: &Path) -> Result<()> {
    std::fs::create_dir_all(to)?;
    for p in PARTS {
        if from.join(p).is_dir() {
            copy(&from.join(p), &to.join(p))?;
        }
    }
    Ok(())
}

fn copy(from: &Path, to: &Path) -> Result<()> {
    std::fs::create_dir_all(to)?;
    for e in std::fs::read_dir(from)? {
        let e = e?;
        let kind = e.file_type()?;
        if kind.is_dir() {
            copy(&e.path(), &to.join(e.file_name()))?;
        } else if kind.is_file() {
            std::fs::copy(e.path(), to.join(e.file_name()))?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn write(dir: &Path, text: &str) {
        std::fs::create_dir_all(dir.join("config/lumora")).unwrap();
        std::fs::write(dir.join("config/lumora/hud.json"), text).unwrap();
    }

    fn read(dir: &Path) -> String {
        std::fs::read_to_string(dir.join("config/lumora/hud.json")).unwrap()
    }

    #[test]
    fn upgrade_backs_up_and_downgrade_asks() {
        let d = tempfile::tempdir().unwrap();
        let (dir, backups) = (d.path().join("shared"), d.path().join("backups"));
        write(&dir, "one");
        std::fs::create_dir_all(dir.join("saves")).unwrap();
        assert_eq!(prepare(&dir, &backups, 1, None).unwrap(), dir);
        assert!(!backups.exists(), "the same format needs no backup");
        prepare(&dir, &backups, 2, None).unwrap();
        write(&dir, "two");
        assert_eq!(list(&backups).len(), 1);
        assert!(matches!(prepare(&dir, &backups, 1, None), Err(Error::DataNewer { have: 2, need: 1 })));
        assert_eq!(read(&dir), "two", "nothing happens before the player chose");

        let own = prepare(&dir, &backups, 1, Some(Downgrade::Separate)).unwrap();
        write(&own, "separate");
        assert_eq!(prepare(&dir, &backups, 1, None).unwrap(), own, "asked only once");
        assert_eq!(prepare(&dir, &backups, 2, None).unwrap(), dir);
        assert_eq!(read(&dir), "two");

        assert_eq!(prepare(&dir, &backups, 1, Some(Downgrade::Backup)).unwrap(), dir);
        assert_eq!(read(&dir), "one");
        assert!(dir.join("saves").is_dir(), "other folders are not touched");
        assert!(list(&backups).iter().any(|(p, v)| *v == 2 && read(p) == "two"), "the newer settings are kept");
    }

    #[test]
    fn no_backup_changes_nothing() {
        let d = tempfile::tempdir().unwrap();
        let (dir, backups) = (d.path().join("shared"), d.path().join("backups"));
        prepare(&dir, &backups, 3, None).unwrap();
        write(&dir, "three");
        assert!(matches!(prepare(&dir, &backups, 1, Some(Downgrade::Backup)), Err(Error::NoBackup)));
        assert_eq!(read(&dir), "three");
    }

    #[test]
    fn snapshot_settings_start_as_a_copy() {
        let d = tempfile::tempdir().unwrap();
        let (from, to) = (d.path().join("shared"), d.path().join("snapshot"));
        write(&from, "mine");
        seed(&from, &to).unwrap();
        write(&to, "changed");
        seed(&from, &to).unwrap();
        assert_eq!((read(&from), read(&to)), ("mine".into(), "changed".into()));
    }
}
