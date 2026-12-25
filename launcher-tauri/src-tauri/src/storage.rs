//! Einstellungen › Speicher, ported from the Java launcher's `StorageUsage` and `Housekeeping`: how much space the
//! launcher uses by category, clearing what it can download again, and the clean-up at start (download cache limit,
//! old game logs). Every delete stays inside the data folder and never follows links; the standard game folder
//! (.minecraft) belongs to the player and is neither counted nor cleared.

use std::io;
use std::path::{Path, PathBuf};
use std::time::{Duration, SystemTime};

use serde::Serialize;

use crate::paths::LauncherPaths;

/// Launcher logs and compressed game logs older than this count as unused.
const OLD_LOGS: Duration = Duration::from_secs(14 * 24 * 3600);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Kind {
    Runtimes,
    Cache,
    Libraries,
    Assets,
    Versions,
    Logs,
    Crashes,
    Worlds,
    Mods,
    Packs,
    Screenshots,
    Configs,
    Other,
}

impl Kind {
    pub const ALL: [Kind; 13] = [
        Kind::Runtimes,
        Kind::Cache,
        Kind::Libraries,
        Kind::Assets,
        Kind::Versions,
        Kind::Logs,
        Kind::Crashes,
        Kind::Worlds,
        Kind::Mods,
        Kind::Packs,
        Kind::Screenshots,
        Kind::Configs,
        Kind::Other,
    ];

    /// The launcher can restore it (download again), so "Leeren" is offered.
    pub fn clearable(self) -> bool {
        matches!(self, Kind::Runtimes | Kind::Cache | Kind::Libraries | Kind::Assets | Kind::Versions | Kind::Logs | Kind::Crashes)
    }

    pub fn parse(s: &str) -> Option<Kind> {
        Kind::ALL.into_iter().find(|k| serde_json::to_value(k).ok().and_then(|v| v.as_str().map(|x| x == s)).unwrap_or(false))
    }
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Category {
    pub kind: Kind,
    pub bytes: u64,
    pub files: u64,
    pub clearable: bool,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Report {
    pub categories: Vec<Category>,
    pub total: u64,
    /// -1 when unknown
    pub disk_free: i64,
    pub disk_total: i64,
    pub unused_bytes: u64,
    pub unused_files: u64,
}

pub struct Storage<'a> {
    pub paths: &'a LauncherPaths,
}

impl Storage<'_> {
    /// Walks the data folder once; can take a few seconds (assets are many small files).
    pub fn scan(&self) -> Report {
        let root = self.paths.root();
        let mut out = Vec::new();
        let (mut known, mut known_files) = (0u64, 0u64);
        for k in Kind::ALL {
            if k == Kind::Other {
                continue;
            }
            let (mut bytes, mut files) = (0, 0);
            for d in self.dirs(k) {
                let (b, f) = size(&d);
                bytes += b;
                files += f;
            }
            known += bytes;
            known_files += files;
            out.push(Category { kind: k, bytes, files, clearable: k.clearable() });
        }
        let (all, all_files) = size(root);
        out.push(Category { kind: Kind::Other, bytes: all.saturating_sub(known), files: all_files.saturating_sub(known_files), clearable: false });
        let (disk_free, disk_total) = disk_space(if root.is_dir() { root } else { root.parent().unwrap_or(root) });
        let (mut unused_bytes, mut unused_files) = (0, 0);
        for p in self.unused_files() {
            if let Ok(m) = std::fs::symlink_metadata(&p) {
                unused_bytes += m.len();
                unused_files += 1;
            }
        }
        Report { categories: out, total: all, disk_free, disk_total, unused_bytes, unused_files }
    }

    /// The folders of a category (existing or not).
    pub fn dirs(&self, k: Kind) -> Vec<PathBuf> {
        let root = self.paths.root();
        match k {
            Kind::Runtimes => vec![self.paths.runtimes()],
            Kind::Cache => vec![root.join("cache")],
            Kind::Libraries => vec![self.paths.libraries()],
            Kind::Assets => vec![self.paths.assets()],
            Kind::Versions => vec![self.paths.versions()],
            Kind::Logs => {
                let mut v = vec![self.paths.logs()];
                v.extend(self.instance_dirs("logs"));
                v
            }
            Kind::Crashes => self.instance_dirs("crash-reports"),
            Kind::Worlds => self.instance_dirs("saves"),
            Kind::Mods => self.instance_dirs("mods"),
            Kind::Packs => {
                let mut v = self.instance_dirs("resourcepacks");
                v.extend(self.instance_dirs("shaderpacks"));
                v
            }
            Kind::Screenshots => self.instance_dirs("screenshots"),
            Kind::Configs => self.instance_dirs("config"),
            Kind::Other => vec![root.to_path_buf()],
        }
    }

