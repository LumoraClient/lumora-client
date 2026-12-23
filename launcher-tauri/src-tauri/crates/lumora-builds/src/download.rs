//! Loads files into the store: in parallel, resumable, and only what matches its SHA-256 gets there.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Duration;

use futures_util::{stream, StreamExt, TryStreamExt};
use reqwest::header::CONTENT_RANGE;
use tokio::io::AsyncWriteExt;
use tokio_util::sync::CancellationToken;

use crate::api::ReleaseApi;
use crate::error::{Error, Result};
use crate::manifest::FileEntry;
use crate::store::FileStore;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Progress {
    pub done: u64,
    pub total: u64,
}

pub type ProgressFn = Arc<dyn Fn(Progress) + Send + Sync>;

pub struct DownloadManager {
    parts: PathBuf,
    parallel: usize,
    attempts: u32,
    backoff: Duration,
}

impl DownloadManager {
    pub fn new(parts: impl Into<PathBuf>) -> Self {
        Self { parts: parts.into(), parallel: 4, attempts: 4, backoff: Duration::from_millis(500) }
    }

    /// Shorter waiting between attempts (tests).
    pub fn with_backoff(mut self, backoff: Duration) -> Self {
        self.backoff = backoff;
        self
    }

    /// Loads every file; stops at the first one that finally fails. What was loaded so far stays for the next try.
    pub async fn load(&self, api: &ReleaseApi, store: &FileStore, files: Vec<FileEntry>, progress: Option<ProgressFn>, cancel: &CancellationToken) -> Result<()> {
        if files.is_empty() {
            return Ok(());
        }
        tokio::fs::create_dir_all(&self.parts).await?;
        let count = Counter { done: AtomicU64::new(0), total: files.iter().map(|f| f.size).sum(), progress };
        count.add(0);
        stream::iter(files.into_iter().map(|f| self.one(api, store, f, &count, cancel))).buffer_unordered(self.parallel).try_collect().await
    }

    async fn one(&self, api: &ReleaseApi, store: &FileStore, file: FileEntry, count: &Counter, cancel: &CancellationToken) -> Result<()> {
        let part = self.parts.join(format!("{}.part", file.sha256));
        let mut attempt = 1;
        loop {
            let mut counted = 0;
            let r = tokio::select! {
                r = self.attempt(api, &file, &part, count, &mut counted) => r,
                _ = cancel.cancelled() => return Err(Error::Cancelled),
            };
            let r = match r {
                Ok(()) => {
                    let (store, part, sha) = (store.clone(), part.clone(), file.sha256.clone());
                    tokio::task::spawn_blocking(move || store.take(&part, &sha)).await.map_err(|e| Error::Io(std::io::Error::other(e)))?
                }
                e => e,
            };
            let Err(e) = r else { return Ok(()) };
            count.sub(counted);
            let again = match &e {
                Error::Network(_) | Error::Checksum(_) => true,
                Error::Http(s) => matches!(s, 408 | 416 | 429 | 500..=599),
                _ => false,
            };
            if !again || attempt >= self.attempts {
                return Err(if matches!(e, Error::Checksum(_)) { Error::Checksum(file.path) } else { e });
            }
            log::warn!("Download of {} failed ({attempt}/{}): {e}", file.path, self.attempts);
            tokio::select! {
                _ = tokio::time::sleep(self.backoff * (1 << (attempt - 1))) => {}
                _ = cancel.cancelled() => return Err(Error::Cancelled),
            }
            attempt += 1;
        }
    }

    async fn attempt(&self, api: &ReleaseApi, file: &FileEntry, part: &Path, count: &Counter, counted: &mut u64) -> Result<()> {
        let mut have = tokio::fs::metadata(part).await.map(|m| m.len()).unwrap_or(0);
        if have > file.size {
            tokio::fs::remove_file(part).await?;
            have = 0;
        }
        if have == file.size {
            count.add(have);
            *counted = have;
            return Ok(());
        }
        let res = match api.file(&file.sha256, have).await {
            Err(Error::Http(416)) => {
                tokio::fs::remove_file(part).await?;
                return Err(Error::Http(416));
            }
            r => r?,
        };
        let resumed = res.status().as_u16() == 206;
        if resumed {
            let start = res.headers().get(CONTENT_RANGE).and_then(|v| v.to_str().ok()).and_then(|v| v.strip_prefix("bytes ")?.split('-').next()?.parse::<u64>().ok());
            if start != Some(have) {
                return Err(Error::Network("the server sent another part of the file".into()));
            }
        } else {
            have = 0;
        }
        let mut out = tokio::fs::File::options().create(true).write(true).append(resumed).truncate(!resumed).open(part).await?;
        count.add(have);
        *counted = have;
        let mut body = res.bytes_stream();
        let mut len = have;
        loop {
            let next = tokio::time::timeout(Duration::from_secs(30), body.next()).await.map_err(|_| Error::Network("the transfer stopped".into()));
            let chunk = match next {
                Ok(None) => break,
                Ok(Some(Ok(c))) => c,
                Ok(Some(Err(e))) => {
                    out.flush().await?;
                    return Err(e.into());
                }
                Err(e) => {
                    out.flush().await?;
                    return Err(e);
                }
            };
            len += chunk.len() as u64;
            if len > file.size {
                drop(out);
                tokio::fs::remove_file(part).await?;
                return Err(Error::Checksum(file.path.clone()));
            }
            out.write_all(&chunk).await?;
            count.add(chunk.len() as u64);
            *counted += chunk.len() as u64;
        }
        out.flush().await?;
        if len < file.size {
            return Err(Error::Network(format!("{len} of {} bytes", file.size)));
        }
        Ok(())
    }
}

struct Counter {
    done: AtomicU64,
    total: u64,
    progress: Option<ProgressFn>,
}

impl Counter {
    fn add(&self, n: u64) {
        let done = self.done.fetch_add(n, Ordering::Relaxed) + n;
        if let Some(p) = &self.progress {
            p(Progress { done, total: self.total });
        }
    }

    fn sub(&self, n: u64) {
        self.done.fetch_sub(n, Ordering::Relaxed);
    }
}
