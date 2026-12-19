//! Verified HTTP downloads, as in the Java launcher's `Downloader`:
//! every file has a mandatory expected hash and only becomes visible at its final path after the hash matched
//! (temporary file + rename); existing files with a matching hash are kept; transient failures (I/O, 408, 429, 5xx)
//! are retried with exponential backoff; only https URLs on an allow-list of official hosts are accepted.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::Duration;

use futures_util::{stream, StreamExt};
use tokio::io::AsyncWriteExt;
use tokio_util::sync::CancellationToken;

use super::error::{bail, GResult, GameError};
use super::hashing::{self, Expected, Hasher};

pub const TRUSTED_HOSTS: &[&str] = &[
    "piston-meta.mojang.com",
    "piston-data.mojang.com",
    "launchermeta.mojang.com",
    "launcher.mojang.com",
    "libraries.minecraft.net",
    "resources.download.minecraft.net",
    // mod loaders: Fabric and Legacy Fabric (1.8.9 / 1.12.2) meta and Maven, Quilt meta and Maven, Forge and NeoForge
    // Maven (installers, libraries, version lists); every file is checked against the hash its publisher states
    "meta.fabricmc.net",
    "maven.fabricmc.net",
    "meta.legacyfabric.net",
    "maven.legacyfabric.net",
    "meta.quiltmc.org",
    "maven.quiltmc.org",
    "maven.minecraftforge.net",
    "files.minecraftforge.net",
    "maven.neoforged.net",
    // Modrinth: API, files and images (Entdecken, instances)
    "api.modrinth.com",
    "cdn.modrinth.com",
    // further download sources the .mrpack format allows (files there still need the SHA-512 from the pack)
    "github.com",
    "raw.githubusercontent.com",
    "gitlab.com",
    // CurseForge: official API (only with the player's own key), file CDN and images
    "api.curseforge.com",
    "edge.forgecdn.net",
    "mediafilez.forgecdn.net",
    "media.forgecdn.net",
];

#[derive(Clone, Debug)]
pub struct Task {
    pub url: String,
    pub target: PathBuf,
    pub expected: Expected,
    pub size: u64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Verify {
    /// Re-hash existing files (first install, repair).
    Full,
    /// Accept an existing file whose size matches (routine starts after a verified install).
    Quick,
}

/// Progress of a batch: bytes and files done / total.
#[derive(Clone, Copy, Debug, Default)]
pub struct Progress {
    pub bytes_done: u64,
    pub bytes_total: u64,
    pub files_done: usize,
    pub files_total: usize,
}

pub type ProgressFn = Arc<dyn Fn(Progress) + Send + Sync>;

#[derive(Clone)]
pub struct Downloader {
    http: reqwest::Client,
    parallel: usize,
    max_attempts: u32,
    backoff: Duration,
    allow_local: bool,
    cancel: CancellationToken,
}

impl Downloader {
    pub fn new(http: reqwest::Client, parallel: usize, cancel: CancellationToken) -> Self {
        Self { http, parallel: parallel.clamp(1, 32), max_attempts: 4, backoff: Duration::from_millis(500), allow_local: false, cancel }
    }

    #[cfg(test)]
    pub fn for_tests() -> Self {
        Self {
            http: reqwest::Client::new(),
            parallel: 4,
            max_attempts: 2,
            backoff: Duration::from_millis(1),
            allow_local: true,
            cancel: CancellationToken::new(),
        }
    }

    fn check_trusted(&self, url: &str) -> GResult<()> {
        let u = url::Url::parse(url).map_err(|_| GameError::tech(format!("invalid URL: {url}")))?;
        let host = u.host_str().unwrap_or("");
        let local = self.allow_local && u.scheme() == "http" && (host == "127.0.0.1" || host == "localhost");
        if !local && (u.scheme() != "https" || !TRUSTED_HOSTS.contains(&host)) {
            bail!("Untrusted download source refused: {url}");
        }
        Ok(())
    }

    /// The token that cancels this preparation (also ends a running loader installer tool).
    pub fn cancel_token(&self) -> CancellationToken {
        self.cancel.clone()
    }