    /// The folder "Ordner öffnen" shows: the category's only folder, else the instances folder.
    pub fn folder(&self, k: Kind) -> PathBuf {
        let dirs = self.dirs(k);
        if dirs.len() == 1 {
            dirs[0].clone()
        } else {
            self.paths.root().join("instances")
        }
    }

    /// Deletes the contents of a clearable category (the folders stay); returns the freed bytes.
    pub fn clear(&self, k: Kind) -> io::Result<u64> {
        if !k.clearable() {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, format!("{k:?} is not managed by the launcher")));
        }
        let mut freed = 0;
        for d in self.dirs(k) {
            freed += self.delete_contents(&d)?;
        }
        log::info!("Storage: cleared {k:?} ({freed} bytes)");
        Ok(freed)
    }

    /// Files nobody needs any more: the download cache (mods are copied into the instances), extracted natives
    /// (extracted again at the next start) and logs older than two weeks.
    pub fn unused_files(&self) -> Vec<PathBuf> {
        let mut out = Vec::new();
        collect(&self.paths.root().join("cache").join("mods"), &|_| true, &mut out);
        for inst in self.instances() {
            collect(&inst.join(".natives"), &|_| true, &mut out);
            collect(&inst.join("logs"), &|p| name(p).ends_with(".log.gz") && old(p, OLD_LOGS), &mut out);
        }
        collect(&self.paths.logs(), &|p| old(p, OLD_LOGS) && name(p) != "latest.log", &mut out);
        out
    }

    pub fn clear_unused(&self) -> u64 {
        let mut freed = 0;
        for p in self.unused_files() {
            let size = std::fs::symlink_metadata(&p).map(|m| m.len()).unwrap_or(0);
            match std::fs::remove_file(&p) {
                Ok(()) => freed += size,
                Err(e) => log::warn!("Could not delete {}: {e}", p.display()),
            }
        }
        log::info!("Storage: removed unused files ({freed} bytes)");
        freed
    }

    /// The own instances and the version folders of the standard folder (`data/`: Lumora settings, natives).
    fn instances(&self) -> Vec<PathBuf> {
        let mut out = Vec::new();
        for name in ["instances", "data"] {
            let Ok(rd) = std::fs::read_dir(self.paths.root().join(name)) else { continue };
            let mut dirs: Vec<PathBuf> = rd.flatten().filter(|e| e.file_type().is_ok_and(|t| t.is_dir())).map(|e| e.path()).collect();
            dirs.sort();
            out.extend(dirs);
        }
        out
    }

    fn instance_dirs(&self, sub: &str) -> Vec<PathBuf> {
        self.instances().into_iter().map(|i| i.join(sub)).collect()
    }

    /// Deletes everything below `dir` (not `dir` itself). Links are removed as links, never followed.
    fn delete_contents(&self, dir: &Path) -> io::Result<u64> {
        if !std::fs::symlink_metadata(dir).is_ok_and(|m| m.is_dir()) {
            return Ok(0);
        }
        let root = std::fs::canonicalize(self.paths.root())?;
        let target = std::fs::canonicalize(dir)?;
        if !target.starts_with(&root) || target == root {
            return Err(io::Error::other(format!("Folder is not inside the Lumora directory: {}", dir.display())));
        }
        let mut freed = 0;
        for e in std::fs::read_dir(&target)? {
            freed += remove_tree(&e?.path())?;
        }
        Ok(freed)
    }
}

/// Removes a file, a link (only the link) or a folder with its contents; returns the bytes of regular files.
fn remove_tree(p: &Path) -> io::Result<u64> {
    let m = std::fs::symlink_metadata(p)?;
    let ft = m.file_type();
    if ft.is_symlink() {
        // a directory link or junction is removed like an empty folder, a file link like a file
        return std::fs::remove_dir(p).or_else(|_| std::fs::remove_file(p)).map(|_| 0);
    }
    if ft.is_dir() {
        let mut freed = 0;
        for e in std::fs::read_dir(p)? {
            freed += remove_tree(&e?.path())?;
        }
        std::fs::remove_dir(p)?;
        return Ok(freed);
    }
    std::fs::remove_file(p)?;
    Ok(m.len())
}

