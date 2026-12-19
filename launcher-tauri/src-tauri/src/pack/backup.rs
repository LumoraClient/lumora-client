//! Whole-instance backups as zip files below `<data>/backups/<instance>/`, as the Java launcher's `BackupManager`:
//! everything that makes the instance (mods, configs, packs, worlds, options, Lumora settings, instance.json), without
//! logs, crash reports, locks and caches. Restoring first backs up the current state, unpacks into a side folder
//! (safe paths only) and then swaps the folders, so a failure leaves the instance as it was. Instances in the shared
//! standard folder are not backed up (that folder belongs to Minecraft and every version).

use std::path::{Path, PathBuf};
use std::sync::LazyLock;
use std::time::SystemTime;

use regex::Regex;
use serde::Serialize;

use super::safezip::{self, Writer};

pub const KEEP: usize = 10;

/// Never part of a backup.
static SKIP: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(concat!(
        r"^((.*/)?(logs|crash-reports|\.natives)(/.*)?|.*\.lumora-running[^/]*\.lock|(.*/)?\.lumora/(staging|backups|client|packs|addon-assets)(/.*)?",
        r"|(.*/)?\.lumora/status[^/]*\.json|.*\.lumora-part)$"
    ))
    .unwrap()
});

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Backup {
    /// File name inside the instance's backup folder (the UI sends it back to restore or delete).
    pub name: String,
    #[serde(skip)]
    pub file: PathBuf,
    /// Milliseconds since 1970.
    pub created: i64,
    pub size: u64,
}

/// The backup folder of an instance (`<data>/backups/<key with ':' → '_'>`).
pub fn folder(data_root: &Path, key: &str) -> PathBuf {
    data_root.join("backups").join(key.replace(':', "_"))
}

