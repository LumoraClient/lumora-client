//! Files of encrypted messages: chosen by the player, encrypted here and only then given to the server, and the way back.
//! A picture is cleaned of everything a camera or a program wrote into it. Keys never go to the page, and on the disk stays
//! only what the server has as well: the encrypted file.

use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};
use std::time::Duration;

use base64::prelude::{Engine, BASE64_STANDARD as B64};
use futures_util::StreamExt;
use lumora_e2ee::{FileKind, FileRef, MAX_FILE, MAX_FILES};
use reqwest::header::CONTENT_LENGTH;
use reqwest::StatusCode;
use serde::Serialize;
use serde_json::{json, Value};
use tauri::{AppHandle, State};
use tauri_plugin_dialog::DialogExt;
use tokio::sync::Semaphore;
use tokio_util::sync::CancellationToken;

use super::client::{Client, Event};
use super::links::Link;
use super::model::{text, Failure};
use super::rules;
use crate::e2ee::files::Folder;
use crate::{AppState, UiError};

type Result<T> = std::result::Result<T, Failure>;

const ROUTE: &str = "/api/v1/social/files/";
/// What the disk keeps of the files that were looked at.
const CACHE_MAX: u64 = 200 << 20;
/// Files that are chosen and wait to be sent, in all chats together.
const WAITING_MAX: usize = 50;
/// A bigger picture is only shown by its name before it is sent.
const PREVIEW_MAX: usize = 8 << 20;
/// Downloads at the same time.
const LOADS: usize = 3;
const PART: usize = 64 << 10;

fn plain(key: &str) -> Failure {
    UiError { key: key.into(), args: Vec::new() }.into()
}

fn failed() -> Failure {
    plain("chat.file.failed")
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

async fn aside<T: Send + 'static>(f: impl FnOnce() -> T + Send + 'static) -> Result<T> {
    tauri::async_runtime::spawn_blocking(f).await.map_err(|_| plain("common.failed"))
}

#[derive(Clone)]
enum Source {
    /// Read again when it is sent.
    Disk(PathBuf),
    /// From the clipboard.
    Memory(Arc<Vec<u8>>),
}

#[derive(Clone)]
struct Waiting {
    name: String,
    source: Source,
}

/// A file the player chose, before it is sent.
#[derive(Serialize)]
pub struct Chosen {
    token: u32,
    name: String,
    size: usize,
    kind: FileKind,
    /// `data:` address of a picture.
    preview: Option<String>,
}

#[derive(Default)]
struct Shelf {
    last: u32,
    waiting: BTreeMap<u32, Waiting>,
    /// Files of reports, by the number of the report and their own: the page never sees their keys.
    reported: HashMap<(i64, String), FileRef>,
    /// Ends what is being sent right now.
    stop: Option<CancellationToken>,
}

pub struct Files {
    shelf: Mutex<Shelf>,
    base: Mutex<String>,
    http: OnceLock<reqwest::Client>,
    loads: Semaphore,
    cache: Option<PathBuf>,
}

impl Files {
    /// `url`: of the connection. The files are at the same server.
    pub fn new(url: &str, folder: Option<Folder>) -> Self {
        let base = url.replacen("ws", "http", 1);
        // a server that was started by hand has two ports; only development builds connect to such a one
        let by_hand = if cfg!(debug_assertions) && base.starts_with("http:") { std::env::var("LUMORA_SOCIAL_FILES").ok() } else { None };
        let base = by_hand.filter(|b| b.starts_with("http://127.0.0.1:")).unwrap_or(base);
        Self {
            shelf: Mutex::default(),
            base: Mutex::new(base.trim_end_matches('/').to_string()),
            http: OnceLock::new(),
            loads: Semaphore::new(LOADS),
            cache: folder.map(|f| f.cache()),
        }
    }

    #[cfg(test)]
    pub fn at(&self, base: &str) {
        *lock(&self.base) = base.trim_end_matches('/').to_string();
    }

    fn address(&self, id: &str) -> String {
        format!("{}{ROUTE}{id}", lock(&self.base))
    }

