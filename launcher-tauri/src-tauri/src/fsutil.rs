//! Small file helpers.

use std::fs;
use std::io::{self, Write};
use std::path::{Component, Path, PathBuf};

/// Writes `data` to a temporary sibling and renames it over `file`, so readers never see a half-written file.
pub fn write_atomically(file: &Path, data: &[u8]) -> io::Result<()> {
    let dir = file.parent().ok_or_else(|| io::Error::other("file has no parent directory"))?;
    fs::create_dir_all(dir)?;
    let mut tmp = tempfile::NamedTempFile::new_in(dir)?;
    tmp.write_all(data)?;
    tmp.as_file().sync_all()?;
    tmp.persist(file).map_err(|e| e.error)?;
    Ok(())
}

/// `base/name` if `name` is a single plain file name (no separators, no `..`), otherwise an error.
pub fn resolve_inside(base: &Path, name: &str) -> io::Result<PathBuf> {
    let mut parts = Path::new(name).components();
    match (parts.next(), parts.next()) {
        (Some(Component::Normal(_)), None) => Ok(base.join(name)),
        _ => Err(io::Error::new(io::ErrorKind::InvalidInput, "invalid file name")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolve_inside_rejects_traversal() {
        let b = Path::new("base");
        assert!(resolve_inside(b, "a.bin").is_ok());
        assert!(resolve_inside(b, "../a.bin").is_err());
        assert!(resolve_inside(b, "x/a.bin").is_err());
        assert!(resolve_inside(b, "").is_err());
    }

    #[test]
    fn atomic_write_replaces() {
        let d = tempfile::tempdir().unwrap();
        let f = d.path().join("sub").join("f.txt");
        write_atomically(&f, b"one").unwrap();
        write_atomically(&f, b"two").unwrap();
        assert_eq!(fs::read(&f).unwrap(), b"two");
    }
}
