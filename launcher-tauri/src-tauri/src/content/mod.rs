//! Mods, resource packs, shader packs and data packs from Modrinth and CurseForge (stage 4b), ported from the Java
//! launcher's `platform` and `content` packages: search and project pages, the compatibility check and dependency
//! tree before anything is downloaded, verified installs with backup and rollback, updates, conflicts, and local
//! files. Independent of Tauri; `lib.rs` exposes it as commands.

pub mod api;
pub mod compat;
pub mod curseforge;
pub mod files;
pub mod installed;
pub mod installer;
pub mod json;
pub mod manifest;
pub mod metadata;
pub mod model;
pub mod modrinth;
pub mod repository;
pub mod resolver;
pub mod updates;

use std::collections::{HashMap, VecDeque};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, RwLock};

use tokio_util::sync::CancellationToken;
use zeroize::Zeroizing;

use crate::game::download::Downloader;
use crate::game::error::{GResult, GameError};
use crate::secret;

/// A file system error as a readable message (content pages put it into their own context).
pub(crate) fn io_err(e: std::io::Error) -> GameError {
    GameError::plain(e.to_string())
}

const IMAGE_MAX_BYTES: usize = 10 * 1024 * 1024;
const IMAGE_CACHE_BYTES: usize = 96 * 1024 * 1024;

pub struct Content {
    pub repo: repository::Repository,
    key: curseforge::KeySource,
    key_file: PathBuf,
    downloads: reqwest::Client,
    images: Mutex<ImageCache>,
    install: Mutex<Option<CancellationToken>>,
}

impl Content {
    /// `auth_dir` holds `curseforge.bin`, the player's own CurseForge key (DPAPI, as the Java launcher stores it).
    pub fn new(http: reqwest::Client, downloads: reqwest::Client, auth_dir: PathBuf) -> Self {
        let key_file = auth_dir.join("curseforge.bin");
        let stored = match secret::load(&key_file, &secret::CURSEFORGE) {
            Ok(Some(bytes)) => String::from_utf8(bytes.to_vec()).ok().map(Zeroizing::new),
            Ok(None) => None,
            Err(e) => {
                log::warn!("Stored CurseForge key unreadable: {}", e.kind());
                None
            }
        };
        let key: curseforge::KeySource = Arc::new(RwLock::new(stored));
        Self {
            repo: repository::Repository::new(http.clone(), key.clone()),
            key,
            key_file,
            downloads,
            images: Mutex::new(ImageCache::default()),
            install: Mutex::new(None),
        }
    }

    pub fn curseforge_key_present(&self) -> bool {
        self.repo.curseforge.available()
    }

    /// Saves (or with a blank value removes) the player's CurseForge key; it is never logged.
    pub fn set_curseforge_key(&self, key: &str) -> GResult<()> {
        let key = key.trim();
        if key.is_empty() {
            match std::fs::remove_file(&self.key_file) {
                Ok(()) => {}
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
                Err(e) => return Err(io_err(e)),
            }
            *self.key.write().unwrap() = None;
            log::info!("CurseForge key removed");
            return Ok(());
        }
        if key.len() > 200 || key.chars().any(|c| c.is_control() || c.is_whitespace()) {
            return Err(GameError::new("curseforge.error.key", &[]));
        }
        if let Some(dir) = self.key_file.parent() {
            std::fs::create_dir_all(dir).map_err(io_err)?;
        }
        secret::save(&self.key_file, &secret::CURSEFORGE, key.as_bytes()).map_err(io_err)?;
        *self.key.write().unwrap() = Some(Zeroizing::new(key.to_string()));
        log::info!("CurseForge key saved");
        Ok(())
    }