    /// Goes nowhere but to the server: a ticket must not follow a redirect.
    fn http(&self) -> &reqwest::Client {
        self.http.get_or_init(|| {
            reqwest::Client::builder()
                .user_agent(crate::net::user_agent())
                .connect_timeout(Duration::from_secs(15))
                .read_timeout(Duration::from_secs(60))
                .redirect(reqwest::redirect::Policy::none())
                .https_only(lock(&self.base).starts_with("https:"))
                .build()
                .expect("HTTP client")
        })
    }

    fn put(&self, name: String, source: Source) -> Result<u32> {
        let mut s = lock(&self.shelf);
        if s.waiting.len() >= WAITING_MAX {
            return Err(UiError { key: "chat.file.too_many".into(), args: vec![MAX_FILES.to_string()] }.into());
        }
        s.last += 1;
        let token = s.last;
        s.waiting.insert(token, Waiting { name, source });
        Ok(token)
    }

    /// Takes chosen files away again.
    pub fn leave(&self, tokens: &[u32]) {
        let mut s = lock(&self.shelf);
        s.waiting.retain(|token, _| !tokens.contains(token));
    }

    pub fn stop(&self) {
        if let Some(stop) = &lock(&self.shelf).stop {
            stop.cancel();
        }
    }

    pub fn reported(&self, report: i64, files: &[FileRef]) {
        let mut s = lock(&self.shelf);
        s.reported.extend(files.iter().map(|f| ((report, hex::encode(f.id)), f.clone())));
    }

    fn cached(&self, id: &str) -> Option<PathBuf> {
        self.cache.as_ref().map(|dir| dir.join(id))
    }
}

/// Reads a file the player chose and says what it is.
fn look(name: &str, source: &Source, max: usize) -> Result<(usize, FileKind, Option<String>)> {
    let data = read(source, max)?;
    let kind = FileKind::of(&data);
    if kind == FileKind::File {
        return Ok((data.len(), kind, None));
    }
    let clean = lumora_e2ee::clean_picture(&data).map_err(|_| damaged(name))?;
    let preview = (clean.len() <= PREVIEW_MAX).then(|| data_url(kind, &clean));
    Ok((data.len(), kind, preview))
}

fn damaged(name: &str) -> Failure {
    UiError { key: "chat.file.damaged".into(), args: vec![name.to_string()] }.into()
}

/// `max`: in bytes.
fn read(source: &Source, max: usize) -> Result<Vec<u8>> {
    let too_large = || Failure::from(UiError { key: "chat.file.too_large".into(), args: vec![(max >> 20).to_string()] });
    match source {
        Source::Disk(path) => {
            let size = std::fs::metadata(path).ok().filter(std::fs::Metadata::is_file).ok_or_else(|| plain("chat.file.unreadable"))?.len();
            if size > max as u64 {
                return Err(too_large());
            }
            // an empty one as well
            lumora_e2ee::read_file(path).map_err(|_| plain("chat.file.unreadable"))
        }
        Source::Memory(data) if data.len() > max => Err(too_large()),
        Source::Memory(data) => Ok(data.to_vec()),
    }
}

fn data_url(kind: FileKind, data: &[u8]) -> String {
    let mime = match kind {
        FileKind::Png => "image/png",
        FileKind::Jpeg => "image/jpeg",
        FileKind::Gif => "image/gif",
        FileKind::Webp => "image/webp",
        FileKind::File => "application/octet-stream",
    };
    format!("data:{mime};base64,{}", B64.encode(data))
}

async fn choose(client: &Client, name: String, source: Source) -> Result<Chosen> {
    let (name, max) = (lumora_e2ee::file_name(&name), client.file_max());
    let (n, s) = (name.clone(), source.clone());
    let (size, kind, preview) = aside(move || look(&n, &s, max)).await??;
    Ok(Chosen { token: client.files.put(name.clone(), source)?, name, size, kind, preview })
}

/// What a message with files says besides them.
pub struct Words {
    pub text: String,
    pub quote: Option<String>,
    pub mentions: Vec<String>,
    pub link: Option<Link>,
}