fn millis(t: SystemTime) -> i64 {
    t.duration_since(SystemTime::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

pub fn list(dir: &Path) -> Vec<Backup> {
    let mut out: Vec<Backup> = std::fs::read_dir(dir)
        .map(|r| {
            r.flatten()
                .filter(|e| e.file_name().to_string_lossy().ends_with(".zip"))
                .filter_map(|e| {
                    let m = e.metadata().ok()?;
                    Some(Backup { name: e.file_name().to_string_lossy().into(), file: e.path(), created: millis(m.modified().ok()?), size: m.len() })
                })
                .collect()
        })
        .unwrap_or_default();
    out.sort_by(|a, b| b.created.cmp(&a.created).then(b.name.cmp(&a.name)));
    out
}

/// A backup of this instance by file name (only names inside its backup folder).
pub fn find(dir: &Path, name: &str) -> std::io::Result<Backup> {
    let file = crate::fsutil::resolve_inside(dir, name)?;
    list(dir).into_iter().find(|b| b.file == file).ok_or_else(|| std::io::Error::new(std::io::ErrorKind::NotFound, "backup not found"))
}

fn stamp() -> String {
    let ms = millis(SystemTime::now());
    let secs = ms.div_euclid(1000);
    let (days, rem) = (secs.div_euclid(86_400), secs.rem_euclid(86_400));
    // civil date from days since 1970 (UTC), as Java's yyyy-MM-dd_HH-mm-ss-SSS
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!("{y:04}-{m:02}-{d:02}_{:02}-{:02}-{:02}-{:03}", rem / 3600, rem % 3600 / 60, rem % 60, ms.rem_euclid(1000))
}

/// Writes a new backup of `root` into `dir` and keeps the newest [`KEEP`]. `progress` gets (files done, files total).
pub fn create(root: &Path, dir: &Path, progress: &dyn Fn(usize, usize)) -> std::io::Result<Backup> {
    let files: Vec<(String, PathBuf)> = safezip::walk(root)?.into_iter().filter(|(rel, _)| !SKIP.is_match(rel)).collect();
    std::fs::create_dir_all(dir)?;
    // a unique name: a backup taken right before a restore must never replace the one being restored
    let base = stamp();
    let mut target = dir.join(format!("{base}.zip"));
    let mut n = 2;
    while target.exists() {
        target = dir.join(format!("{base}-{n}.zip"));
        n += 1;
    }
    let mut w = Writer::create(&target)?;
    let r = (|| -> std::io::Result<()> {
        for (k, (rel, p)) in files.iter().enumerate() {
            w.file(rel, p)?;
            progress(k + 1, files.len());
        }
        Ok(())
    })();
    if let Err(e) = r {
        w.abort();
        return Err(e);
    }
    w.finish()?;
    prune(dir);
    log::info!("Backup {}: {} files", target.display(), files.len());
    let size = std::fs::metadata(&target)?.len();
    Ok(Backup { name: target.file_name().unwrap_or_default().to_string_lossy().into(), file: target, created: millis(SystemTime::now()), size })
}

fn prune(dir: &Path) {
    for b in list(dir).into_iter().skip(KEEP) {
        if let Err(e) = std::fs::remove_file(&b.file) {
            log::warn!("Could not prune backup: {e}");
        }
    }
}

/// Replaces `root` with the backup; the current state is backed up first (so a restore can be undone). The caller
/// makes sure the instance is not running.
pub fn restore(root: &Path, dir: &Path, backup: &Backup) -> std::io::Result<()> {
    if !backup.file.starts_with(dir) {
        return Err(std::io::Error::other("backup outside the backup folder refused"));
    }
    create(root, dir, &|_, _| {})?;
    let name = root.file_name().unwrap_or_default().to_string_lossy().to_string();
    let side = root.with_file_name(format!("{name}.restoring"));
    let old = root.with_file_name(format!("{name}.before-restore"));
    let _ = std::fs::remove_dir_all(&side);
    let _ = std::fs::remove_dir_all(&old);
    std::fs::create_dir_all(&side)?;
    let unpacked = safezip::open(&backup.file).and_then(|mut z| safezip::extract(&mut z, "", &side, &|_| true, &|| false));
    if let Err(e) = unpacked {
        let _ = std::fs::remove_dir_all(&side);
        return Err(e);
    }
    std::fs::rename(root, &old)?;
    if let Err(e) = std::fs::rename(&side, root) {
        std::fs::rename(&old, root)?;
        let _ = std::fs::remove_dir_all(&side);
        return Err(e);
    }
    let _ = std::fs::remove_dir_all(&old);
    log::info!("Restored {} from {}", root.display(), backup.name);
    Ok(())
}

pub fn delete(dir: &Path, backup: &Backup) -> std::io::Result<()> {
    if !backup.file.starts_with(dir) {
        return Err(std::io::Error::other("backup outside the backup folder refused"));
    }
    std::fs::remove_file(&backup.file)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn backs_up_restores_and_prunes() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("inst");
        let backups = folder(dir.path(), "custom:inst");
        assert!(backups.ends_with("backups/custom_inst"));
        std::fs::create_dir_all(root.join("minecraft/mods")).unwrap();
        std::fs::create_dir_all(root.join("minecraft/logs")).unwrap();
        std::fs::write(root.join("instance.json"), "{}").unwrap();
        std::fs::write(root.join("minecraft/mods/a.jar"), "a").unwrap();
        std::fs::write(root.join("minecraft/logs/latest.log"), "log").unwrap();
        let b = create(&root, &backups, &|_, _| {}).unwrap();
        assert!(b.name.ends_with(".zip") && b.name.len() >= 27, "{}", b.name);
        std::fs::remove_file(root.join("minecraft/mods/a.jar")).unwrap();
        std::fs::write(root.join("minecraft/mods/b.jar"), "b").unwrap();
        let found = find(&backups, &b.name).unwrap();
        restore(&root, &backups, &found).unwrap();
        assert!(root.join("minecraft/mods/a.jar").is_file());
        assert!(!root.join("minecraft/mods/b.jar").exists());
        assert!(!root.join("minecraft/logs").exists());
        assert_eq!(list(&backups).len(), 2, "the state before the restore was backed up too");
        assert!(find(&backups, "../x.zip").is_err());
        for _ in 0..KEEP {
            create(&root, &backups, &|_, _| {}).unwrap();
        }
        assert_eq!(list(&backups).len(), KEEP);
        let last = list(&backups).remove(0);
        delete(&backups, &last).unwrap();
        assert_eq!(list(&backups).len(), KEEP - 1);
    }
}