    /// A picture of a platform (icon, gallery) as a data URL: fetched by the launcher from the trusted hosts only,
    /// at most 10 MB, PNG, JPEG, GIF or WebP; kept in memory for the session.
    pub async fn image(&self, url: &str) -> GResult<String> {
        if let Some(hit) = self.images.lock().unwrap().get(url) {
            return Ok(hit);
        }
        let dl = Downloader::new(self.downloads.clone(), 1, CancellationToken::new());
        let bytes = dl.fetch_bytes(url, IMAGE_MAX_BYTES).await.map_err(|e| GameError::plain(e.args.last().cloned().unwrap_or_default()))?;
        let mime = image_type(&bytes).ok_or_else(|| GameError::plain(format!("not a picture: {url}")))?;
        use base64::Engine;
        let data = Arc::new(format!("data:{mime};base64,{}", base64::engine::general_purpose::STANDARD.encode(&bytes)));
        self.images.lock().unwrap().put(url.to_string(), data.clone());
        Ok(data.to_string())
    }

    /// A downloader for one installation; its cancel token is kept so [`Content::cancel_install`] can stop it.
    pub fn install_downloader(&self, parallel: usize) -> Downloader {
        let token = CancellationToken::new();
        *self.install.lock().unwrap() = Some(token.clone());
        Downloader::new(self.downloads.clone(), parallel, token)
    }

    pub fn cancel_install(&self) {
        if let Some(t) = self.install.lock().unwrap().as_ref() {
            t.cancel();
        }
    }
}

fn image_type(b: &[u8]) -> Option<&'static str> {
    if b.starts_with(b"\x89PNG\r\n\x1a\n") {
        Some("image/png")
    } else if b.starts_with(&[0xFF, 0xD8, 0xFF]) {
        Some("image/jpeg")
    } else if b.starts_with(b"GIF87a") || b.starts_with(b"GIF89a") {
        Some("image/gif")
    } else if b.len() > 12 && &b[0..4] == b"RIFF" && &b[8..12] == b"WEBP" {
        Some("image/webp")
    } else {
        None
    }
}

/// Pictures by URL, the oldest dropped when the cache passes its size.
#[derive(Default)]
struct ImageCache {
    order: VecDeque<String>,
    map: HashMap<String, Arc<String>>,
    bytes: usize,
}

impl ImageCache {
    fn get(&mut self, url: &str) -> Option<String> {
        self.map.get(url).map(|d| d.to_string())
    }

    fn put(&mut self, url: String, data: Arc<String>) {
        if self.map.contains_key(&url) {
            return;
        }
        self.bytes += data.len();
        self.order.push_back(url.clone());
        self.map.insert(url, data);
        while self.bytes > IMAGE_CACHE_BYTES {
            let Some(old) = self.order.pop_front() else { break };
            if let Some(d) = self.map.remove(&old) {
                self.bytes -= d.len();
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recognises_pictures() {
        assert_eq!(image_type(b"\x89PNG\r\n\x1a\nrest"), Some("image/png"));
        assert_eq!(image_type(&[0xFF, 0xD8, 0xFF, 0xE0]), Some("image/jpeg"));
        assert_eq!(image_type(b"RIFF\0\0\0\0WEBPVP8 "), Some("image/webp"));
        assert_eq!(image_type(b"<svg onload=alert(1)>"), None, "no SVG (scripts)");
    }

    #[test]
    fn key_is_stored_encrypted_and_removable() {
        let dir = tempfile::tempdir().unwrap();
        let c = Content::new(reqwest::Client::new(), reqwest::Client::new(), dir.path().to_path_buf());
        assert!(!c.curseforge_key_present());
        c.set_curseforge_key("  abc$def  ").unwrap();
        assert!(c.curseforge_key_present());
        let raw = std::fs::read(dir.path().join("curseforge.bin")).unwrap();
        assert!(!raw.windows(7).any(|w| w == b"abc$def") || !cfg!(windows), "DPAPI on Windows: never plain");
        let again = Content::new(reqwest::Client::new(), reqwest::Client::new(), dir.path().to_path_buf());
        assert!(again.curseforge_key_present(), "read back after a restart");
        assert!(c.set_curseforge_key("has space").is_err());
        c.set_curseforge_key("").unwrap();
        assert!(!c.curseforge_key_present() && !dir.path().join("curseforge.bin").exists());
    }
}