/// Gives the files to the server and then writes the message. If something goes wrong, nothing stays there.
pub async fn send(client: &Arc<Client>, uuid: &str, tokens: &[u32], words: Words) -> Result<()> {
    let stop = CancellationToken::new();
    let waiting = {
        let mut s = lock(&client.files.shelf);
        if s.stop.is_some() {
            return Err(plain("chat.file.busy"));
        }
        let waiting: Option<Vec<Waiting>> = tokens.iter().map(|t| s.waiting.get(t).cloned()).collect();
        let waiting = waiting.filter(|w| (1..=MAX_FILES).contains(&w.len())).ok_or_else(|| plain("common.failed"))?;
        s.stop = Some(stop.clone());
        waiting
    };
    let mut there = Vec::new();
    let sent = tokio::select! {
        done = give_all(client, uuid, waiting, words, &mut there) => done,
        () = stop.cancelled() => Err(plain("chat.file.stopped")),
    };
    lock(&client.files.shelf).stop = None;
    match &sent {
        Ok(()) => client.files.leave(tokens),
        Err(_) if !there.is_empty() => {
            let (client, body) = (client.clone(), json!({"op": "file.drop", "ids": there}));
            tauri::async_runtime::spawn(async move { drop(client.call(body).await) });
        }
        Err(_) => {}
    }
    sent
}

async fn give_all(client: &Arc<Client>, uuid: &str, waiting: Vec<Waiting>, words: Words, there: &mut Vec<String>) -> Result<()> {
    let (max, n) = (client.file_max(), waiting.len() as u64);
    let mut files = Vec::new();
    for (i, Waiting { name, source }) in waiting.into_iter().enumerate() {
        let sealed = aside(move || {
            let data = read(&source, max)?;
            lumora_e2ee::seal_file(&name, data).map_err(|_| damaged(&name))
        })
        .await??;
        let about = json!({"op": "file.new", "size": sealed.data.len(), "hash": B64.encode(sealed.file.hash)});
        let place = client.call(about).await?;
        let id = rules::uuid(text(&place, "id")).ok_or_else(failed)?;
        there.push(id.clone());
        give(client, &id, text(&place, "ticket"), sealed.data, move |part| (i as u64 * 100 + part) / n).await?;
        let mut file = sealed.file.json();
        file["id"] = id.into();
        files.push(file);
    }
    let Words { text, quote, mentions, link } = words;
    let command = json!({"do": "write", "uuid": uuid, "kind": "text", "text": text, "quote": quote, "mentions": mentions, "files": files, "link": link});
    client.chats.say(command).await
}

/// `share`: percent of everything, from the percent of this file.
pub(super) async fn give(client: &Arc<Client>, id: &str, ticket: &str, data: Vec<u8>, share: impl Fn(u64) -> u64 + Send + Sync + 'static) -> Result<()> {
    let (size, teller) = (data.len(), Arc::downgrade(client));
    let mut told = 0;
    let mut parts = data.chunks(PART).map(<[u8]>::to_vec).collect::<Vec<_>>().into_iter();
    drop(data);
    let mut done = 0;
    let body = futures_util::stream::poll_fn(move |_| {
        std::task::Poll::Ready(parts.next().map(|part| {
            done += part.len();
            let percent = share(done as u64 * 100 / size as u64);
            if percent != told {
                told = percent;
                if let Some(client) = teller.upgrade() {
                    client.fire(Event::Sending { percent });
                }
            }
            Ok::<_, std::convert::Infallible>(part)
        }))
    });
    let request = client.files.http().put(client.files.address(id)).bearer_auth(ticket).header(CONTENT_LENGTH, size);
    let answer = request.body(reqwest::Body::wrap_stream(body)).send().await.map_err(|e| {
        log::warn!("Lumora Social: a file could not be sent: {}", e.without_url());
        failed()
    })?;
    if answer.status() == StatusCode::NO_CONTENT {
        return Ok(());
    }
    log::warn!("Lumora Social: a file was not taken: HTTP {}", answer.status().as_u16());
    Err(failed())
}

