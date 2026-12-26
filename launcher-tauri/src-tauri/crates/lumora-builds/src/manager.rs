//! Installed builds: install, complete, verify, activate, remove.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use tokio_util::sync::CancellationToken;

use crate::api::{ReleaseApi, Status};
use crate::download::{DownloadManager, ProgressFn};
use crate::error::{Error, Result};
use crate::layout::{write_atomically, Layout};
use crate::manifest::{valid_id, version_at_least, Channel, FileEntry, Keys, Manifest, Selection};
use crate::state::{BuildState, ChannelState, Mode, State};
use crate::store::{file_sha256, FileStore};

const MANIFEST: &str = "manifest.json";
const SIGNATURE: &str = "manifest.sig";
const FILES: &str = "files";
const STAGING: &str = ".staging-";
const LEAVING: &str = ".leaving-";
/// Interrupted downloads are kept this long.
const KEEP_PARTS: Duration = Duration::from_secs(14 * 24 * 3600);

pub struct BuildManager {
    pub(crate) layout: Layout,
    pub(crate) store: FileStore,
    downloads: DownloadManager,
    keys: Keys,
    launcher_version: String,
    state: Mutex<State>,
    /// One installation or removal at a time.
    busy: tokio::sync::Mutex<()>,
}

/// A build found on this computer with a valid manifest.
#[derive(Clone, Debug)]
pub struct Installed {
    pub manifest: Manifest,
    pub state: BuildState,
    pub active: bool,
}

/// How to get files that are missing.
#[derive(Clone, Default)]
pub struct Sources<'a> {
    pub api: Option<&'a ReleaseApi>,
    /// Folders that may already contain files of the build, e.g. the files shipped with the launcher.
    pub folders: Vec<PathBuf>,
    pub progress: Option<ProgressFn>,
    pub cancel: CancellationToken,
}

impl BuildManager {
    /// Opens the data and removes what an interrupted installation or removal left behind.
    pub fn open(layout: Layout, keys: Keys, launcher_version: &str) -> Self {
        let m = Self {
            store: FileStore::new(layout.store()),
            downloads: DownloadManager::new(layout.downloads()),
            state: Mutex::new(State::load(&layout.state())),
            launcher_version: launcher_version.into(),
            busy: tokio::sync::Mutex::new(()),
            layout,
            keys,
        };
        m.clean_leftovers();
        m
    }

    pub fn with_downloads(mut self, downloads: DownloadManager) -> Self {
        self.downloads = downloads;
        self
    }

    pub(crate) fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Changes the state and writes it; if writing fails, the change is undone.
    pub(crate) fn change<T>(&self, f: impl FnOnce(&mut State) -> T) -> Result<T> {
        let mut state = self.state();
        let mut next = state.clone();
        let r = f(&mut next);
        next.save(&self.layout.state())?;
        *state = next;
        Ok(r)
    }

    fn clean_leftovers(&self) {
        for channel in Channel::ALL {
            for e in std::fs::read_dir(self.layout.channel(channel)).into_iter().flatten().flatten() {
                let name = e.file_name().to_string_lossy().into_owned();
                if name.starts_with(STAGING) || name.starts_with(LEAVING) {
                    if let Err(e) = std::fs::remove_dir_all(e.path()) {
                        log::warn!("Leftover {name} stays: {e}");
                    }
                }
            }
        }
        for e in std::fs::read_dir(self.layout.downloads()).into_iter().flatten().flatten() {
            let old = e.metadata().and_then(|m| m.modified()).is_ok_and(|t| t.elapsed().is_ok_and(|age| age > KEEP_PARTS));
            if old {
                let _ = std::fs::remove_file(e.path());
            }
        }
    }

    /// The manifest of an installed build; signature and content are checked every time.
    pub fn manifest(&self, channel: Channel, id: &str) -> Result<Manifest> {
        if !valid_id(id) {
            return Err(Error::NotFound);
        }
        let dir = self.layout.build(channel, id);
        let read = || -> std::io::Result<_> { Ok((std::fs::read(dir.join(MANIFEST))?, std::fs::read_to_string(dir.join(SIGNATURE))?)) };
        let (bytes, sig) = read().map_err(|_| Error::NotInstalled(id.into()))?;
        Manifest::open(&bytes, &sig, &self.keys, channel, id)
    }