    fn cancelled(&self) -> GResult<()> {
        if self.cancel.is_cancelled() {
            return Err(GameError::new("install.cancelled", &[]));
        }
        Ok(())
    }

    async fn backoff(&self, attempt: u32) {
        if attempt < self.max_attempts {
            tokio::time::sleep(self.backoff * (1 << (attempt - 1))).await;
        }
    }

    /// A small text document (metadata); hash checks are done by the caller where available.
    pub async fn fetch_string(&self, url: &str) -> GResult<String> {
        self.check_trusted(url)?;
        let mut last = String::new();
        for attempt in 1..=self.max_attempts {
            self.cancelled()?;
            match self.http.get(url).timeout(Duration::from_secs(60)).send().await {
                Ok(r) if r.status().as_u16() == 200 => match r.text().await {
                    Ok(t) => return Ok(t),
                    Err(e) => last = format!("{url}: {}", short(&e)),
                },
                Ok(r) => {
                    let s = r.status().as_u16();
                    last = format!("HTTP {s} for {url}");
                    if !retryable(s) {
                        bail!("{last}");
                    }
                }
                Err(e) => last = format!("{url}: {}", short(&e)),
            }
            self.backoff(attempt).await;
        }
        Err(GameError::tech(last))
    }

    /// A small binary file (at most `max` bytes), e.g. an old Forge library whose accepted hashes the caller checks.
    pub async fn fetch_bytes(&self, url: &str, max: usize) -> GResult<Vec<u8>> {
        self.check_trusted(url)?;
        let mut last = String::new();
        for attempt in 1..=self.max_attempts {
            self.cancelled()?;
            match self.http.get(url).timeout(Duration::from_secs(120)).send().await {
                Ok(r) if r.status().as_u16() == 200 => {
                    if r.content_length().is_some_and(|l| l > max as u64) {
                        bail!("{url} is larger than {max} bytes");
                    }
                    match r.bytes().await {
                        Ok(b) if b.len() <= max => return Ok(b.to_vec()),
                        Ok(_) => bail!("{url} is larger than {max} bytes"),
                        Err(e) => last = format!("{url}: {}", short(&e)),
                    }
                }
                Ok(r) => {
                    let s = r.status().as_u16();
                    last = format!("HTTP {s} for {url}");
                    if !retryable(s) {
                        bail!("{last}");
                    }
                }
                Err(e) => last = format!("{url}: {}", short(&e)),
            }
            self.backoff(attempt).await;
        }
        Err(GameError::tech(last))
    }

    /// The `.sha1` a Maven publishes next to an artifact (first word, checked to be a SHA-1).
    pub async fn maven_sha1(&self, artifact_url: &str) -> GResult<Expected> {
        let body = self.fetch_string(&format!("{artifact_url}.sha1")).await?;
        let sha1 = body.split_whitespace().next().unwrap_or("");
        Expected::sha1(sha1).map_err(|_| GameError::tech(format!("invalid SHA-1 for {artifact_url}")))
    }

    /// A metadata document checked against its known hash.
    pub async fn fetch_verified(&self, url: &str, expected: &Expected) -> GResult<String> {
        let body = self.fetch_string(url).await?;
        let actual = hashing::bytes(body.as_bytes(), expected.algo);
        if actual != expected.hex {
            bail!("Checksum mismatch for {url}: expected {} got {actual}", expected.hex);
        }
        Ok(body)
    }

