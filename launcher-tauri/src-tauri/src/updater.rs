//! Self-update of the installed launcher from Lumora's own server, and from GitHub Releases when that has nothing or
//! does not answer. Where a file comes from does not matter for trust: a release needs `SHA256SUMS.txt` with an Ed25519 signature of the release key; the public half is
//! built in, the private half stays with whoever builds releases (packaging/SignRelease.java). A compromised server
//! or GitHub account alone cannot push an update. The setup's name carries its version, so the signed list also proves that an
//! older setup was not re-published as a newer one.
//!
//! The update itself is the new setup in passive mode: it waits for this launcher to end, replaces the files and
//! starts the launcher again.
//!
//! macOS and Linux have no self-update yet: a release counts when it carries the disk image or the AppImage, and only its
//! page is opened (also for the .deb, which is always next to the AppImage).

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

pub const REPOSITORY: &str = "LumoraClient/lumora-client";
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
    } else if cfg!(target_os = "linux") {
        format!("LumoraLauncher-{version}.AppImage")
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
    setup_size: u64,
    /// Folders with the setup, `SHA256SUMS.txt` and its signature; the next one counts when one fails.
    from: Vec<String>,
}

/// Where releases come from: Lumora's server and GitHub, both with the built-in key.
struct Source {
    /// The API of Lumora's server, ends with "/".
    own: String,
    /// GitHub's API.
    api: String,
    /// What pages and downloads on GitHub have to start with.
    base: String,
    key: String,
}

