//! Self-update of the installed launcher from GitHub Releases, with the trust rules of the Java launcher's
//! `LauncherUpdate`: a release needs `SHA256SUMS.txt` with an Ed25519 signature of the release key; the public half is
//! built in, the private half stays with whoever builds releases (packaging/SignRelease.java). A compromised GitHub
//! account alone cannot push an update. The setup's name carries its version, so the signed list also proves that an
//! older setup was not re-published as a newer one.
//!
//! The update itself is the new setup in passive mode: it waits for this launcher to end, replaces the files and
//! starts the launcher again.
//!
//! macOS has no self-update yet: a release counts when it carries the disk image, and only its page is opened.

use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Duration;

use base64::Engine;
use ed25519_dalek::{Signature, VerifyingKey};
use futures_util::StreamExt;
use serde::Serialize;
use serde_json::Value;
use tauri::{AppHandle, Emitter, State};
use tokio::io::AsyncWriteExt;

use crate::game::components::{self, ComponentUpdate};
use crate::game::error::GameError;
use crate::game::hashing::{self, Algo, Expected, Hasher};
use crate::{AppState, UiError, VERSION};

pub const REPOSITORY: &str = "LumoraClient/lumora-launcher";
const SUMS: &str = "SHA256SUMS.txt";
const SIG: &str = "SHA256SUMS.txt.sig";
/// Largest setup accepted (protection against a wrong or endless download).
const MAX_SETUP: u64 = 1024 * 1024 * 1024;
const KEY: &str = include_str!("../../resources/update-key.pub");

type CmdResult<T> = Result<T, UiError>;

fn ui(key: &'static str, args: &[&dyn ToString]) -> UiError {
    GameError::new(key, args).into()
}

fn plain(detail: impl Into<String>) -> UiError {
    GameError::plain(detail).into()
}

/// File name of a version's setup.
pub fn setup_name(version: &str) -> String {
    format!("LumoraLauncher-{version}-setup.exe")
}

/// What a release has to carry to be an update for this system.
fn package_name(version: &str) -> String {
    if cfg!(target_os = "macos") {
        format!("LumoraLauncher-{version}.dmg")
    } else {
        setup_name(version)
    }
}

/// A release that carries a setup with signed checksums.
#[derive(Clone, Debug, PartialEq)]
struct Release {
    version: String,
    notes: String,
    page: String,
    setup: String,
    setup_size: u64,
    sums: String,
    sig: String,
}

/// Where releases come from: GitHub with the built-in key.
struct Source {
    api: String,
    /// What pages and downloads have to start with.
    base: String,
    key: String,
}

impl Source {
    fn official() -> Self {
        // tests of a whole update against a local server, development builds only: "<address>|<public key>"
        #[cfg(debug_assertions)]
        if let Some((addr, key)) = std::env::var("LUMORA_UPDATE_DEV").ok().and_then(|v| v.split_once('|').map(|(a, k)| (a.to_string(), k.to_string()))) {
            return Self { api: format!("{addr}/api"), base: format!("{addr}/"), key };
        }
        Self { api: format!("https://api.github.com/repos/{REPOSITORY}"), base: format!("https://github.com/{REPOSITORY}/releases/"), key: KEY.into() }
    }
}

/// Compares "0.2.0", "0.10.1", "1.0.0-beta" numerically (a pre-release sorts before its release).
pub fn compare(a: &str, b: &str) -> std::cmp::Ordering {
    let split = |s: &str| {
        let s = s.trim_start_matches('v');
        let (main, pre) = s.split_once(['-', '+']).map_or((s, None), |(m, p)| (m, Some(p.to_string())));
        (main.split('.').map(|x| x.parse::<u64>().unwrap_or(0)).collect::<Vec<_>>(), pre)
    };
    let (x, xp) = split(a);
    let (y, yp) = split(b);
    for i in 0..x.len().max(y.len()) {
        let o = x.get(i).unwrap_or(&0).cmp(y.get(i).unwrap_or(&0));
        if o.is_ne() {
            return o;
        }
    }
    match (xp, yp) {
        (None, Some(_)) => std::cmp::Ordering::Greater,
        (Some(_), None) => std::cmp::Ordering::Less,
        (Some(p), Some(q)) => p.cmp(&q),
        (None, None) => std::cmp::Ordering::Equal,
    }
}