    /// Installed builds of a channel, newest first.
    pub fn installed(&self, channel: Channel) -> Vec<Installed> {
        let dirs = std::fs::read_dir(self.layout.channel(channel)).into_iter().flatten().flatten();
        let ids: Vec<String> = dirs.filter_map(|e| e.file_name().into_string().ok()).filter(|n| valid_id(n)).collect();
        let state = self.state().clone();
        let active = state.channel(channel).active;
        let mut out = Vec::new();
        for id in ids {
            match self.manifest(channel, &id) {
                Ok(manifest) => out.push(Installed { manifest, active: active.as_deref() == Some(&id), state: state.build(channel, &id).cloned().unwrap_or_default() }),
                Err(e) => log::warn!("Build {}/{id} ignored: {e}", channel.id()),
            }
        }
        out.sort_by_key(|b| std::cmp::Reverse(b.manifest.build_number));
        out
    }

    /// Installs a build completely, or adds what is missing or damaged in an installed one. Only files `selection`
    /// needs are loaded. The build is not activated, and until everything is checked it does not appear at all.
    pub async fn install(&self, channel: Channel, id: &str, signed: (&[u8], &str), selection: &Selection, from: &Sources<'_>) -> Result<Manifest> {
        let _busy = self.busy.lock().await;
        let manifest = Manifest::open(signed.0, signed.1, &self.keys, channel, id)?;
        if let Some(need) = manifest.min_launcher_version.as_deref().filter(|v| !version_at_least(&self.launcher_version, v)) {
            return Err(Error::LauncherTooOld(need.into()));
        }
        let (present, replaced) = match self.manifest(channel, id) {
            // the open snapshot goes on under its id, but never back to an older state
            Ok(have) if channel == Channel::Snapshot && have.build_number < manifest.build_number => (false, true),
            Ok(have) if have != manifest => return Err(Error::Changed(id.into())),
            Ok(_) => (true, false),
            Err(_) => (false, false), // not there, or its manifest is damaged: a fresh installation replaces it
        };
        self.fetch(channel, &manifest, present, selection, from).await?;
        if from.cancel.is_cancelled() {
            return Err(Error::Cancelled);
        }
        let dir = self.layout.build(channel, id);
        if present {
            self.place(&manifest, selection, &dir.join(FILES), true).await?;
        } else {
            let staging = self.layout.channel(channel).join(format!("{STAGING}{id}"));
            let _ = std::fs::remove_dir_all(&staging);
            std::fs::create_dir_all(&staging)?;
            let ready = async {
                self.place(&manifest, selection, &staging.join(FILES), false).await?;
                write_atomically(&staging.join(MANIFEST), signed.0)?;
                write_atomically(&staging.join(SIGNATURE), signed.1.as_bytes())?;
                let old = dir.exists().then(|| self.leaving(channel, id));
                if let Some(old) = &old {
                    std::fs::rename(&dir, old)?;
                }
                if let Err(e) = std::fs::rename(&staging, &dir) {
                    if let Some(old) = &old {
                        let _ = std::fs::rename(old, &dir); // the build used so far still works
                    }
                    return Err(e.into());
                }
                if let Some(old) = old {
                    let _ = std::fs::remove_dir_all(old); // the rest goes at the next start
                }
                Ok(())
            };
            let r: Result<()> = ready.await;
            if r.is_err() {
                let _ = std::fs::remove_dir_all(&staging);
            }
            r?;
            log::info!("Build {}/{id} installed", channel.id());
        }
        self.change(|s| {
            let b = s.builds.entry(State::key(channel, id)).or_default();
            if replaced {
                *b = Default::default(); // failed starts and known bugs belong to the content before
            }
            if b.info.build_id.is_empty() {
                b.info.build_id = id.into();
                b.info.build_number = manifest.build_number;
                b.info.version = manifest.version.clone();
                b.info.commit = manifest.commit.clone();
                b.info.created = manifest.created.clone();
                b.info.data_schema_version = manifest.data_schema_version;
                b.info.minecraft_versions = manifest.minecraft_versions.clone();
            }
        })?;
        if replaced {
            self.prune_store();
        }
        Ok(manifest)
    }