fn name(p: &Path) -> String {
    p.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default()
}

fn old(p: &Path, age: Duration) -> bool {
    std::fs::metadata(p).and_then(|m| m.modified()).is_ok_and(|t| SystemTime::now().duration_since(t).is_ok_and(|d| d > age))
}

/// Regular files below `dir` that match, without following links.
fn collect(dir: &Path, filter: &dyn Fn(&Path) -> bool, out: &mut Vec<PathBuf>) {
    let Ok(rd) = std::fs::read_dir(dir) else { return };
    if !std::fs::symlink_metadata(dir).is_ok_and(|m| m.is_dir()) {
        return;
    }
    for e in rd.flatten() {
        let Ok(t) = e.file_type() else { continue };
        let p = e.path();
        if t.is_dir() {
            collect(&p, filter, out);
        } else if t.is_file() && filter(&p) {
            out.push(p);
        }
    }
}

/// (bytes, files) below a folder, without following links.
pub fn size(dir: &Path) -> (u64, u64) {
    let mut s = (0, 0);
    if !std::fs::symlink_metadata(dir).is_ok_and(|m| m.is_dir()) {
        return s;
    }
    walk_size(dir, &mut s);
    s
}

fn walk_size(dir: &Path, s: &mut (u64, u64)) {
    let Ok(rd) = std::fs::read_dir(dir) else { return };
    for e in rd.flatten() {
        let Ok(t) = e.file_type() else { continue };
        if t.is_dir() {
            walk_size(&e.path(), s);
        } else if t.is_file() {
            if let Ok(m) = e.metadata() {
                s.0 += m.len();
                s.1 += 1;
            }
        }
    }
}

#[cfg(windows)]
pub(crate) fn disk_space(dir: &Path) -> (i64, i64) {
    use std::os::windows::ffi::OsStrExt;
    use windows::core::PCWSTR;
    use windows::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;
    let wide: Vec<u16> = dir.as_os_str().encode_wide().chain(std::iter::once(0)).collect();
    let (mut free, mut total) = (0u64, 0u64);
    // SAFETY: a NUL-terminated path and valid out pointers for the call's duration
    match unsafe { GetDiskFreeSpaceExW(PCWSTR(wide.as_ptr()), Some(&mut free), Some(&mut total), None) } {
        Ok(()) => (free as i64, total as i64),
        Err(e) => {
            log::warn!("Disk space unknown: {e}");
            (-1, -1)
        }
    }
}

/// Free (for this user) and total bytes of the volume `dir` is on.
#[cfg(target_os = "macos")]
pub(crate) fn disk_space(dir: &Path) -> (i64, i64) {
    use std::os::unix::ffi::OsStrExt;
    let Ok(path) = std::ffi::CString::new(dir.as_os_str().as_bytes()) else { return (-1, -1) };
    // statfs, because the block counts of statvfs only have 32 bits on macOS
    // SAFETY: all zeros is a valid statfs; path is NUL-terminated and both live for the call
    let mut s: libc::statfs = unsafe { std::mem::zeroed() };
    if unsafe { libc::statfs(path.as_ptr(), &mut s) } != 0 {
        log::warn!("Disk space unknown: {}", io::Error::last_os_error());
        return (-1, -1);
    }
    let bytes = |blocks: u64| i64::try_from(blocks.saturating_mul(u64::from(s.f_bsize))).unwrap_or(i64::MAX);
    (bytes(s.f_bavail), bytes(s.f_blocks))
}

#[cfg(not(any(windows, target_os = "macos")))]
pub(crate) fn disk_space(_dir: &Path) -> (i64, i64) {
    (-1, -1)
}

// ---- clean-up at start

/// Deletes the oldest files of the download cache until it is at most `max_bytes` (0 = no limit); returns the bytes freed.
pub fn prune_cache(cache: &Path, max_bytes: u64) -> u64 {
    if max_bytes == 0 || !cache.is_dir() {
        return 0;
    }
    let mut files = Vec::new();
    collect(cache, &|_| true, &mut files);
    let mut entries: Vec<(PathBuf, u64, SystemTime)> = files
        .into_iter()
        .filter_map(|p| std::fs::symlink_metadata(&p).ok().map(|m| (p, m.len(), m.modified().unwrap_or(SystemTime::UNIX_EPOCH))))
        .collect();
    let total: u64 = entries.iter().map(|e| e.1).sum();
    entries.sort_by_key(|e| e.2);
    let mut freed = 0;
    for (p, size, _) in entries {
        if total - freed <= max_bytes {
            break;
        }
        match std::fs::remove_file(&p) {
            Ok(()) => freed += size,
            Err(e) => log::warn!("Could not delete {}: {e}", p.display()),
        }
    }
    if freed > 0 {
        log::info!("Download cache over its limit: freed {freed} bytes");
    }
    freed
}

