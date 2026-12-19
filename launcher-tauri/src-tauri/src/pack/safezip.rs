//! Reading archives from outside (modpacks, imports, backups) without trusting their paths or sizes, as the Java
//! launcher's `SafeZip`:
//! - entry paths must be relative: no leading slash or backslash, no drive letter, no `..` segment, no NUL;
//! - every target is resolved inside the destination;
//! - limits on the number of entries, the size of one entry and the total size (counted while unpacking, so a forged
//!   header does not help);
//! - files are written to a temporary name and moved into place when complete.

use std::fs::File;
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};

use zip::ZipArchive;

use crate::fsutil;

pub const MAX_ENTRIES: usize = 100_000;
pub const MAX_ENTRY_BYTES: u64 = 2 * 1024 * 1024 * 1024;
pub const MAX_TOTAL_BYTES: u64 = 8 * 1024 * 1024 * 1024;

pub type Zip = ZipArchive<File>;

pub fn open(file: &Path) -> io::Result<Zip> {
    let zip = ZipArchive::new(File::open(file)?).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e.to_string()))?;
    if zip.len() > MAX_ENTRIES {
        return Err(io::Error::other("archive has too many entries"));
    }
    Ok(zip)
}

/// The checked, normalised path of an entry (forward slashes), or an error if it is unsafe.
pub fn checked_name(name: &str) -> io::Result<String> {
    if name.is_empty() || name.contains('\0') {
        return Err(io::Error::other("invalid archive entry name"));
    }
    let n = name.replace('\\', "/");
    let b = n.as_bytes();
    if n.starts_with('/') || (b.len() >= 2 && b[0].is_ascii_alphabetic() && b[1] == b':') {
        return Err(io::Error::other(format!("absolute path in archive refused: {name}")));
    }
    if n.split('/').any(|s| s == "..") {
        return Err(io::Error::other(format!("path with .. in archive refused: {name}")));
    }
    Ok(n)
}

/// Checked names of all entries with their directory flag and stated size.
pub fn list(zip: &mut Zip) -> io::Result<Vec<(String, bool, u64)>> {
    let mut out = Vec::with_capacity(zip.len());
    for i in 0..zip.len() {
        let e = zip.by_index(i).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e.to_string()))?;
        let name = e.name().map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e.to_string()))?.to_string();
        out.push((checked_name(&name)?, e.is_dir(), e.size()));
    }
    Ok(out)
}

/// Reads one small entry completely (at most `max` bytes), or None if it does not exist.
pub fn read(zip: &mut Zip, name: &str, max: u64) -> io::Result<Option<Vec<u8>>> {
    let Ok(e) = zip.by_name(name) else { return Ok(None) };
    if e.is_dir() {
        return Ok(None);
    }
    let mut data = Vec::new();
    e.take(max + 1).read_to_end(&mut data)?;
    if data.len() as u64 > max {
        return Err(io::Error::other(format!("{name} is larger than {max} bytes")));
    }
    Ok(Some(data))
}

/// Unpacks all files below `prefix` (e.g. `"overrides/"`, empty = everything) into `destination`, keeping their path
/// below the prefix. Existing files are replaced only when `overwrite` accepts their relative path; otherwise they are
/// kept and not counted. Returns the number of files written; `cancelled` is asked between files.
pub fn extract(zip: &mut Zip, prefix: &str, destination: &Path, overwrite: &dyn Fn(&str) -> bool, cancelled: &dyn Fn() -> bool) -> io::Result<usize> {
    let mut out = 0;
    let mut total = 0u64;
    for i in 0..zip.len() {
        if cancelled() {
            return Err(io::Error::new(io::ErrorKind::Interrupted, "cancelled"));
        }
        let mut e = zip.by_index(i).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e.to_string()))?;
        let name = checked_name(&e.name().map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e.to_string()))?)?;
        if !name.starts_with(prefix) || e.is_dir() {
            continue;
        }
        let rel = &name[prefix.len()..];
        if rel.is_empty() || rel.ends_with('/') {
            continue;
        }
        let target = fsutil::resolve_relative(destination, rel.trim_start_matches("./"))?;
        let exists = target.exists();
        if exists && !overwrite(rel) {
            continue;
        }
        if target.is_dir() {
            return Err(io::Error::other(format!("archive file collides with a folder: {rel}")));
        }
        if let Some(parent) = target.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let tmp = part_name(&target);
        let mut size = 0u64;
        let result = (|| -> io::Result<()> {
            let mut os = File::create(&tmp)?;
            let mut buf = vec![0u8; 64 * 1024];
            loop {
                let r = e.read(&mut buf)?;
                if r == 0 {
                    break;
                }
                size += r as u64;
                total += r as u64;
                if size > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES {
                    return Err(io::Error::other(format!("archive content too large: {rel}")));
                }
                os.write_all(&buf[..r])?;
            }
            os.flush()
        })();
        if let Err(err) = result {
            let _ = std::fs::remove_file(&tmp);
            return Err(err);
        }
        move_replacing(&tmp, &target)?;
        out += 1;
    }
    Ok(out)
}

pub fn part_name(target: &Path) -> PathBuf {
    let mut n = target.file_name().unwrap_or_default().to_os_string();
    n.push(".lumora-part");
    target.with_file_name(n)
}