    /// Downloads one file (or accepts the existing one). Returns true if bytes were transferred.
    pub async fn download(&self, task: &Task, verify: Verify, counter: &AtomicU64) -> GResult<bool> {
        self.check_trusted(&task.url)?;
        let present = {
            let (t, e, size) = (task.target.clone(), task.expected.clone(), task.size);
            tokio::task::spawn_blocking(move || {
                (verify == Verify::Quick && size > 0 && std::fs::metadata(&t).map(|m| m.is_file() && m.len() == size).unwrap_or(false))
                    || hashing::matches(&t, &e)
            })
            .await
            .unwrap_or(false)
        };
        if present {
            counter.fetch_add(task.size, Ordering::Relaxed);
            return Ok(false);
        }
        let dir = task.target.parent().ok_or_else(|| GameError::tech("download target without folder"))?.to_path_buf();
        tokio::fs::create_dir_all(&dir).await?;
        let mut last = String::new();
        for attempt in 1..=self.max_attempts {
            self.cancelled()?;
            let mut counted = 0u64;
            let tmp = tempfile::Builder::new()
                .prefix(task.target.file_name().and_then(|n| n.to_str()).unwrap_or("download"))
                .suffix(".part")
                .tempfile_in(&dir)?
                .into_temp_path();
            match self.fetch_to(task, &tmp, counter, &mut counted).await {
                Ok(actual) if actual == task.expected.hex => {
                    tmp.persist(&task.target).map_err(|e| GameError::tech(format!("{}: {}", task.target.display(), e.error)))?;
                    return Ok(true);
                }
                Ok(actual) => {
                    last = format!("Checksum mismatch for {} (expected {}, got {actual})", task.url, task.expected.hex);
                    log::warn!("{last} - attempt {attempt}/{}", self.max_attempts);
                }
                Err(Fetch::Fatal(e)) => {
                    counter.fetch_sub(counted, Ordering::Relaxed);
                    return Err(GameError::tech(e));
                }
                Err(Fetch::Retry(e)) => {
                    log::warn!("Download failed ({attempt}/{}): {e}", self.max_attempts);
                    last = e;
                }
                Err(Fetch::Cancelled) => {
                    counter.fetch_sub(counted, Ordering::Relaxed);
                    return Err(GameError::new("install.cancelled", &[]));
                }
            }
            counter.fetch_sub(counted, Ordering::Relaxed);
            self.backoff(attempt).await;
        }
        Err(GameError::tech(last))
    }

    async fn fetch_to(&self, task: &Task, tmp: &Path, counter: &AtomicU64, counted: &mut u64) -> Result<String, Fetch> {
        let resp = self
            .http
            .get(&task.url)
            .timeout(Duration::from_secs(300))
            .send()
            .await
            .map_err(|e| Fetch::Retry(format!("{}: {}", task.url, short(&e))))?;
        let status = resp.status().as_u16();
        if status != 200 {
            let msg = format!("HTTP {status} for {}", task.url);
            return Err(if retryable(status) { Fetch::Retry(msg) } else { Fetch::Fatal(msg) });
        }
        let mut file = tokio::fs::File::create(tmp).await.map_err(|e| Fetch::Fatal(e.to_string()))?;
        let mut hasher = Hasher::new(task.expected.algo);
        let mut body = resp.bytes_stream();
        loop {
            let chunk = tokio::select! {
                c = body.next() => c,
                _ = self.cancel.cancelled() => return Err(Fetch::Cancelled),
            };
            let Some(chunk) = chunk else { break };
            let chunk = chunk.map_err(|e| Fetch::Retry(format!("{}: {}", task.url, short(&e))))?;
            hasher.update(&chunk);
            file.write_all(&chunk).await.map_err(|e| Fetch::Fatal(e.to_string()))?;
            *counted += chunk.len() as u64;
            counter.fetch_add(chunk.len() as u64, Ordering::Relaxed);
        }
        file.flush().await.map_err(|e| Fetch::Fatal(e.to_string()))?;
        drop(file);
        Ok(hasher.finish())
    }