/// Minecraft's archived logs ("2026-11-14-1.log.gz"); latest.log and debug.log stay.
pub(crate) fn archived_log(name: &str) -> bool {
    static RE: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| regex::Regex::new(r"^\d{4}-\d{2}-\d{2}-\d+\.log(\.gz)?$").expect("valid regex"));
    RE.is_match(name)
}

/// Deletes archived game logs older than `days` in `instances/<id>/logs`; 0 days = keep. Returns the count.
pub fn delete_old_logs(paths: &LauncherPaths, days: u32) -> usize {
    if days == 0 {
        return 0;
    }
    let age = Duration::from_secs(u64::from(days) * 24 * 3600);
    let Ok(rd) = std::fs::read_dir(paths.root().join("instances")) else { return 0 };
    let mut deleted = 0;
    for inst in rd.flatten() {
        let logs = inst.path().join("logs");
        if !std::fs::symlink_metadata(&logs).is_ok_and(|m| m.is_dir()) {
            continue;
        }
        let Ok(files) = std::fs::read_dir(&logs) else { continue };
        for f in files.flatten() {
            let p = f.path();
            if archived_log(&name(&p)) && f.file_type().is_ok_and(|t| t.is_file()) && old(&p, age) && std::fs::remove_file(&p).is_ok() {
                deleted += 1;
            }
        }
    }
    if deleted > 0 {
        log::info!("Deleted {deleted} game logs older than {days} days");
    }
    deleted
}

#[cfg(test)]
mod tests {
    use super::*;

    fn touch(p: &Path, bytes: usize) {
        std::fs::create_dir_all(p.parent().unwrap()).unwrap();
        std::fs::write(p, vec![0u8; bytes]).unwrap();
    }

    #[test]
    fn scans_and_clears_only_inside() {
        let d = tempfile::tempdir().unwrap();
        let paths = LauncherPaths::new(d.path().to_path_buf());
        touch(&d.path().join("libraries/a.jar"), 100);
        touch(&d.path().join("instances/x/saves/w/level.dat"), 50);
        touch(&d.path().join("instances/x/logs/latest.log"), 10);
        touch(&d.path().join("other.txt"), 5);
        let s = Storage { paths: &paths };
        let r = s.scan();
        let get = |k: Kind| r.categories.iter().find(|c| c.kind == k).unwrap().bytes;
        assert_eq!(get(Kind::Libraries), 100);
        assert_eq!(get(Kind::Worlds), 50);
        assert_eq!(get(Kind::Logs), 10);
        assert_eq!(get(Kind::Other), 5);
        assert_eq!(r.total, 165);
        assert!(s.clear(Kind::Worlds).is_err());
        assert_eq!(s.clear(Kind::Libraries).unwrap(), 100);
        assert!(d.path().join("libraries").is_dir());
        assert!(d.path().join("instances/x/saves/w/level.dat").is_file());
    }

    #[cfg(any(windows, target_os = "macos"))]
    #[test]
    fn disk_space_is_known() {
        let d = tempfile::tempdir().unwrap();
        let (free, total) = disk_space(d.path());
        assert!(free > 0 && total >= free && total > 1 << 30, "{free} of {total}");
        assert_eq!(disk_space(&d.path().join("missing")), (-1, -1));
    }

    #[test]
    fn prunes_oldest_first() {
        let d = tempfile::tempdir().unwrap();
        touch(&d.path().join("a"), 600);
        std::thread::sleep(Duration::from_millis(20));
        touch(&d.path().join("b"), 600);
        assert_eq!(prune_cache(d.path(), 1000), 600);
        assert!(!d.path().join("a").exists());
        assert!(d.path().join("b").exists());
        assert_eq!(prune_cache(d.path(), 0), 0);
    }

    #[test]
    fn archived_logs_only() {
        assert!(archived_log("2026-11-14-1.log.gz"));
        assert!(!archived_log("latest.log"));
        assert!(!archived_log("debug.log"));
        assert_eq!(Kind::parse("worlds"), Some(Kind::Worlds));
        assert_eq!(Kind::parse("nope"), None);
    }
}