/// "1.2.3" or "1.2.3-pre.1": the version becomes part of a file name.
fn valid_version(v: &str) -> bool {
    !v.is_empty() && v.len() <= 40 && v.starts_with(|c: char| c.is_ascii_digit()) && v.chars().all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '-')
}

fn parse(r: &Value, prereleases: bool, base: &str) -> Option<Release> {
    let flag = |k: &str| r[k].as_bool().unwrap_or(false);
    if flag("draft") || (flag("prerelease") && !prereleases) {
        return None;
    }
    let version = r["tag_name"].as_str()?.trim_start_matches('v').to_string();
    let page = r["html_url"].as_str().filter(|p| p.starts_with(base))?.to_string();
    if !valid_version(&version) {
        return None;
    }
    let asset = |name: &str| {
        let a = r["assets"].as_array()?.iter().find(|a| a["name"].as_str() == Some(name))?;
        let url = a["browser_download_url"].as_str().filter(|u| u.starts_with(base))?;
        Some((url.to_string(), a["size"].as_u64().unwrap_or(0)))
    };
    // releases of the Java launcher have no setup of this launcher: not an update for it
    let (setup, setup_size) = asset(&package_name(&version))?;
    Some(Release {
        notes: r["body"].as_str().unwrap_or("").chars().take(4000).collect(),
        setup,
        setup_size,
        sums: asset(SUMS)?.0,
        sig: asset(SIG)?.0,
        version,
        page,
    })
}

/// The newest release above `current`.
fn newest(list: &[Value], prereleases: bool, current: &str, base: &str) -> Option<Release> {
    list.iter().filter_map(|r| parse(r, prereleases, base)).max_by(|a, b| compare(&a.version, &b.version)).filter(|r| compare(&r.version, current).is_gt())
}

/// Whether `signature` (base64) is the release key's signature of `data`; the key is X.509 DER in base64.
fn verify(data: &[u8], signature: &str, key: &str) -> bool {
    let b64 = base64::engine::general_purpose::STANDARD;
    // SubjectPublicKeyInfo of an Ed25519 key: a fixed prefix and the 32 bytes of the key
    const PREFIX: &[u8] = &[0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00];
    let Some(raw) = b64.decode(key.trim()).ok().and_then(|der| <[u8; 32]>::try_from(der.strip_prefix(PREFIX)?).ok()) else { return false };
    let (Ok(key), Ok(sig)) = (VerifyingKey::from_bytes(&raw), b64.decode(signature.trim())) else { return false };
    Signature::from_slice(&sig).is_ok_and(|s| key.verify_strict(data, &s).is_ok())
}

/// Hash of a file in a "hash  name" list (sha256sum format).
fn sha256_of(sums: &str, file: &str) -> Option<Expected> {
    sums.lines().find_map(|l| {
        let (hash, name) = l.trim().split_once(char::is_whitespace)?;
        (name.trim_start().trim_start_matches('*') == file).then(|| Expected::new(Algo::Sha256, hash).ok())?
    })
}

fn net(e: reqwest::Error) -> UiError {
    // without the address: GitHub's download links carry temporary access parameters
    plain(e.without_url().to_string())
}

async fn small(http: &reqwest::Client, url: &str) -> CmdResult<Vec<u8>> {
    let r = http.get(url).timeout(Duration::from_secs(60)).send().await.map_err(net)?;
    if !r.status().is_success() {
        return Err(plain(format!("HTTP {}", r.status().as_u16())));
    }
    if r.content_length().is_some_and(|l| l > 64 * 1024) {
        return Err(ui("update.error.too_large", &[]));
    }
    let b = r.bytes().await.map_err(net)?;
    if b.len() > 64 * 1024 {
        return Err(ui("update.error.too_large", &[]));
    }
    Ok(b.to_vec())
}