impl Source {
    fn official() -> Self {
        // tests of a whole update against a local server, development builds only: "<address>|<public key>"
        #[cfg(debug_assertions)]
        if let Some((addr, key)) = std::env::var("LUMORA_UPDATE_DEV").ok().and_then(|v| v.split_once('|').map(|(a, k)| (a.to_string(), k.to_string()))) {
            return Self { own: format!("{addr}/api/v1/"), api: format!("{addr}/api"), base: format!("{addr}/"), key };
        }
        Self {
            own: crate::builds::API.into(),
            api: format!("https://api.github.com/repos/{REPOSITORY}"),
            base: format!("https://github.com/{REPOSITORY}/releases/"),
            key: KEY.into(),
        }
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

fn notes(text: &Value) -> String {
    text.as_str().unwrap_or("").chars().take(4000).collect()
}

/// A release on Lumora's server; GitHub has the same files.
fn parse_own(r: &Value, prereleases: bool, source: &Source) -> Option<Release> {
    let version = r["version"].as_str().filter(|v| valid_version(v))?.to_string();
    if r["prerelease"].as_bool().unwrap_or(false) && !prereleases {
        return None;
    }
    let name = package_name(&version);
    let file = r["files"].as_array()?.iter().find(|f| f["name"].as_str() == Some(&name))?;
    Some(Release {
        notes: notes(&r["notes"]),
        page: format!("{}tag/v{version}", source.base),
        setup_size: file["size"].as_u64().unwrap_or(0),
        from: vec![format!("{}launcher/{version}/", source.own), format!("{}download/v{version}/", source.base)],
        version,
    })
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
    let name = package_name(&version);
    let (setup, setup_size) = asset(&name)?;
    let folder = setup.strip_suffix(&name).filter(|f| f.ends_with('/'))?.to_string();
    // GitHub keeps all files of a release in one folder
    if asset(SUMS)?.0 != format!("{folder}{SUMS}") || asset(SIG)?.0 != format!("{folder}{SIG}") {
        return None;
    }
    Some(Release { notes: notes(&r["body"]), setup_size, from: vec![folder], version, page })
}

/// The newest release above `current`.
fn newest(list: impl Iterator<Item = Release>, current: &str) -> Option<Release> {
    list.max_by(|a, b| compare(&a.version, &b.version)).filter(|r| compare(&r.version, current).is_gt())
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

async fn small(http: &reqwest::Client, url: &str, max: usize, timeout: u64) -> CmdResult<Vec<u8>> {
    let mut r = http.get(url).timeout(Duration::from_secs(timeout)).send().await.map_err(net)?;
    if !r.status().is_success() {
        return Err(plain(format!("HTTP {}", r.status().as_u16())));
    }
    let mut b = Vec::new();
    while let Some(chunk) = r.chunk().await.map_err(net)? {
        b.extend_from_slice(&chunk);
        if b.len() > max {
            return Err(ui("update.error.too_large", &[]));
        }
    }
    Ok(b)
}

/// Whether a release of Lumora's server has the file for this system.
fn for_this_system(r: &Value) -> bool {
    let Some(name) = r["version"].as_str().map(package_name) else { return false };
    r["files"].as_array().is_some_and(|l| l.iter().any(|f| f["name"].as_str() == Some(&name)))
}

/// The newest launcher: from Lumora's server, or from GitHub if that does not answer or has no release for this system.
async fn find(http: &reqwest::Client, source: &Source, prereleases: bool, current: &str) -> CmdResult<Option<Release>> {
    let own = small(http, &format!("{}launcher", source.own), 2 * 1024 * 1024, 15).await;
    let own = own.and_then(|b| serde_json::from_slice::<Value>(&b).map_err(|e| plain(e.to_string())));
    match own.as_ref().map(|v| v["releases"].as_array()) {
        Ok(Some(list)) if list.iter().any(for_this_system) => return Ok(newest(list.iter().filter_map(|r| parse_own(r, prereleases, source)), current)),
        Ok(_) => log::info!("No launcher for this system on Lumora's server, asking GitHub"),
        Err(e) => log::warn!("Launcher versions on Lumora's server: {} {:?}, asking GitHub", e.key, e.args),
    }
    let url = format!("{}/releases?per_page=30", source.api);
    let resp = http.get(&url).timeout(Duration::from_secs(30)).header("Accept", "application/vnd.github+json").send().await.map_err(net)?;
    if !resp.status().is_success() {
        return Err(plain(format!("HTTP {}", resp.status().as_u16())));
    }
    let list: Vec<Value> = resp.json().await.map_err(|e| ui("update.error.github", &[&e.without_url()]))?;
    Ok(newest(list.iter().filter_map(|r| parse(r, prereleases, &source.base)), current))
}

/// Downloads the setup into `dir`, from the first folder that has a valid one.
async fn download(http: &reqwest::Client, r: &Release, dir: &Path, key: &str, progress: impl Fn(u64, u64)) -> CmdResult<PathBuf> {
    let mut error = ui("update.launcher.manual", &[]);
    for from in &r.from {
        match download_from(http, r, from, dir, key, &progress).await {
            Ok(file) => return Ok(file),
            Err(e) => {
                log::warn!("Launcher {} from {from}: {} {:?}", r.version, e.key, e.args);
                error = e;
            }
        }
    }
    Err(error)
}

/// Checks the signed checksum list first. Only a verified file gets its final name.
async fn download_from(http: &reqwest::Client, r: &Release, from: &str, dir: &Path, key: &str, progress: &impl Fn(u64, u64)) -> CmdResult<PathBuf> {
    let sums = small(http, &format!("{from}{SUMS}"), 64 * 1024, 60).await?;
    let sig = small(http, &format!("{from}{SIG}"), 64 * 1024, 60).await?;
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
    let resp = http.get(format!("{from}{name}")).send().await.map_err(net)?;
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

/// Looks for a newer launcher (pre-releases only on that channel); None when up to date.
#[tauri::command]
pub async fn launcher_update_check(state: State<'_, AppState>) -> CmdResult<Option<LauncherRelease>> {
    let pre = state.game.config().0.bool_or("prereleases", false);
    let release = find(&http(), &Source::official(), pre, VERSION).await?;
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

    /// The newest of these GitHub releases.
    fn newest(list: &[Value], prereleases: bool, current: &str, base: &str) -> Option<Release> {
        super::newest(list.iter().filter_map(|r| parse(r, prereleases, base)), current)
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
        for other in ["LumoraLauncher-9.0.0-setup.exe", "LumoraLauncher-9.0.0.dmg", "LumoraLauncher-9.0.0.AppImage"].into_iter().filter(|n| *n != package_name("9.0.0")) {
            assert!(newest(&[release("v9.0.0", base, &[other, SUMS, SIG])], false, "0.4.1", base).is_none());
        }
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
        let r = Release { version: "0.4.2".into(), notes: String::new(), page: String::new(), setup_size: 5, from: vec![format!("{}/", s.uri())] };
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
        let (_s, r) = serve(vec![(name.as_str(), b"setup".to_vec()), (SIG, sign(&good)), (SUMS, good.clone())]).await;
        let d = tempfile::tempdir().unwrap();
        let file = download(&http, &r, d.path(), &public, |_, _| {}).await.unwrap();
        assert_eq!((std::fs::read(&file).unwrap(), file.file_name().unwrap().to_str().unwrap()), (b"setup".to_vec(), name.as_str()));

        // another file than the signed one: nothing stays behind
        let (_s, r) = serve(vec![(name.as_str(), b"virus".to_vec()), (SIG, sign(&good)), (SUMS, good.clone())]).await;
        let d = tempfile::tempdir().unwrap();
        assert_eq!(download(&http, &r, d.path(), &public, |_, _| {}).await.unwrap_err().key, "update.error.checksum");
        assert!(empty(d.path()));

        // a list signed with another key
        let other = b64(&SigningKey::from_bytes(&[8; 32]).sign(&good).to_bytes()).into_bytes();
        let (_s, r) = serve(vec![(name.as_str(), b"setup".to_vec()), (SIG, other), (SUMS, good)]).await;
        assert_eq!(download(&http, &r, d.path(), &public, |_, _| {}).await.unwrap_err().key, "update.error.signature");

        // an old, correctly signed release offered as a newer version
        let old = sums(&setup_name("0.4.0"), b"setup");
        let (_s, r) = serve(vec![(name.as_str(), b"setup".to_vec()), (SIG, sign(&old)), (SUMS, old)]).await;
        assert_eq!(download(&http, &r, d.path(), &public, |_, _| {}).await.unwrap_err().key, "update.error.missing");
        assert!(empty(d.path()));
    }

    #[tokio::test]
    async fn github_helps_out_when_the_own_server_cannot() {
        let (key, public) = keys();
        let name = setup_name("0.4.2");
        let sums = format!("{}  {name}\n", hashing::bytes(b"setup", Algo::Sha256)).into_bytes();
        let sig = b64(&key.sign(&sums).to_bytes()).into_bytes();
        let http = reqwest::Client::new();
        let answer = |body: Value| ResponseTemplate::new(200).set_body_json(body);
        let get = |p: String, r: ResponseTemplate| Mock::given(path(p)).respond_with(r);
        let own = |v: &str| json!({"version": v, "prerelease": v.contains('-'), "status": "active", "notes": "own", "files": [{"name": package_name(v), "size": 5}]});

        let s = MockServer::start().await;
        let source = Source { own: format!("{}/api/v1/", s.uri()), api: format!("{}/api", s.uri()), base: format!("{}/", s.uri()), key: public };
        get("/api/releases".into(), answer(json!([release("v0.4.3", &source.base, &[&package_name("0.4.3"), SUMS, SIG])]))).mount(&s).await;

        // no server, an error page, a server without any version and one without a file for this system: GitHub
        let others = json!({"releases": [{"version": "0.4.9", "files": [{"name": "LumoraLauncher-0.4.9.other", "size": 5}]}]});
        for r in [ResponseTemplate::new(502), ResponseTemplate::new(200).set_body_string("<html>"), answer(json!({"releases": []})), answer(others)] {
            let own = get("/api/v1/launcher".into(), r).mount_as_scoped(&s).await;
            assert_eq!(find(&http, &source, false, "0.4.1").await.unwrap().unwrap().version, "0.4.3");
            drop(own);
        }
        // the own server decides once it has versions, also when none is newer
        let list = json!({"releases": [own("0.4.2"), own("0.5.0-pre.1"), own("0.4.0"), own("9/../x"), {"version": "8.0.0", "files": []}]});
        get("/api/v1/launcher".into(), answer(list)).mount(&s).await;
        assert!(find(&http, &source, false, "0.4.2").await.unwrap().is_none());
        assert_eq!(find(&http, &source, true, "0.4.2").await.unwrap().unwrap().version, "0.5.0-pre.1");
        let r = find(&http, &source, false, "0.4.1").await.unwrap().unwrap();
        assert_eq!((r.version.as_str(), r.notes.as_str(), r.page), ("0.4.2", "own", format!("{}tag/v0.4.2", source.base)));

        // a damaged file on the own server: the one from GitHub, checked in the same way
        for (folder, setup) in [("api/v1/launcher/0.4.2", b"virus"), ("download/v0.4.2", b"setup")] {
            for (file, body) in [(name.as_str(), setup.to_vec()), (SUMS, sums.clone()), (SIG, sig.clone())] {
                get(format!("/{folder}/{file}"), ResponseTemplate::new(200).set_body_bytes(body)).mount(&s).await;
            }
        }
        let r = Release { version: "0.4.2".into(), notes: String::new(), page: String::new(), setup_size: 5, from: vec![format!("{}launcher/0.4.2/", source.own), format!("{}download/v0.4.2/", source.base)] };
        let d = tempfile::tempdir().unwrap();
        let file = download(&http, &r, d.path(), &source.key, |_, _| {}).await.unwrap();
        assert_eq!(std::fs::read(file).unwrap(), b"setup");
        assert_eq!(std::fs::read_dir(d.path()).unwrap().count(), 1);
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