/// Moves a finished temporary file over its target.
pub fn move_replacing(tmp: &Path, target: &Path) -> io::Result<()> {
    match std::fs::rename(tmp, target) {
        Ok(()) => Ok(()),
        Err(_) if target.exists() => {
            std::fs::remove_file(target)?;
            std::fs::rename(tmp, target)
        }
        Err(e) => Err(e),
    }
}

/// Writes a zip from (entry name, file) pairs plus in-memory entries; to `target` via a `.part` file.
pub struct Writer {
    zip: zip::ZipWriter<File>,
    tmp: PathBuf,
    target: PathBuf,
}

impl Writer {
    pub fn create(target: &Path) -> io::Result<Self> {
        let mut n = target.file_name().unwrap_or_default().to_os_string();
        n.push(".part");
        let tmp = target.with_file_name(n);
        Ok(Self { zip: zip::ZipWriter::new(File::create(&tmp)?), tmp, target: target.to_path_buf() })
    }

    fn options() -> zip::write::SimpleFileOptions {
        zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated).large_file(true)
    }

    pub fn bytes(&mut self, name: &str, data: &[u8]) -> io::Result<()> {
        self.zip.start_file(name, Self::options()).map_err(io::Error::other)?;
        self.zip.write_all(data)
    }

    /// Adds a file; a file the system refuses to read (locked by the running game) is left out and reported.
    pub fn file(&mut self, name: &str, file: &Path) -> io::Result<bool> {
        let mut f = match File::open(file) {
            Ok(f) => f,
            Err(e) => {
                log::warn!("Archive: skipped {name} ({e})");
                return Ok(false);
            }
        };
        self.zip.start_file(name, Self::options()).map_err(io::Error::other)?;
        io::copy(&mut f, &mut self.zip)?;
        Ok(true)
    }

    pub fn finish(self) -> io::Result<()> {
        let Self { zip, tmp, target } = self;
        let r = zip.finish().map_err(io::Error::other).and_then(|mut f| f.flush());
        if let Err(e) = r {
            let _ = std::fs::remove_file(&tmp);
            return Err(e);
        }
        move_replacing(&tmp, &target)
    }

    /// Removes the half-written file.
    pub fn abort(self) {
        let tmp = self.tmp.clone();
        drop(self);
        let _ = std::fs::remove_file(tmp);
    }
}

/// All regular files below `root` (no links), as (relative path with forward slashes, path), sorted.
pub fn walk(root: &Path) -> io::Result<Vec<(String, PathBuf)>> {
    let mut out = Vec::new();
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let Ok(rd) = std::fs::read_dir(&dir) else { continue };
        for e in rd.flatten() {
            let Ok(ft) = e.file_type() else { continue };
            let p = e.path();
            if ft.is_symlink() {
                continue;
            }
            if ft.is_dir() {
                stack.push(p);
            } else if ft.is_file() {
                if let Ok(rel) = p.strip_prefix(root) {
                    out.push((rel.to_string_lossy().replace('\\', "/"), p));
                }
            }
        }
    }
    out.sort();
    Ok(out)
}

/// Size of all files below a folder.
pub fn tree_size(root: &Path) -> u64 {
    walk(root).map(|l| l.iter().filter_map(|(_, p)| std::fs::metadata(p).ok()).map(|m| m.len()).sum()).unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn refuses_unsafe_names() {
        assert_eq!(checked_name("mods/a.jar").unwrap(), "mods/a.jar");
        assert_eq!(checked_name("config\\x.toml").unwrap(), "config/x.toml");
        for bad in ["/etc/passwd", "\\x", "C:/x", "c:x", "a/../../b", "..", "", "a\0b"] {
            assert!(checked_name(bad).is_err(), "{bad:?}");
        }
    }

    #[test]
    fn writes_and_extracts_inside_the_destination() {
        let dir = tempfile::tempdir().unwrap();
        let zip = dir.path().join("t.zip");
        let mut w = Writer::create(&zip).unwrap();
        w.bytes("overrides/config/a.txt", b"one").unwrap();
        w.bytes("overrides/options.txt", b"two").unwrap();
        w.bytes("other.txt", b"x").unwrap();
        w.finish().unwrap();
        let dest = dir.path().join("out");
        std::fs::create_dir_all(&dest).unwrap();
        std::fs::write(dest.join("options.txt"), "keep").unwrap();
        let mut z = open(&zip).unwrap();
        let done = extract(&mut z, "overrides/", &dest, &|_| false, &|| false).unwrap();
        assert_eq!(done, 1);
        assert_eq!(std::fs::read_to_string(dest.join("config/a.txt")).unwrap(), "one");
        assert_eq!(std::fs::read_to_string(dest.join("options.txt")).unwrap(), "keep");
        let done = extract(&mut z, "overrides/", &dest, &|_| true, &|| false).unwrap();
        assert_eq!(done, 2);
        assert_eq!(std::fs::read_to_string(dest.join("options.txt")).unwrap(), "two");
        assert!(!dest.join("other.txt").exists());
        assert_eq!(read(&mut z, "other.txt", 10).unwrap().unwrap(), b"x");
        assert!(read(&mut z, "other.txt", 0).is_err());
        assert!(read(&mut z, "missing", 10).unwrap().is_none());
    }
}