/// Downloads the setup into `dir` after checking the signed checksum list. Only a verified file gets its final name.
async fn download(http: &reqwest::Client, r: &Release, dir: &Path, key: &str, progress: impl Fn(u64, u64)) -> CmdResult<PathBuf> {
    let sums = small(http, &r.sums).await?;
    let sig = small(http, &r.sig).await?;
    if !verify(&sums, &String::from_utf8_lossy(&sig), key) {
        return Err(ui("update.error.signature", &[]));
    }
    let name = setup_name(&r.version);
    let expected = sha256_of(&String::from_utf8_lossy(&sums), &name).ok_or_else(|| ui("update.error.missing", &[&name, &SUMS]))?;
    if r.setup_size > MAX_SETUP {
        return Err(ui("update.error.too_large", &[]));
    }
    let io = |e: std::io::Error| plain(e.to_string());
    tokio::fs::create_dir_all(dir).await.map_err(io)?;
    let target = dir.join(&name);
    let (t, e) = (target.clone(), expected.clone());
    if tokio::task::spawn_blocking(move || hashing::matches(&t, &e)).await.unwrap_or(false) {
        return Ok(target);
    }
    let tmp = tempfile::Builder::new().prefix("setup").suffix(".part").tempfile_in(dir).map_err(io)?.into_temp_path();
    let resp = http.get(&r.setup).send().await.map_err(net)?;
    if !resp.status().is_success() {
        return Err(plain(format!("HTTP {}", resp.status().as_u16())));
    }
    let total = resp.content_length().unwrap_or(r.setup_size);
    let mut file = tokio::fs::File::create(&tmp).await.map_err(io)?;
    let mut hasher = Hasher::new(Algo::Sha256);
    let mut done = 0u64;
    let mut body = resp.bytes_stream();
    while let Some(chunk) = body.next().await {
        let chunk = chunk.map_err(net)?;
        done += chunk.len() as u64;
        if done > MAX_SETUP {
            return Err(ui("update.error.too_large", &[]));
        }
        hasher.update(&chunk);
        file.write_all(&chunk).await.map_err(io)?;
        progress(done, total);
    }
    file.sync_all().await.map_err(io)?;
    drop(file);
    if hasher.finish() != expected.hex {
        return Err(ui("update.error.checksum", &[]));
    }
    tmp.persist(&target).map_err(|e| plain(e.error.to_string()))?;
    Ok(target)
}

/// The folder of the installed launcher (the setup puts `uninstall.exe` next to it); None for development builds and
/// copies of the EXE, which can only open the release page.
fn install_dir() -> Option<PathBuf> {
    // the setup is a Windows program
    if !cfg!(windows) {
        return None;
    }
    #[cfg(debug_assertions)]
    if let Some(d) = std::env::var_os("LUMORA_UPDATE_DEV_DIR") {
        return Some(d.into());
    }
    if cfg!(debug_assertions) {
        return None;
    }
    let dir = std::env::current_exe().ok()?.parent()?.to_path_buf();
    dir.join("uninstall.exe").is_file().then_some(dir)
}

/// Whether a game still uses the bundled files (it may have been started before this launcher was): the setup could
/// not replace them.
#[cfg(windows)]
fn bundled_in_use(dir: &Path) -> bool {
    use std::os::windows::fs::OpenOptionsExt;
    const SHARING_VIOLATION: i32 = 32;
    let Ok(files) = std::fs::read_dir(dir.join("bundled")) else { return false };
    files.flatten().any(|f| {
        let r = std::fs::OpenOptions::new().read(true).share_mode(0).open(f.path());
        r.is_err_and(|e| e.raw_os_error() == Some(SHARING_VIOLATION))
    })
}

#[cfg(not(windows))]
fn bundled_in_use(_dir: &Path) -> bool {
    false
}

static FOUND: Mutex<Option<Release>> = Mutex::new(None);
/// At most one update at a time.
static RUNNING: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