/// Loads an encrypted file with the ticket of `opened`, at most as much as the message says.
async fn fetch(client: &Client, file: &FileRef, opened: &Value) -> Result<Vec<u8>> {
    let size = lumora_e2ee::sealed_size(file.size as usize);
    let request = client.files.http().get(client.files.address(&hex::encode(file.id))).bearer_auth(text(opened, "ticket"));
    let answer = request.send().await.map_err(|e| {
        log::warn!("Lumora Social: a file could not be loaded: {}", e.without_url());
        failed()
    })?;
    match answer.status() {
        StatusCode::OK => {}
        StatusCode::NOT_FOUND => return Err(plain("social.server.file.gone")),
        _ => return Err(failed()),
    }
    let mut data = Vec::with_capacity(size);
    let mut parts = answer.bytes_stream();
    while let Some(part) = parts.next().await {
        let part = part.map_err(|_| failed())?;
        if data.len() + part.len() > size {
            return Err(plain("chat.file.wrong"));
        }
        data.extend_from_slice(&part);
    }
    Ok(data)
}

/// What to do with a file that is here.
pub(super) type Open<T> = fn(&FileRef, &[u8]) -> lumora_e2ee::Result<T>;

/// The file of a message, from the disk or the server.
pub(super) async fn load<T: Send + 'static>(client: &Client, file: FileRef, open: Open<T>) -> Result<T> {
    let _one = client.files.loads.acquire().await.map_err(|_| failed())?;
    let id = hex::encode(file.id);
    let cached = client.files.cached(&id);
    if let Some(path) = cached.clone() {
        let file = file.clone();
        // one that is damaged is loaded again
        if let Some(opened) = aside(move || std::fs::read(path).ok().and_then(|data| open(&file, &data).ok())).await? {
            return Ok(opened);
        }
    }
    let opened = client.call(json!({"op": "file.open", "id": id})).await?;
    let data = fetch(client, &file, &opened).await?;
    aside(move || {
        let opened = open(&file, &data).map_err(|_| plain("chat.file.wrong"))?;
        if let Some(path) = cached {
            keep(&path, &data, CACHE_MAX);
        }
        Ok(opened)
    })
    .await?
}

/// Keeps an encrypted file for the next time; the ones that were here the longest make room.
fn keep(path: &Path, data: &[u8], max: u64) {
    let Some(dir) = path.parent() else { return };
    if std::fs::create_dir_all(dir).is_err() || crate::fsutil::write_atomically(path, data).is_err() {
        return;
    }
    let all = std::fs::read_dir(dir).into_iter().flatten().flatten();
    let mut all: Vec<_> = all.filter_map(|e| e.metadata().ok().map(|m| (m.modified().ok(), m.len(), e.path()))).collect();
    all.sort();
    let mut total: u64 = all.iter().map(|(_, size, _)| size).sum();
    for (_, size, old) in all {
        if total <= max {
            return;
        }
        if std::fs::remove_file(old).is_ok() {
            total -= size;
        }
    }
}

fn picture(file: &FileRef, data: &[u8]) -> lumora_e2ee::Result<String> {
    lumora_e2ee::open_picture(file, data).map(|clean| data_url(FileKind::of(&clean), &clean))
}

pub(super) fn whole(file: &FileRef, data: &[u8]) -> lumora_e2ee::Result<Vec<u8>> {
    lumora_e2ee::open_file(file, data).map(|data| data.to_vec())
}

