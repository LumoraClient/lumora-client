//! The shared store: every file once, named after its SHA-256, never changed after it was put there.

use std::io::Read;
use std::path::{Path, PathBuf};

use sha2::{Digest, Sha256};

use crate::error::{Error, Result};
use crate::manifest::valid_sha256;

#[derive(Clone, Debug)]
pub struct FileStore {
    dir: PathBuf,
}

impl FileStore {
    pub fn new(dir: impl Into<PathBuf>) -> Self {
        Self { dir: dir.into() }
    }

    /// Only for checked hashes: the name becomes part of a path.
    pub fn path(&self, sha256: &str) -> Result<PathBuf> {
        if !valid_sha256(sha256) {
            return Err(Error::Checksum(sha256.into()));
        }
        Ok(self.dir.join(&sha256[..2]).join(sha256))
    }

    /// Present with the right content. A damaged file is removed, so it is loaded again.
    pub fn contains(&self, sha256: &str, size: u64) -> bool {
        let Ok(p) = self.path(sha256) else { return false };
        match std::fs::metadata(&p) {
            Err(_) => return false,
            Ok(m) if m.is_file() && m.len() == size && file_sha256(&p).is_ok_and(|h| h == sha256) => return true,
            Ok(_) => {}
        }
        log::warn!("Damaged file in the store removed: {sha256}");
        let _ = std::fs::remove_file(&p);
        false
    }

    /// Moves a finished download in, after checking it. `file` is gone afterwards, whatever the result.
    pub fn take(&self, file: &Path, sha256: &str) -> Result<()> {
        let r = self.checked_move(file, sha256);
        if r.is_err() {
            let _ = std::fs::remove_file(file);
        }
        r
    }

    fn checked_move(&self, file: &Path, sha256: &str) -> Result<()> {
        if file_sha256(file)? != sha256 {
            return Err(Error::Checksum(sha256.into()));
        }
        let target = self.path(sha256)?;
        std::fs::create_dir_all(target.parent().unwrap_or(&self.dir))?;
        std::fs::File::options().write(true).open(file)?.sync_all()?;
        std::fs::rename(file, &target)?;
        Ok(())
    }

    /// Copies a file from elsewhere (the files shipped with the launcher) if it is exactly the wanted one.
    pub fn adopt(&self, file: &Path, sha256: &str, size: u64) -> bool {
        if !std::fs::metadata(file).is_ok_and(|m| m.is_file() && m.len() == size) {
            return false;
        }
        let copy = || -> Result<()> {
            let target = self.path(sha256)?;
            let dir = target.parent().unwrap_or(&self.dir);
            std::fs::create_dir_all(dir)?;
            let tmp = tempfile::NamedTempFile::new_in(dir)?.into_temp_path();
            std::fs::copy(file, &tmp)?;
            self.checked_move(&tmp, sha256)
        };
        copy().is_ok()
    }

    /// Makes the file visible at `target`: a hard link where possible, otherwise a copy (other drive, FAT).
    pub fn place(&self, sha256: &str, target: &Path) -> Result<()> {
        let src = self.path(sha256)?;
        if let Some(dir) = target.parent() {
            std::fs::create_dir_all(dir)?;
        }
        if target.exists() {
            std::fs::remove_file(target)?;
        }
        if std::fs::hard_link(&src, target).is_err() {
            let tmp = target.with_extension("copy");
            std::fs::copy(&src, &tmp)?;
            std::fs::rename(&tmp, target)?;
        }
        Ok(())
    }

    /// All hashes in the store with their sizes.
    pub fn list(&self) -> Vec<(String, u64)> {
        let folders = std::fs::read_dir(&self.dir).into_iter().flatten().flatten();
        folders
            .flat_map(|d| std::fs::read_dir(d.path()).into_iter().flatten().flatten())
            .filter_map(|e| Some((e.file_name().into_string().ok().filter(|n| valid_sha256(n))?, e.metadata().ok()?.len())))
            .collect()
    }

    pub fn remove(&self, sha256: &str) -> Result<()> {
        Ok(std::fs::remove_file(self.path(sha256)?)?)
    }
}

pub fn file_sha256(file: &Path) -> std::io::Result<String> {
    let mut f = std::fs::File::open(file)?;
    let mut h = Sha256::new();
    let mut buf = vec![0u8; 1 << 16];
    loop {
        let n = f.read(&mut buf)?;
        if n == 0 {
            return Ok(hex::encode(h.finalize()));
        }
        h.update(&buf[..n]);
    }
}