fn found() -> Option<Release> {
    FOUND.lock().unwrap_or_else(|e| e.into_inner()).clone()
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LauncherRelease {
    version: String,
    current: &'static str,
    notes: String,
    /// The launcher can install it itself; else only the release page can be opened.
    installable: bool,
}

/// Looks for a newer launcher on GitHub Releases (pre-releases only on that channel); None when up to date.
#[tauri::command]
pub async fn launcher_update_check(state: State<'_, AppState>) -> CmdResult<Option<LauncherRelease>> {
    let pre = state.game.config().0.bool_or("prereleases", false);
    let source = Source::official();
    let url = format!("{}/releases?per_page=30", source.api);
    let resp = http().get(&url).timeout(Duration::from_secs(30)).header("Accept", "application/vnd.github+json").send().await.map_err(net)?;
    if !resp.status().is_success() {
        return Err(plain(format!("HTTP {}", resp.status().as_u16())));
    }
    let list: Vec<Value> = resp.json().await.map_err(|e| ui("update.error.github", &[&e.without_url()]))?;
    let release = newest(&list, pre, VERSION, &source.base);
    *FOUND.lock().unwrap_or_else(|e| e.into_inner()) = release.clone();
    Ok(release.map(|r| LauncherRelease { version: r.version, current: VERSION, notes: r.notes, installable: install_dir().is_some() }))
}

/// Opens the page of the release the last check found.
#[tauri::command]
pub fn launcher_update_open() -> CmdResult<()> {
    match found() {
        Some(r) => crate::open_external(&r.page).map_err(|e| UiError { key: "auth.browser_failed".into(), args: vec![e] }),
        None => Ok(()),
    }
}

// ---- resource packs of the catalog

static COMPONENTS: Mutex<Vec<ComponentUpdate>> = Mutex::new(Vec::new());

/// Newer versions of the selected instance's resource packs.
#[tauri::command]
pub async fn component_updates_check(state: State<'_, AppState>) -> CmdResult<Vec<ComponentUpdate>> {
    let list = match state.game.pack_profile() {
        Some(p) => components::check(&state.content.repo.modrinth, state.game.catalog(), p).await,
        None => Vec::new(),
    };
    COMPONENTS.lock().unwrap_or_else(|e| e.into_inner()).clone_from(&list);
    Ok(list)
}

/// Takes over the updates the last check found; they are installed after a restart of the launcher.
#[tauri::command]
pub fn component_updates_apply(state: State<'_, AppState>) -> CmdResult<()> {
    let list = COMPONENTS.lock().unwrap_or_else(|e| e.into_inner()).clone();
    Ok(components::write_override(&state.paths.catalog_changes(), &list)?)
}

// ---- installing

#[derive(Serialize, Clone)]
struct UpdateProgress {
    done: u64,
    total: u64,
}

/// Downloads and verifies the setup of the release the last check found, starts it and ends the launcher; the setup
/// starts the new version.
#[tauri::command]
pub async fn launcher_update_install(app: AppHandle, state: State<'_, AppState>) -> CmdResult<()> {
    let Ok(_one) = RUNNING.try_lock() else { return Ok(()) };
    let (Some(release), Some(dir)) = (found(), install_dir()) else { return Err(ui("update.launcher.manual", &[])) };
    let source = Source::official();
    let last = Mutex::new(std::time::Instant::now());
    let setup = download(&http(), &release, &folder(state.paths.root()), &source.key, |done, total| {
        let mut last = last.lock().unwrap_or_else(|e| e.into_inner());
        if done >= total || last.elapsed() > Duration::from_millis(150) {
            *last = std::time::Instant::now();
            let _ = app.emit("launcher-update", UpdateProgress { done, total });
        }
    })
    .await?;
    if !state.game.running().is_empty() || state.game.is_preparing() || bundled_in_use(&dir) {
        return Err(ui("update.launcher.quit_game", &[]));
    }
    log::info!("Updating {VERSION} to {}: starting the setup", release.version);
    // passive (progress window only), start the launcher again, keep the player's shortcuts as they are
    std::process::Command::new(&setup).args(["/P", "/R", "/UPDATE"]).spawn().map_err(|e| plain(e.to_string()))?;
    app.exit(0);
    Ok(())
}

fn http() -> reqwest::Client {
    #[cfg(debug_assertions)]
    if std::env::var_os("LUMORA_UPDATE_DEV").is_some() {
        return reqwest::Client::new();
    }
    crate::net::download_client()
}

fn folder(root: &Path) -> PathBuf {
    root.join("cache").join("launcher-update")
}

/// Removes setups that are installed by now.
pub fn clean(root: &Path) {
    let Ok(files) = std::fs::read_dir(folder(root)) else { return };
    for f in files.flatten() {
        let name = f.file_name().to_string_lossy().into_owned();
        let version = name.strip_prefix("LumoraLauncher-").and_then(|n| n.strip_suffix("-setup.exe"));
        if version.is_some_and(|v| compare(v, VERSION).is_le()) {
            let _ = std::fs::remove_file(f.path());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey};
    use serde_json::json;
    use wiremock::matchers::path;
    use wiremock::{Mock, MockServer, ResponseTemplate};

    fn b64(b: &[u8]) -> String {
        base64::engine::general_purpose::STANDARD.encode(b)
    }

    fn keys() -> (SigningKey, String) {
        let key = SigningKey::from_bytes(&[7; 32]);
        let mut der = vec![0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00];
        der.extend(key.verifying_key().to_bytes());
        (key, b64(&der))
    }

    fn release(tag: &str, base: &str, assets: &[&str]) -> Value {
        let assets: Vec<Value> = assets.iter().map(|n| json!({"name": n, "size": 3, "browser_download_url": format!("{base}download/{n}")})).collect();
        json!({"tag_name": tag, "html_url": format!("{base}tag/{tag}"), "body": "notes", "assets": assets})
    }

    #[test]
    fn versions_compare() {
        assert!(compare("0.4.0", "0.3.106").is_gt());
        assert!(compare("0.4.0-pre.1", "0.4.0").is_lt());
        assert!(compare("v1.0", "1.0.0").is_eq());
    }

    #[test]
    fn only_newer_releases_with_a_signed_setup_count() {
        let base = "https://github.com/x/";
        let full = |v: &str| release(&format!("v{v}"), base, &[&package_name(v), SUMS, SIG]);
        assert_eq!(newest(&[full("0.4.1"), full("0.4.10"), full("0.4.2")], false, "0.4.1", base).unwrap().version, "0.4.10");
        assert!(newest(&[full("0.4.1")], false, "0.4.1", base).is_none());
        // the Java launcher's release, one without a signature, and a setup named after another version
        assert!(newest(&[release("v9.0.0", base, &["LumoraClient.exe", SUMS, SIG])], false, "0.4.1", base).is_none());
        assert!(newest(&[release("v9.0.0", base, &[&package_name("9.0.0"), SUMS])], false, "0.4.1", base).is_none());
        assert!(newest(&[release("v9.0.0", base, &[&package_name("0.4.0"), SUMS, SIG])], false, "0.4.1", base).is_none());
        // links elsewhere, and versions that are no file name
        assert!(newest(&[full("9.0.0")], false, "0.4.1", "https://github.com/y/").is_none());
        assert!(newest(&[release("v9/../x", base, &[&package_name("9/../x"), SUMS, SIG])], false, "0.4.1", base).is_none());
        // the file of another system is no update here
        let other = if cfg!(target_os = "macos") { "LumoraLauncher-9.0.0-setup.exe" } else { "LumoraLauncher-9.0.0.dmg" };
        assert!(newest(&[release("v9.0.0", base, &[other, SUMS, SIG])], false, "0.4.1", base).is_none());
        let mut pre = full("0.5.0");
        pre["prerelease"] = json!(true);
        assert!(newest(&[pre.clone()], false, "0.4.1", base).is_none() && newest(&[pre], true, "0.4.1", base).is_some());
    }

    #[test]
    fn the_built_in_key_is_readable() {
        // a valid key refuses a wrong signature; this checks that the shipped file parses at all
        let der = base64::engine::general_purpose::STANDARD.decode(KEY.trim()).unwrap();
        assert_eq!(der.len(), 44);
        assert!(VerifyingKey::from_bytes(&der[12..].try_into().unwrap()).is_ok());
        assert!(!verify(b"x", &b64(&[0; 64]), KEY));
    }

    #[test]
    fn checksum_lists() {
        let h = "a".repeat(64);
        assert_eq!(sha256_of(&format!("{h}  a.exe\r\n{h} *b c.exe\n"), "b c.exe").unwrap().hex, h);
        assert!(sha256_of(&format!("{h}  sub/a.exe\nxyz  a.exe\n"), "a.exe").is_none());
    }

    async fn serve(files: Vec<(&str, Vec<u8>)>) -> (MockServer, Release) {
        let s = MockServer::start().await;
        for (p, b) in files {
            Mock::given(path(format!("/{p}"))).respond_with(ResponseTemplate::new(200).set_body_bytes(b)).mount(&s).await;
        }
        let u = |p: &str| format!("{}/{p}", s.uri());
        let r = Release { version: "0.4.2".into(), notes: String::new(), page: String::new(), setup: u("setup"), setup_size: 5, sums: u("sums"), sig: u("sig") };
        (s, r)
    }

    #[tokio::test]
    async fn installs_only_what_the_release_key_signed() {
        let (key, public) = keys();
        let http = reqwest::Client::new();
        let sums = |name: &str, data: &[u8]| format!("{}  {name}\n", hashing::bytes(data, Algo::Sha256)).into_bytes();
        let sign = |d: &[u8]| b64(&key.sign(d).to_bytes()).into_bytes();
        let name = setup_name("0.4.2");
        let empty = |d: &Path| std::fs::read_dir(d).map(|r| r.count()).unwrap_or(0) == 0;

        let good = sums(&name, b"setup");
        let (_s, r) = serve(vec![("setup", b"setup".to_vec()), ("sig", sign(&good)), ("sums", good.clone())]).await;
        let d = tempfile::tempdir().unwrap();
        let file = download(&http, &r, d.path(), &public, |_, _| {}).await.unwrap();
        assert_eq!((std::fs::read(&file).unwrap(), file.file_name().unwrap().to_str().unwrap()), (b"setup".to_vec(), name.as_str()));

        // another file than the signed one: nothing stays behind
        let (_s, r) = serve(vec![("setup", b"virus".to_vec()), ("sig", sign(&good)), ("sums", good.clone())]).await;
        let d = tempfile::tempdir().unwrap();
        assert_eq!(download(&http, &r, d.path(), &public, |_, _| {}).await.unwrap_err().key, "update.error.checksum");
        assert!(empty(d.path()));

        // a list signed with another key
        let other = b64(&SigningKey::from_bytes(&[8; 32]).sign(&good).to_bytes()).into_bytes();
        let (_s, r) = serve(vec![("setup", b"setup".to_vec()), ("sig", other), ("sums", good)]).await;
        assert_eq!(download(&http, &r, d.path(), &public, |_, _| {}).await.unwrap_err().key, "update.error.signature");

        // an old, correctly signed release offered as a newer version
        let old = sums(&setup_name("0.4.0"), b"setup");
        let (_s, r) = serve(vec![("setup", b"setup".to_vec()), ("sig", sign(&old)), ("sums", old)]).await;
        assert_eq!(download(&http, &r, d.path(), &public, |_, _| {}).await.unwrap_err().key, "update.error.missing");
        assert!(empty(d.path()));
    }

    #[test]
    fn installed_setups_are_removed() {
        let d = tempfile::tempdir().unwrap();
        let f = folder(d.path());
        std::fs::create_dir_all(&f).unwrap();
        for n in [setup_name(VERSION), setup_name("0.0.1"), setup_name("99.0.0"), "LumoraClient-0.3.107.exe".into()] {
            std::fs::write(f.join(n), b"x").unwrap();
        }
        clean(d.path());
        let mut left: Vec<String> = std::fs::read_dir(&f).unwrap().flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect();
        left.sort();
        assert_eq!(left, ["LumoraClient-0.3.107.exe".to_string(), setup_name("99.0.0")]);
    }

    #[cfg(windows)]
    #[test]
    fn notices_files_a_game_still_uses() {
        let d = tempfile::tempdir().unwrap();
        std::fs::create_dir(d.path().join("bundled")).unwrap();
        let jar = d.path().join("bundled").join("lumora-loader.jar");
        std::fs::write(&jar, b"x").unwrap();
        assert!(!bundled_in_use(d.path()));
        let open = std::fs::File::open(&jar).unwrap();
        assert!(bundled_in_use(d.path()));
        drop(open);
        assert!(!bundled_in_use(d.path()));
    }
}
