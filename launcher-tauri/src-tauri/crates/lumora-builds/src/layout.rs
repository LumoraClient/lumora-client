//! Where things are, below the launcher's data folder.

use std::io::Write;
use std::path::{Path, PathBuf};

use crate::error::Result;
use crate::manifest::Channel;

#[derive(Clone, Debug)]
pub struct Layout {
    root: PathBuf,
}

impl Layout {
    pub fn new(root: impl Into<PathBuf>) -> Self {
        Self { root: root.into() }
    }

    pub fn channel(&self, channel: Channel) -> PathBuf {
        self.root.join("builds").join(channel.id())
    }

    /// `id` must be a checked build id ([`crate::manifest::valid_id`]).
    pub fn build(&self, channel: Channel, id: &str) -> PathBuf {
        self.channel(channel).join(id)
    }

    pub fn store(&self) -> PathBuf {
        self.root.join("cache").join("files").join("sha256")
    }

    pub fn downloads(&self) -> PathBuf {
        self.root.join("cache").join("downloads")
    }

    pub fn state(&self) -> PathBuf {
        self.root.join("state").join("builds.json")
    }
}

/// Writes to a temporary sibling and renames it, so readers never see half a file.
pub(crate) fn write_atomically(file: &Path, data: &[u8]) -> Result<()> {
    let dir = file.parent().ok_or_else(|| std::io::Error::other("file without folder"))?;
    std::fs::create_dir_all(dir)?;
    let mut tmp = tempfile::NamedTempFile::new_in(dir)?;
    tmp.write_all(data)?;
    tmp.as_file().sync_all()?;
    tmp.persist(file).map_err(|e| e.error)?;
    Ok(())
}