/// Tells the system that the file came from somebody else: it warns before a program among them is started.
fn mark(path: &Path) {
    #[cfg(windows)]
    {
        let mut zone = path.as_os_str().to_owned();
        zone.push(":Zone.Identifier");
        // a stick without NTFS has no place for it
        let _ = std::fs::write(zone, b"[ZoneTransfer]\r\nZoneId=3\r\n");
    }
    #[cfg(target_os = "macos")]
    {
        use std::os::unix::ffi::OsStrExt;
        let value = format!("0081;{:x};Lumora;", crate::game::stats::now_millis() / 1000);
        if let Ok(path) = std::ffi::CString::new(path.as_os_str().as_bytes()) {
            // SAFETY: both strings end with a zero and outlive the call, the length is that of the value
            unsafe { libc::setxattr(path.as_ptr(), c"com.apple.quarantine".as_ptr(), value.as_ptr().cast(), value.len(), 0, 0) };
        }
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    let _ = path;
}

/// Asks where to, then loads the file. None: the player did not want to.
async fn save(app: &AppHandle, client: &Client, file: FileRef) -> Result<Option<String>> {
    let dialog = app.dialog().file().set_file_name(&file.name);
    let Some(to) = aside(move || dialog.blocking_save_file()).await?.and_then(|p| p.into_path().ok()) else { return Ok(None) };
    let data = load(client, file, whole).await?;
    let path = to.clone();
    let saved = aside(move || crate::fsutil::write_atomically(&path, &data).map(|()| mark(&path))).await?;
    saved.map_err(|e| UiError::io("chat.file.save.failed", e))?;
    Ok(Some(to.display().to_string()))
}

async fn of_message(client: &Client, uuid: &str, id: &str, index: usize) -> Result<FileRef> {
    let uuid = rules::uuid(uuid).ok_or_else(|| plain("common.failed"))?;
    client.chats.file(&uuid, id, index).await
}

// ---- commands

/// Asks for files to send.
#[tauri::command]
pub async fn social_files_pick(app: AppHandle, state: State<'_, AppState>, me: String) -> Result<Vec<Chosen>> {
    let client = state.social.of(&me)?;
    let dialog = app.dialog().file();
    let picked = aside(move || dialog.blocking_pick_files()).await?.unwrap_or_default();
    let mut out = Vec::new();
    for path in picked.into_iter().filter_map(|p| p.into_path().ok()).take(MAX_FILES) {
        out.push(from_disk(&client, path).await?);
    }
    Ok(out)
}

async fn from_disk(client: &Client, path: PathBuf) -> Result<Chosen> {
    let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    choose(client, name, Source::Disk(path)).await
}

/// Files the player dragged onto the chat.
#[tauri::command]
pub async fn social_files_add(state: State<'_, AppState>, me: String, paths: Vec<PathBuf>) -> Result<Vec<Chosen>> {
    let client = state.social.of(&me)?;
    let mut out = Vec::new();
    for path in paths.into_iter().take(MAX_FILES) {
        out.push(from_disk(&client, path).await?);
    }
    Ok(out)
}

/// A picture from the clipboard; `data` in Base64.
#[tauri::command]
pub async fn social_files_paste(state: State<'_, AppState>, me: String, name: String, data: String) -> Result<Chosen> {
    let client = state.social.of(&me)?;
    if data.len() > MAX_FILE.div_ceil(3) * 4 {
        return Err(UiError { key: "chat.file.too_large".into(), args: vec![(client.file_max() >> 20).to_string()] }.into());
    }
    let data = B64.decode(data).map_err(|_| plain("chat.file.unreadable"))?;
    choose(&client, name, Source::Memory(Arc::new(data))).await
}

#[tauri::command]
pub fn social_files_leave(state: State<'_, AppState>, me: String, tokens: Vec<u32>) {
    if let Ok(client) = state.social.of(&me) {
        client.files.leave(&tokens);
    }
}

#[tauri::command]
pub fn social_files_stop(state: State<'_, AppState>, me: String) {
    if let Ok(client) = state.social.of(&me) {
        client.files.stop();
    }
}

#[tauri::command]
#[allow(clippy::too_many_arguments)]
pub async fn social_files_send(
    state: State<'_, AppState>,
    me: String,
    uuid: String,
    tokens: Vec<u32>,
    text: String,
    quote: Option<String>,
    mentions: Vec<String>,
    link: Option<Link>,
) -> Result<()> {
    let client = state.social.of(&me)?;
    let uuid = rules::uuid(&uuid).ok_or_else(|| plain("common.failed"))?;
    send(&client, &uuid, &tokens, Words { text, quote, mentions, link }).await
}

/// A picture of a message as a `data:` address.
#[tauri::command]
pub async fn social_file_show(state: State<'_, AppState>, me: String, uuid: String, id: String, index: usize) -> Result<String> {
    let client = state.social.of(&me)?;
    let file = of_message(&client, &uuid, &id, index).await?;
    load(&client, file, picture).await
}

#[tauri::command]
pub async fn social_file_save(app: AppHandle, state: State<'_, AppState>, me: String, uuid: String, id: String, index: usize) -> Result<Option<String>> {
    let client = state.social.of(&me)?;
    let file = of_message(&client, &uuid, &id, index).await?;
    save(&app, &client, file).await
}

/// A file somebody reported, for the moderation. It is not kept on this computer unless `save` asks for it.
async fn of_report(app: &AppHandle, client: &Client, report: i64, id: &str) -> Result<(FileRef, Vec<u8>)> {
    let file = lock(&client.files.shelf).reported.get(&(report, id.to_string())).cloned().ok_or_else(|| plain("social.server.file.gone"))?;
    let opened = super::moderation::open_file(app, client, report, id).await?;
    let data = fetch(client, &file, &opened).await?;
    Ok((file, data))
}

#[tauri::command]
pub async fn social_report_file_show(app: AppHandle, state: State<'_, AppState>, me: String, report: i64, id: String) -> Result<String> {
    let client = state.social.of(&me)?;
    let (file, data) = of_report(&app, &client, report, &id).await?;
    aside(move || picture(&file, &data)).await?.map_err(|_| plain("chat.file.wrong"))
}

#[tauri::command]
pub async fn social_report_file_save(app: AppHandle, state: State<'_, AppState>, me: String, report: i64, id: String) -> Result<Option<String>> {
    let client = state.social.of(&me)?;
    let (file, data) = of_report(&app, &client, report, &id).await?;
    let dialog = app.dialog().file().set_file_name(&file.name);
    let Some(to) = aside(move || dialog.blocking_save_file()).await?.and_then(|p| p.into_path().ok()) else { return Ok(None) };
    let path = to.clone();
    let saved = aside(move || {
        let data = whole(&file, &data).map_err(|_| plain("chat.file.wrong"))?;
        crate::fsutil::write_atomically(&path, &data).map_err(|e| Failure::from(UiError::io("chat.file.save.failed", e)))?;
        mark(&path);
        Ok::<_, Failure>(())
    });
    saved.await??;
    Ok(Some(to.display().to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_cache_keeps_the_newest() {
        let dir = tempfile::tempdir().unwrap();
        let old = std::time::SystemTime::now() - Duration::from_secs(100);
        for (i, name) in ["a", "b", "c"].into_iter().enumerate() {
            keep(&dir.path().join("x").join(name), &[1; 100], 1000);
            let file = std::fs::File::options().write(true).open(dir.path().join("x").join(name)).unwrap();
            file.set_modified(old + Duration::from_secs(i as u64)).unwrap();
        }
        keep(&dir.path().join("x").join("d"), &[1; 100], 250);
        let mut left: Vec<_> = std::fs::read_dir(dir.path().join("x")).unwrap().map(|e| e.unwrap().file_name().into_string().unwrap()).collect();
        left.sort();
        assert_eq!(left, ["c", "d"]);
    }

    #[test]
    fn the_files_are_at_the_same_server() {
        assert_eq!(Files::new("wss://lumora.jardateien.de/", None).address("ab"), "https://lumora.jardateien.de/api/v1/social/files/ab");
        assert_eq!(Files::new("ws://127.0.0.1:1/", None).address("ab"), "http://127.0.0.1:1/api/v1/social/files/ab");
    }

    #[test]
    fn a_saved_file_says_where_it_is_from() {
        let dir = tempfile::tempdir().unwrap();
        let file = dir.path().join("setup.exe");
        std::fs::write(&file, "x").unwrap();
        mark(&file);
        assert_eq!(std::fs::read(&file).unwrap(), b"x");
        #[cfg(windows)]
        assert!(std::fs::read_to_string(format!("{}:Zone.Identifier", file.display())).unwrap().contains("ZoneId=3"));
    }
}