    /// Adds what an installed build misses for `selection`, or replaces damaged files. Its own signed manifest is
    /// enough for that; only missing files need the server.
    pub async fn complete(&self, channel: Channel, id: &str, selection: &Selection, from: &Sources<'_>) -> Result<Manifest> {
        self.manifest(channel, id)?;
        let dir = self.layout.build(channel, id);
        let (bytes, signature) = (std::fs::read(dir.join(MANIFEST))?, std::fs::read_to_string(dir.join(SIGNATURE))?);
        self.install(channel, id, (&bytes, &signature), selection, from).await
    }

    fn leaving(&self, channel: Channel, id: &str) -> PathBuf {
        let n = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0);
        self.layout.channel(channel).join(format!("{LEAVING}{id}-{n}"))
    }

    /// Brings every wanted file that the build does not have yet into the store.
    async fn fetch(&self, channel: Channel, manifest: &Manifest, present: bool, selection: &Selection, from: &Sources<'_>) -> Result<()> {
        let files: Vec<FileEntry> = manifest.wanted(selection).cloned().collect();
        let (store, mut folders) = (self.store.clone(), from.folders.clone());
        if present {
            folders.insert(0, self.layout.build(channel, &manifest.build_id).join(FILES));
        }
        let missing: Vec<FileEntry> = blocking(move || {
            let mut seen = HashSet::new();
            files
                .into_iter()
                .filter(|f| seen.insert(f.sha256.clone()))
                .filter(|f| !store.contains(&f.sha256, f.size) && !folders.iter().any(|d| store.adopt(&d.join(&f.path), &f.sha256, f.size)))
                .collect()
        })
        .await?;
        if missing.is_empty() {
            return Ok(());
        }
        let api = from.api.ok_or_else(|| Error::NotInstalled(manifest.build_id.clone()))?;
        log::info!("Build {}/{}: loading {} files, {} bytes", channel.id(), manifest.build_id, missing.len(), missing.iter().map(|f| f.size).sum::<u64>());
        self.downloads.load(api, &self.store, missing, from.progress.clone(), &from.cancel).await
    }

    async fn place(&self, manifest: &Manifest, selection: &Selection, dir: &Path, keep_good: bool) -> Result<()> {
        let files: Vec<FileEntry> = manifest.wanted(selection).cloned().collect();
        let (store, dir) = (self.store.clone(), dir.to_path_buf());
        blocking(move || {
            for f in &files {
                let target = dir.join(&f.path);
                if !(keep_good && is_file(&target, f)) {
                    store.place(&f.sha256, &target)?;
                    if !is_file(&target, f) {
                        return Err(Error::Checksum(f.path.clone()));
                    }
                }
            }
            Ok(())
        })
        .await?
    }

    /// The folder with the files of a build, after checking that it may start and that every file `selection` needs is
    /// complete and unchanged. Works offline.
    pub async fn ready(&self, channel: Channel, id: &str, selection: &Selection) -> Result<(Manifest, PathBuf)> {
        if self.state().build(channel, id).is_some_and(|b| b.info.status == Status::Blocked) {
            return Err(Error::Blocked(id.into()));
        }
        let manifest = self.manifest(channel, id)?;
        let dir = self.layout.build(channel, id).join(FILES);
        let files: Vec<FileEntry> = manifest.wanted(selection).cloned().collect();
        let at = dir.clone();
        if !blocking(move || files.iter().all(|f| is_file(&at.join(&f.path), f))).await? {
            return Err(Error::NotInstalled(id.into()));
        }
        Ok((manifest, dir))
    }

    /// Makes an installed build the one that starts. It must be complete and not blocked.
    pub async fn activate(&self, channel: Channel, id: &str, selection: &Selection) -> Result<()> {
        self.ready(channel, id, selection).await?;
        self.change(|s| {
            let c = s.channels.entry(channel).or_default();
            if c.active.as_deref() != Some(id) {
                c.previous = c.active.replace(id.into());
            }
        })
    }

    pub fn channel(&self, channel: Channel) -> ChannelState {
        self.state().channel(channel)
    }

    pub fn set_mode(&self, channel: Channel, mode: Mode) -> Result<()> {
        self.change(|s| s.channels.entry(channel).or_default().mode = mode)
    }

    /// No installed build: the player wants the one shipped with the launcher.
    pub fn use_shipped(&self, channel: Channel) -> Result<()> {
        self.change(|s| {
            let c = s.channels.entry(channel).or_default();
            c.mode = Mode::Manual;
            if let Some(old) = c.active.take() {
                c.previous = Some(old);
            }
        })
    }

    /// The game started with this build and reached its menu.
    pub fn worked(&self, channel: Channel, id: &str) -> Result<()> {
        let now = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
        self.change(|s| {
            let b = s.builds.entry(State::key(channel, id)).or_default();
            b.last_worked = now;
            b.failures = 0;
        })
    }

    /// The game ended before its menu, and not because the player ended it. Returns how often in a row.
    pub fn failed(&self, channel: Channel, id: &str) -> Result<u32> {
        self.change(|s| {
            let b = s.builds.entry(State::key(channel, id)).or_default();
            b.failures += 1;
            b.failures
        })
    }

    /// Removes every installed build of a channel that is not in `stay`, except the active one and those in `used` (a
    /// running game). Returns the removed ids.
    pub async fn clean_up(&self, channel: Channel, stay: &[String], used: &[String]) -> Vec<String> {
        let mut gone = Vec::new();
        for id in self.installed(channel).into_iter().map(|b| b.manifest.build_id).filter(|id| !stay.contains(id)) {
            match self.remove(channel, &id, used).await {
                Ok(()) => gone.push(id),
                Err(Error::Kept(_)) => {}
                Err(e) => log::warn!("Build {id} could not be removed: {e}"),
            }
        }
        gone
    }

    /// Removes a build and the stored files no other build uses. The active build and builds in `used` (a running game)
    /// stay.
    pub async fn remove(&self, channel: Channel, id: &str, used: &[String]) -> Result<()> {
        if !valid_id(id) {
            return Err(Error::NotFound);
        }
        let _busy = self.busy.lock().await;
        {
            let s = self.state();
            if s.channel(channel).active.as_deref() == Some(id) || used.iter().any(|u| u == id) {
                return Err(Error::Kept(id.into()));
            }
        }
        let dir = self.layout.build(channel, id);
        if !dir.is_dir() {
            return Err(Error::NotInstalled(id.into()));
        }
        // renamed first: a build whose files are locked stays complete
        let leaving = self.leaving(channel, id);
        std::fs::rename(&dir, &leaving)?;
        if let Err(e) = std::fs::remove_dir_all(&leaving) {
            log::warn!("Rest of build {id} is removed at the next start: {e}");
        }
        self.change(|s| {
            s.builds.remove(&State::key(channel, id));
            if let Some(c) = s.channels.get_mut(&channel) {
                c.previous.take_if(|p| p == id);
            }
        })?;
        self.prune_store();
        Ok(())
    }

    /// Removes stored files that no installed build lists. If one build cannot be read, nothing is removed.
    fn prune_store(&self) -> u64 {
        let mut used = HashSet::new();
        for channel in Channel::ALL {
            for e in std::fs::read_dir(self.layout.channel(channel)).into_iter().flatten().flatten() {
                let Some(id) = e.file_name().into_string().ok().filter(|n| valid_id(n)) else { continue };
                match self.manifest(channel, &id) {
                    Ok(m) => used.extend(m.files.into_iter().map(|f| f.sha256)),
                    Err(e) => {
                        log::warn!("Store not cleaned, build {id} is not readable: {e}");
                        return 0;
                    }
                }
            }
        }
        self.store.list().into_iter().filter(|(sha, _)| !used.contains(sha) && self.store.remove(sha).is_ok()).map(|(_, size)| size).sum()
    }
}

fn is_file(path: &Path, f: &FileEntry) -> bool {
    std::fs::metadata(path).is_ok_and(|m| m.is_file() && m.len() == f.size) && file_sha256(path).is_ok_and(|h| h == f.sha256)
}

async fn blocking<T: Send + 'static>(f: impl FnOnce() -> T + Send + 'static) -> Result<T> {
    tokio::task::spawn_blocking(f).await.map_err(|e| Error::Io(std::io::Error::other(e)))
}