    /// Downloads all tasks in parallel; all failures are collected and reported together.
    pub async fn download_all(&self, tasks: Vec<Task>, verify: Verify, progress: Option<ProgressFn>) -> GResult<()> {
        if tasks.is_empty() {
            return Ok(());
        }
        let total_bytes: u64 = tasks.iter().map(|t| t.size).sum();
        let total = tasks.len();
        let bytes = Arc::new(AtomicU64::new(0));
        let files = Arc::new(AtomicUsize::new(0));
        let results: Vec<GResult<bool>> = stream::iter(tasks)
            .map(|task| {
                let (bytes, files, progress) = (bytes.clone(), files.clone(), progress.clone());
                async move {
                    let r = self.download(&task, verify, &bytes).await;
                    let done = files.fetch_add(1, Ordering::Relaxed) + 1;
                    if let Some(p) = progress {
                        p(Progress { bytes_done: bytes.load(Ordering::Relaxed), bytes_total: total_bytes, files_done: done, files_total: total });
                    }
                    r
                }
            })
            .buffer_unordered(self.parallel)
            .collect()
            .await;
        self.cancelled()?;
        let errors: Vec<GameError> = results.into_iter().filter_map(Result::err).collect();
        if let Some(first) = errors.first() {
            bail!("{} of {total} downloads failed (first error: {})", errors.len(), first.args.last().cloned().unwrap_or_default());
        }
        Ok(())
    }
}

enum Fetch {
    Retry(String),
    Fatal(String),
    Cancelled,
}

fn retryable(status: u16) -> bool {
    status == 408 || status == 429 || status >= 500
}

fn short(e: &reqwest::Error) -> String {
    if e.is_timeout() {
        "timeout".into()
    } else if e.is_connect() {
        "connection failed".into()
    } else {
        std::error::Error::source(e).map(|s| s.to_string()).unwrap_or_else(|| e.to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use wiremock::matchers::path;
    use wiremock::{Mock, MockServer, ResponseTemplate};

    fn task(server: &MockServer, p: &str, target: &Path, body: &[u8]) -> Task {
        Task {
            url: format!("{}{p}", server.uri()),
            target: target.to_path_buf(),
            expected: Expected::sha1(&hashing::bytes(body, hashing::Algo::Sha1)).unwrap(),
            size: body.len() as u64,
        }
    }

    #[tokio::test]
    async fn downloads_verifies_and_skips_existing() {
        let server = MockServer::start().await;
        Mock::given(path("/a")).respond_with(ResponseTemplate::new(200).set_body_bytes(b"hello".to_vec())).expect(1).mount(&server).await;
        let d = tempfile::tempdir().unwrap();
        let target = d.path().join("sub").join("a.txt");
        let dl = Downloader::for_tests();
        let t = task(&server, "/a", &target, b"hello");
        dl.download_all(vec![t.clone()], Verify::Full, None).await.unwrap();
        assert_eq!(std::fs::read(&target).unwrap(), b"hello");
        // second run: file present, no request (expect(1))
        assert!(!dl.download(&t, Verify::Full, &AtomicU64::new(0)).await.unwrap());
    }

    #[tokio::test]
    async fn wrong_hash_never_becomes_visible() {
        let server = MockServer::start().await;
        Mock::given(path("/b")).respond_with(ResponseTemplate::new(200).set_body_bytes(b"evil".to_vec())).mount(&server).await;
        let d = tempfile::tempdir().unwrap();
        let target = d.path().join("b.txt");
        let e = Downloader::for_tests().download_all(vec![task(&server, "/b", &target, b"good")], Verify::Full, None).await.unwrap_err();
        assert!(e.args[1].contains("1 of 1"));
        assert!(!target.exists());
        assert_eq!(std::fs::read_dir(d.path()).unwrap().count(), 0, "no temporary file left");
    }

    #[tokio::test]
    async fn retries_server_errors() {
        let server = MockServer::start().await;
        Mock::given(path("/c")).respond_with(ResponseTemplate::new(503)).up_to_n_times(1).with_priority(1).mount(&server).await;
        Mock::given(path("/c")).respond_with(ResponseTemplate::new(200).set_body_bytes(b"ok".to_vec())).mount(&server).await;
        let d = tempfile::tempdir().unwrap();
        let target = d.path().join("c");
        Downloader::for_tests().download_all(vec![task(&server, "/c", &target, b"ok")], Verify::Full, None).await.unwrap();
        assert!(target.exists());
    }

    #[test]
    fn refuses_untrusted_hosts() {
        let dl = Downloader::new(reqwest::Client::new(), 2, CancellationToken::new());
        assert!(dl.check_trusted("https://piston-data.mojang.com/x").is_ok());
        assert!(dl.check_trusted("http://piston-data.mojang.com/x").is_err());
        assert!(dl.check_trusted("https://evil.example/x").is_err());
        assert!(dl.check_trusted("http://127.0.0.1/x").is_err());
    }
}
