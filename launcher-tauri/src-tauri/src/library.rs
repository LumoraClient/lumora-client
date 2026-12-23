//! Bibliothek page (stage 5), ported from the Java launcher's `LibraryPage`, `InstanceLibrary`, `ServerPing`,
//! `WorldBackup` and `BenchmarkHistory`: play time, F9 benchmark runs, worlds (with backup), the server list with a
//! live status, screenshots and resource packs of one instance. Only the world backup writes anything.

use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;
use std::time::Duration;

use base64::Engine;
use regex::Regex;
use serde::Serialize;
use tauri::State;
use tokio::io::{AsyncReadExt, AsyncWriteExt};

use crate::game::error::GameError;
use crate::game::stats;
use crate::i18n::t;
use crate::{AppState, UiError};

type CmdResult<T> = Result<T, UiError>;

const PING_TIMEOUT: Duration = Duration::from_secs(3);
const MAX_RESPONSE: usize = 1024 * 1024;
const DEFAULT_PORT: u16 = 25565;
const MAX_RUNS: usize = 50;

// ------------------------------------------------------------------------------------------------ server ping

/// Status of a Minecraft Java server (the public "Server List Ping" the multiplayer menu sends).
#[derive(Serialize, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Status {
    pub motd: String,
    /// -1 when the server does not say
    pub online: i64,
    pub max: i64,
    pub version: String,
    pub ping_ms: u64,
    /// The server's favicon as a PNG data URL.
    pub favicon: Option<String>,
}

/// "host", "host:port" or "[v6]:port"; port None when not given.
pub fn parse_address(address: &str) -> (String, Option<u16>) {
    let a = address.trim();
    let port = |s: &str| s.parse::<u16>().ok().filter(|p| *p > 0);
    if let Some(rest) = a.strip_prefix('[') {
        if let Some(end) = rest.find(']') {
            let host = rest[..end].to_string();
            return (host, rest[end + 1..].strip_prefix(':').and_then(port));
        }
        return (a.to_string(), None);
    }
    match a.split_once(':') {
        Some((h, p)) if !h.is_empty() && !p.contains(':') => (h.to_string(), port(p)),
        _ => (a.to_string(), None),
    }
}

/// The SRV record `_minecraft._tcp.<host>` (Windows resolver), as the game uses it when no port is given.
#[cfg(windows)]
fn srv(host: &str) -> Option<(String, u16)> {
    use windows::core::PCSTR;
    use windows::Win32::NetworkManagement::Dns::{DnsFree, DnsFreeRecordList, DnsQuery_A, DNS_QUERY_STANDARD, DNS_RECORDA, DNS_TYPE_SRV};
    if !host.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-') {
        return None;
    }
    let name = std::ffi::CString::new(format!("_minecraft._tcp.{host}")).ok()?;
    let mut records: *mut DNS_RECORDA = std::ptr::null_mut();
    // SAFETY: name is a valid NUL-terminated string; the record list is freed with DnsFree below
    let status = unsafe { DnsQuery_A(PCSTR(name.as_ptr().cast()), DNS_TYPE_SRV, DNS_QUERY_STANDARD, None, &mut records, None) };
    if status.0 != 0 || records.is_null() {
        return None;
    }
    let mut out = None;
    let mut r = records;
    while !r.is_null() {
        // SAFETY: r points into the list DnsQuery_A returned; SRV data is valid for records of type SRV
        let rec = unsafe { &*r };
        if rec.wType == DNS_TYPE_SRV.0 {
            let srv = unsafe { rec.Data.SRV };
            if !srv.pNameTarget.is_null() {
                // SAFETY: pNameTarget is a NUL-terminated ANSI string inside the list
                let target = unsafe { srv.pNameTarget.to_string() }.ok();
                if let Some(t) = target.filter(|t| !t.is_empty()) {
                    out = Some((t.trim_end_matches('.').to_string(), srv.wPort));
                    break;
                }
            }
        }
        r = rec.pNext;
    }
    // SAFETY: records came from DnsQuery_A and is freed once
    unsafe { DnsFree(Some(records as *const std::ffi::c_void), DnsFreeRecordList) };
    out
}

/// The same with the system resolver of macOS (dns_sd.h, part of libSystem).
#[cfg(target_os = "macos")]
fn srv(host: &str) -> Option<(String, u16)> {
    use std::ffi::{c_char, c_int, c_void};
    use std::time::Instant;
    type Reply = extern "C" fn(*mut c_void, u32, u32, i32, *const c_char, u16, u16, u16, *const c_void, u32, *mut c_void);
    extern "C" {
        fn DNSServiceQueryRecord(service: *mut *mut c_void, flags: u32, interface: u32, name: *const c_char, rrtype: u16, class: u16, reply: Reply, context: *mut c_void) -> i32;
        fn DNSServiceRefSockFD(service: *mut c_void) -> c_int;
        fn DNSServiceProcessResult(service: *mut c_void) -> i32;
        fn DNSServiceRefDeallocate(service: *mut c_void);
    }
    /// Also report that there is no such record, instead of waiting for one.
    const RETURN_INTERMEDIATES: u32 = 0x1000;
    const TYPE_SRV: u16 = 33;
    const CLASS_IN: u16 = 1;
    #[derive(Default)]
    struct Answer {
        done: bool,
        found: Option<(String, u16)>,
    }
    extern "C" fn reply(_: *mut c_void, _: u32, _: u32, error: i32, _: *const c_char, rrtype: u16, _: u16, len: u16, data: *const c_void, _: u32, context: *mut c_void) {
        // SAFETY: context is the Answer below; it is only used inside DNSServiceProcessResult, on the same thread
        let answer = unsafe { &mut *context.cast::<Answer>() };
        if error != 0 {
            answer.done = true;
        } else if rrtype == TYPE_SRV && !data.is_null() && answer.found.is_none() {
            // SAFETY: data has len bytes for the duration of the callback
            answer.found = srv_record(unsafe { std::slice::from_raw_parts(data.cast::<u8>(), len.into()) });
            answer.done = true;
        }
    }

    if !host.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-') {
        return None;
    }
    let name = std::ffi::CString::new(format!("_minecraft._tcp.{}.", host.trim_end_matches('.'))).ok()?;
    let mut answer = Answer::default();
    let context = (&raw mut answer).cast::<c_void>();
    let mut service = std::ptr::null_mut();
    // SAFETY: name and answer outlive the query, which DNSServiceRefDeallocate ends below
    if unsafe { DNSServiceQueryRecord(&mut service, RETURN_INTERMEDIATES, 0, name.as_ptr(), TYPE_SRV, CLASS_IN, reply, context) } != 0 {
        return None;
    }
    // a little less than ping() waits for this
    let end = Instant::now() + Duration::from_millis(1900);
    loop {
        // SAFETY: context points to answer, and no callback runs outside DNSServiceProcessResult
        if unsafe { (*context.cast::<Answer>()).done } {
            break;
        }
        let left = end.saturating_duration_since(Instant::now()).as_millis() as c_int;
        // SAFETY: service is valid until it is deallocated below; poll gets one valid entry
        let mut fd = libc::pollfd { fd: unsafe { DNSServiceRefSockFD(service) }, events: libc::POLLIN, revents: 0 };
        if left == 0 || unsafe { libc::poll(&mut fd, 1, left) } <= 0 || unsafe { DNSServiceProcessResult(service) } != 0 {
            break;
        }
    }
    // SAFETY: made by DNSServiceQueryRecord and freed once
    unsafe { DNSServiceRefDeallocate(service) };
    answer.found
}

#[cfg(not(any(windows, target_os = "macos")))]
fn srv(_host: &str) -> Option<(String, u16)> {
    None
}

/// Target and port of an SRV record: priority, weight, port (16 bits each), then the name as length-prefixed labels.
#[cfg(any(target_os = "macos", test))]
fn srv_record(data: &[u8]) -> Option<(String, u16)> {
    let port = u16::from_be_bytes([*data.get(4)?, *data.get(5)?]);
    let (mut labels, mut rest) = (Vec::new(), data.get(6..)?);
    loop {
        let (&len, tail) = rest.split_first()?;
        if len == 0 {
            break;
        }
        // 64 and up would be a compressed name, which the system has already resolved
        let label = tail.get(..len.into()).filter(|_| len < 64)?;
        if !label.iter().all(|b| b.is_ascii_alphanumeric() || b"-_".contains(b)) {
            return None;
        }
        labels.push(std::str::from_utf8(label).ok()?);
        rest = &tail[len.into()..];
    }
    // the root as target means "no such service"
    (!labels.is_empty() && port > 0).then(|| (labels.join("."), port))
}

fn var_int(out: &mut Vec<u8>, value: i32) {
    let mut v = value as u32;
    loop {
        if v & !0x7F == 0 {
            out.push(v as u8);
            return;
        }
        out.push((v as u8 & 0x7F) | 0x80);
        v >>= 7;
    }
}

async fn read_var_int<R: AsyncReadExt + Unpin>(r: &mut R) -> std::io::Result<i32> {
    let mut value: u32 = 0;
    for i in 0..5 {
        let b = r.read_u8().await?;
        value |= ((b & 0x7F) as u32) << (7 * i);
        if b & 0x80 == 0 {
            return Ok(value as i32);
        }
    }
    Err(std::io::Error::other("VarInt too long"))
}

fn slice_var_int(data: &[u8], pos: &mut usize) -> Option<i32> {
    let mut value: u32 = 0;
    for i in 0..5 {
        let b = *data.get(*pos)?;
        *pos += 1;
        value |= ((b & 0x7F) as u32) << (7 * i);
        if b & 0x80 == 0 {
            return Some(value as i32);
        }
    }
    None
}

/// Queries a server's status (handshake with protocol -1, status request); at most 3 s per step, 1 MB answer.
pub(crate) async fn ping(address: &str) -> Result<Status, String> {
    let (host, port) = parse_address(address);
    if host.is_empty() {
        return Err("invalid address".into());
    }
    let (connect_host, port) = match port {
        Some(p) => (host.clone(), p),
        None => {
            let h = host.clone();
            match tokio::time::timeout(Duration::from_secs(2), tokio::task::spawn_blocking(move || srv(&h))).await {
                Ok(Ok(Some((target, p)))) => (target, p),
                _ => (host.clone(), DEFAULT_PORT),
            }
        }
    };
    let step = |e: std::io::Error| e.to_string();
    let start = std::time::Instant::now();
    let mut s = tokio::time::timeout(PING_TIMEOUT, tokio::net::TcpStream::connect((connect_host.as_str(), port)))
        .await
        .map_err(|_| "timeout".to_string())?
        .map_err(step)?;
    let mut hs = Vec::new();
    var_int(&mut hs, 0x00);
    var_int(&mut hs, -1); // protocol version: -1 = "just asking for the status"
    var_int(&mut hs, host.len() as i32);
    hs.extend_from_slice(host.as_bytes());
    hs.extend_from_slice(&port.to_be_bytes());
    var_int(&mut hs, 1); // next state: status
    let mut packet = Vec::new();
    var_int(&mut packet, hs.len() as i32);
    packet.extend_from_slice(&hs);
    packet.extend_from_slice(&[0x01, 0x00]); // status request
    let read = async {
        s.write_all(&packet).await?;
        let length = read_var_int(&mut s).await?;
        if length <= 0 || length as usize > MAX_RESPONSE {
            return Err(std::io::Error::other(format!("invalid status response length {length}")));
        }
        let mut body = vec![0u8; length as usize];
        s.read_exact(&mut body).await?;
        Ok(body)
    };
    let body = tokio::time::timeout(PING_TIMEOUT, read).await.map_err(|_| "timeout".to_string())?.map_err(step)?;
    let ping_ms = start.elapsed().as_millis() as u64;
    let mut pos = 0;
    if slice_var_int(&body, &mut pos) != Some(0) {
        return Err("unexpected packet".into());
    }
    let len = slice_var_int(&body, &mut pos).filter(|l| *l >= 0).ok_or("invalid status string")? as usize;
    let json = body.get(pos..pos + len).ok_or("invalid status string")?;
    parse_status(&String::from_utf8_lossy(json), ping_ms)
}

/// Flattens a chat component (string, {"text":..,"extra":[..]} or array) to plain text.
fn chat_text(v: &serde_json::Value) -> String {
    match v {
        serde_json::Value::String(s) => s.clone(),
        serde_json::Value::Array(a) => a.iter().map(chat_text).collect(),
        serde_json::Value::Object(o) => o.get("text").map(chat_text).unwrap_or_default() + &o.get("extra").map(chat_text).unwrap_or_default(),
        _ => String::new(),
    }
}

/// Removes legacy colour codes (§x).
fn strip_formatting(s: &str) -> String {
    static CODE: LazyLock<Regex> = LazyLock::new(|| Regex::new("§.").expect("valid regex"));
    CODE.replace_all(s, "").into_owned()
}

fn parse_status(json: &str, ping_ms: u64) -> Result<Status, String> {
    let o: serde_json::Value = serde_json::from_str(json).map_err(|e| format!("invalid status JSON: {e}"))?;
    let players = o.get("players");
    let favicon = o
        .get("favicon")
        .and_then(|f| f.as_str())
        .and_then(|f| f.strip_prefix("data:image/png;base64,"))
        .and_then(|b| base64::engine::general_purpose::STANDARD.decode(b.replace(['\n', '\r'], "")).ok())
        .and_then(|png| crate::content::installed::png_url(&png));
    Ok(Status {
        motd: strip_formatting(&o.get("description").map(chat_text).unwrap_or_default()).trim().to_string(),
        online: players.and_then(|p| p.get("online")).and_then(|v| v.as_i64()).unwrap_or(-1),
        max: players.and_then(|p| p.get("max")).and_then(|v| v.as_i64()).unwrap_or(-1),
        version: o.get("version").and_then(|v| v.get("name")).and_then(|v| v.as_str()).map(strip_formatting).unwrap_or_else(|| "?".into()),
        ping_ms,
        favicon,
    })
}

// ------------------------------------------------------------------------------------------------ instance content

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Run {
    time: i64,
    avg_fps: f64,
    one_percent_low_fps: f64,
    p99_ms: f64,
    frames: i64,
    seconds: f64,
    renderer: Option<String>,
}

/// F9 benchmark results (`diagnostics/benchmark-<instance>-<epoch ms>.json`, written by the client), oldest first.
pub(crate) fn benchmarks(diagnostics: &Path, instance: &str) -> Vec<Run> {
    // the client writes "custom:<id>" as "custom-<id>" (characters Windows does not allow become "-")
    let instance: String = instance.chars().map(|c| if c.is_ascii_alphanumeric() || "._-".contains(c) { c } else { '-' }).collect();
    static FILE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^benchmark-(.+)-(\d{10,15})\.json$").expect("valid regex"));
    let Ok(dir) = std::fs::read_dir(diagnostics) else { return Vec::new() };
    let mut out: Vec<Run> = dir
        .flatten()
        .filter_map(|e| {
            let name = e.file_name().to_string_lossy().into_owned();
            let c = FILE.captures(&name)?;
            if c[1] != *instance || e.metadata().ok()?.len() > 2 * 1024 * 1024 {
                return None;
            }
            let o: serde_json::Value = serde_json::from_slice(&std::fs::read(e.path()).ok()?).ok()?;
            let b = o.get("benchmark")?;
            let f = |k: &str| b.get(k).and_then(|v| v.as_f64());
            Some(Run {
                time: c[2].parse().ok()?,
                avg_fps: f("avgFps")?,
                one_percent_low_fps: f("onePercentLowFps")?,
                p99_ms: f("p99Ms")?,
                frames: b.get("frames")?.as_i64()?,
                seconds: f("seconds")?,
                renderer: o.pointer("/renderer/gpuDevice/renderer").and_then(|v| v.as_str()).map(str::to_string),
            })
        })
        .collect();
    out.sort_by_key(|r| r.time);
    let extra = out.len().saturating_sub(MAX_RUNS);
    out.drain(..extra);
    out
}

fn modified_ms(p: &Path) -> i64 {
    std::fs::metadata(p).and_then(|m| m.modified()).ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_millis() as i64).unwrap_or(0)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Screenshot {
    file: String,
    taken: i64,
    size: u64,
}

fn screenshots(game_dir: &Path) -> Vec<Screenshot> {
    let Ok(dir) = std::fs::read_dir(game_dir.join("screenshots")) else { return Vec::new() };
    let mut out: Vec<Screenshot> = dir
        .flatten()
        .filter_map(|e| {
            let name = e.file_name().to_string_lossy().into_owned();
            let lower = name.to_lowercase();
            let meta = e.metadata().ok()?;
            (meta.is_file() && (lower.ends_with(".png") || lower.ends_with(".jpg"))).then(|| Screenshot { taken: modified_ms(&e.path()), size: meta.len(), file: name })
        })
        .collect();
    out.sort_by_key(|s| std::cmp::Reverse(s.taken));
    out
}

#[derive(Serialize)]
pub struct ResourcePack {
    name: String,
    folder: bool,
}

fn resource_packs(game_dir: &Path) -> Vec<ResourcePack> {
    let Ok(dir) = std::fs::read_dir(game_dir.join("resourcepacks")) else { return Vec::new() };
    let mut out: Vec<ResourcePack> = dir
        .flatten()
        .filter_map(|e| {
            let name = e.file_name().to_string_lossy().into_owned();
            let p = e.path();
            if p.is_dir() && p.join("pack.mcmeta").is_file() {
                Some(ResourcePack { name, folder: true })
            } else if p.is_file() && name.to_lowercase().ends_with(".zip") {
                Some(ResourcePack { name: name[..name.len() - 4].to_string(), folder: false })
            } else {
                None
            }
        })
        .collect();
    out.sort_by_key(|r| r.name.to_lowercase());
    out
}

#[derive(Serialize)]
pub struct Server {
    name: String,
    address: String,
    icon: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LibraryData {
    play_seconds: u64,
    launches: u64,
    last_played: u64,
    benchmarks: Vec<Run>,
    worlds: Vec<crate::nbt::World>,
    servers: Vec<Server>,
    screenshots: Vec<Screenshot>,
    packs: Vec<ResourcePack>,
}

fn game_dir(state: &AppState, instance: &str) -> Result<PathBuf, UiError> {
    Ok(state.game.instance_game_dir(instance)?)
}

pub(crate) async fn blocking<T: Send + 'static>(f: impl FnOnce() -> Result<T, UiError> + Send + 'static) -> Result<T, UiError> {
    tokio::task::spawn_blocking(f).await.map_err(|e| UiError::from(GameError::plain(e.to_string())))?
}

#[tauri::command]
pub async fn library_data(state: State<'_, AppState>, instance: String) -> CmdResult<LibraryData> {
    let dir = game_dir(&state, &instance)?;
    let paths = state.game.config().1;
    let entry = stats::all(&paths.play_stats()).get(&instance).copied().unwrap_or_default();
    let diagnostics = paths.root().join("diagnostics");
    blocking(move || {
        Ok(LibraryData {
            play_seconds: entry.seconds,
            launches: entry.launches,
            last_played: entry.last_played,
            benchmarks: benchmarks(&diagnostics, &instance),
            worlds: crate::nbt::worlds(&dir),
            servers: crate::nbt::servers(&dir)
                .into_iter()
                .map(|s| {
                    let icon = s
                        .icon_png_base64
                        .filter(|i| i.len() <= 200_000)
                        .and_then(|i| base64::engine::general_purpose::STANDARD.decode(i.replace("data:image/png;base64,", "").trim()).ok())
                        .and_then(|png| crate::content::installed::png_url(&png));
                    Server { name: s.name, address: s.address, icon }
                })
                .collect(),
            screenshots: screenshots(&dir),
            packs: resource_packs(&dir),
        })
    })
    .await
}

#[derive(Serialize)]
pub struct Recent {
    /// The newest screenshot as a small picture.
    image: Option<String>,
    world: Option<RecentWorld>,
}

#[derive(Serialize)]
pub struct RecentWorld {
    folder: String,
    name: String,
}

/// The world played in the session that began at `started` (epoch ms): saved after its start.
fn recent_world(worlds: Vec<crate::nbt::World>, started: u64) -> Option<RecentWorld> {
    let from = started.saturating_sub(60_000) as i64;
    let w = worlds.into_iter().filter(|w| w.last_played.is_some_and(|t| t >= from)).max_by_key(|w| w.last_played)?;
    Some(RecentWorld { folder: w.folder, name: w.name })
}

/// Start page, "Zuletzt gespielt": a picture of the instance and the world of its last session.
#[tauri::command]
pub async fn library_recent(state: State<'_, AppState>, instance: String) -> CmdResult<Recent> {
    let dir = game_dir(&state, &instance)?;
    let started = stats::all(&state.game.config().1.play_stats()).get(&instance).map_or(0, |e| e.last_played);
    blocking(move || {
        let image = screenshots(&dir).iter().take(3).find_map(|s| thumbnail(&dir.join("screenshots").join(&s.file), 520, 292));
        let world = if started > 0 { recent_world(crate::nbt::worlds(&dir), started) } else { None };
        Ok(Recent { image, world })
    })
    .await
}

/// Whether the Minecraft version of the instance is already on disk (start page, "Downloads").
#[tauri::command]
pub fn library_installed(state: State<'_, AppState>, instance: String) -> bool {
    let Some(i) = state.game.instance_list().into_iter().find(|i| i.key == instance) else { return false };
    let mc = &i.minecraft_version;
    state.game.config().1.versions().join(mc).join(format!("{mc}.jar")).is_file()
}

/// Live status of a server of the list (the address comes from the player's own servers.dat or server list).
#[tauri::command]
pub async fn server_ping(address: String) -> Result<Status, String> {
    if address.len() > 260 {
        return Err("invalid address".into());
    }
    ping(&address).await
}

/// A file name directly inside a folder of the game directory (no path parts).
fn inside(dir: &Path, name: &str) -> Result<PathBuf, UiError> {
    if name.is_empty() || name.contains(['/', '\\', ':']) || name == "." || name == ".." {
        return Err(GameError::plain(format!("invalid name: {name}")).into());
    }
    Ok(dir.join(name))
}

/// Box-filtered thumbnail (at most `w`×`h`) of a PNG screenshot as a PNG data URL; None for other formats.
fn thumbnail(file: &Path, w: u32, h: u32) -> Option<String> {
    let decoder = png::Decoder::new(std::io::BufReader::new(std::fs::File::open(file).ok()?));
    let mut reader = decoder.read_info().ok()?;
    let mut buf = vec![0; reader.output_buffer_size()?];
    let info = reader.next_frame(&mut buf).ok()?;
    if info.bit_depth != png::BitDepth::Eight {
        return None;
    }
    let channels = match info.color_type {
        png::ColorType::Rgb => 3,
        png::ColorType::Rgba => 4,
        _ => return None,
    };
    let (sw, sh) = (info.width as usize, info.height as usize);
    let scale = (sw as f64 / w as f64).max(sh as f64 / h as f64).max(1.0);
    let (tw, th) = (((sw as f64 / scale) as usize).max(1), ((sh as f64 / scale) as usize).max(1));
    let mut out = vec![0u8; tw * th * 3];
    for ty in 0..th {
        let (y0, y1) = (ty * sh / th, ((ty + 1) * sh / th).max(ty * sh / th + 1));
        for tx in 0..tw {
            let (x0, x1) = (tx * sw / tw, ((tx + 1) * sw / tw).max(tx * sw / tw + 1));
            let mut sum = [0u64; 3];
            // sample every other pixel of the box: enough for a small thumbnail
            let (mut n, step) = (0u64, if x1 - x0 > 4 { 2 } else { 1 });
            for y in (y0..y1).step_by(step) {
                let row = &buf[y * info.line_size..];
                for x in (x0..x1).step_by(step) {
                    let p = &row[x * channels..x * channels + 3];
                    sum[0] += p[0] as u64;
                    sum[1] += p[1] as u64;
                    sum[2] += p[2] as u64;
                    n += 1;
                }
            }
            let o = (ty * tw + tx) * 3;
            for c in 0..3 {
                out[o + c] = (sum[c] / n.max(1)) as u8;
            }
        }
    }
    let mut png_out = Vec::new();
    {
        let mut enc = png::Encoder::new(&mut png_out, tw as u32, th as u32);
        enc.set_color(png::ColorType::Rgb);
        enc.set_depth(png::BitDepth::Eight);
        let mut writer = enc.write_header().ok()?;
        writer.write_image_data(&out).ok()?;
    }
    Some(format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(&png_out)))
}

#[tauri::command]
pub async fn library_thumbnail(state: State<'_, AppState>, instance: String, file: String) -> CmdResult<Option<String>> {
    let path = inside(&game_dir(&state, &instance)?.join("screenshots"), &file)?;
    blocking(move || Ok(thumbnail(&path, 440, 248))).await
}

/// Opens a folder of the instance (`saves`, `screenshots`, `resourcepacks`), a world folder or a screenshot.
#[tauri::command]
pub fn library_open(state: State<'_, AppState>, instance: String, which: String, name: Option<String>) -> CmdResult<()> {
    let dir = game_dir(&state, &instance)?;
    let path = match (which.as_str(), name) {
        ("saves" | "screenshots" | "resourcepacks", None) => {
            let p = dir.join(&which);
            std::fs::create_dir_all(&p).map_err(|e| UiError::from(GameError::from(e)))?;
            p
        }
        ("world", Some(n)) => inside(&dir.join("saves"), &n)?,
        ("screenshot", Some(n)) => inside(&dir.join("screenshots"), &n)?,
        _ => return Err(GameError::plain(format!("invalid target: {which}")).into()),
    };
    tauri_plugin_opener::open_path(&path, None::<&str>).map_err(|e| UiError { key: "library.screenshot.open_failed".into(), args: vec![e.to_string()] })
}

#[derive(Serialize)]
pub struct BackupDone {
    file: String,
    size: u64,
    dir: String,
}

/// Copies a world into `<game dir>/backups/<world>_<time>.zip` (session.lock skipped; written as .part first).
fn backup_world(world: &Path, backups: &Path) -> std::io::Result<PathBuf> {
    if !world.join("level.dat").is_file() {
        let name = world.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        return Err(std::io::Error::other(t("library.backup.not_world", &[&name])));
    }
    std::fs::create_dir_all(backups)?;
    let folder = world.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    let safe: String = folder.chars().map(|c| if c.is_alphanumeric() || "_.- ".contains(c) { c } else { '_' }).collect();
    let stamp = crate::crash::local_file_stamp().replace('.', "-");
    let target = backups.join(format!("{safe}_{stamp}.zip"));
    let tmp = backups.join(format!("{safe}_{stamp}.zip.part"));
    let result = (|| {
        let mut zip = zip::ZipWriter::new(std::fs::File::create(&tmp)?);
        let opts = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated).large_file(true);
        let mut stack = vec![world.to_path_buf()];
        let mut buf = Vec::new();
        while let Some(dir) = stack.pop() {
            for e in std::fs::read_dir(&dir)?.flatten() {
                let p = e.path();
                let ft = e.file_type()?;
                if ft.is_dir() {
                    stack.push(p);
                } else if ft.is_file() && e.file_name() != "session.lock" {
                    let rel = p.strip_prefix(world).map_err(std::io::Error::other)?.to_string_lossy().replace('\\', "/");
                    zip.start_file(format!("{folder}/{rel}"), opts).map_err(std::io::Error::other)?;
                    buf.clear();
                    std::fs::File::open(&p)?.read_to_end(&mut buf)?;
                    zip.write_all(&buf)?;
                }
            }
        }
        zip.finish().map_err(std::io::Error::other)?;
        std::fs::rename(&tmp, &target)
    })();
    if let Err(e) = result {
        let _ = std::fs::remove_file(&tmp);
        return Err(e);
    }
    Ok(target)
}

#[tauri::command]
pub async fn library_backup_world(state: State<'_, AppState>, instance: String, world: String) -> CmdResult<BackupDone> {
    let dir = game_dir(&state, &instance)?;
    if state.game.game_running_in(&dir) {
        return Err(UiError { key: "library.backup.game_running".into(), args: vec![] });
    }
    let world_dir = inside(&dir.join("saves"), &world)?;
    let backups = dir.join("backups");
    blocking(move || {
        let zip = backup_world(&world_dir, &backups).map_err(|e| {
            log::warn!("World backup failed: {e}");
            UiError { key: "error.plain".into(), args: vec![e.to_string()] }
        })?;
        log::info!("World backup {}", zip.display());
        Ok(BackupDone {
            file: zip.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default(),
            size: std::fs::metadata(&zip).map(|m| m.len()).unwrap_or(0),
            dir: backups.display().to_string(),
        })
    })
    .await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn addresses_and_status() {
        assert_eq!(parse_address("play.example.net"), ("play.example.net".into(), None));
        assert_eq!(parse_address("mc.example.org:25570"), ("mc.example.org".into(), Some(25570)));
        assert_eq!(parse_address("[::1]:25566"), ("::1".into(), Some(25566)));
        let s = parse_status(
            r#"{"description":{"text":"§aHello ","extra":[{"text":"World"}]},"players":{"online":3,"max":20},"version":{"name":"§6Paper 1.21"}}"#,
            42,
        )
        .unwrap();
        assert_eq!((s.motd.as_str(), s.online, s.max, s.version.as_str(), s.ping_ms), ("Hello World", 3, 20, "Paper 1.21", 42));
        assert!(parse_status("nope", 1).is_err());
        let mut v = Vec::new();
        var_int(&mut v, 300);
        let mut pos = 0;
        assert_eq!(slice_var_int(&v, &mut pos), Some(300));
        v.clear();
        var_int(&mut v, -1);
        assert_eq!(v.len(), 5);
    }

    #[test]
    fn srv_records() {
        let data = b"\x00\x00\x00\x05\x63\xdd\x02mc\x07example\x03org\x00";
        assert_eq!(srv_record(data), Some(("mc.example.org".into(), 25565)));
        assert_eq!(srv_record(b"\x00\x00\x00\x00\x00\x01\x00"), None, "no such service");
        for len in 0..data.len() {
            assert_eq!(srv_record(&data[..len]), None, "cut after {len} bytes");
        }
        assert_eq!(srv_record(b"\x00\x00\x00\x05\x63\xdd\xc0\x0c\x00"), None, "compressed");
        assert_eq!(srv_record(b"\x00\x00\x00\x05\x63\xdd\x03a.b\x00"), None);
    }

    /// Links and runs the system resolver; needs no network, because .invalid never exists.
    #[cfg(any(windows, target_os = "macos"))]
    #[test]
    fn srv_without_a_record_ends_in_time() {
        let start = std::time::Instant::now();
        assert_eq!(srv("lumora.invalid"), None);
        assert_eq!(srv("bad host/name"), None);
        assert!(cfg!(windows) || start.elapsed() < Duration::from_secs(4), "{:?}", start.elapsed());
    }

    #[tokio::test]
    async fn pings_a_local_server() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let (mut s, _) = listener.accept().await.unwrap();
            let mut buf = [0u8; 256];
            let _ = s.read(&mut buf).await.unwrap();
            let json = br#"{"description":"Hi","players":{"online":1,"max":5},"version":{"name":"1.21"}}"#;
            let mut body = Vec::new();
            var_int(&mut body, 0);
            var_int(&mut body, json.len() as i32);
            body.extend_from_slice(json);
            let mut packet = Vec::new();
            var_int(&mut packet, body.len() as i32);
            packet.extend_from_slice(&body);
            s.write_all(&packet).await.unwrap();
        });
        let st = ping(&format!("127.0.0.1:{port}")).await.unwrap();
        assert_eq!((st.motd.as_str(), st.online, st.version.as_str()), ("Hi", 1, "1.21"));
    }

    #[test]
    fn recent_world_was_saved_in_the_last_session() {
        let w = |folder: &str, last_played| crate::nbt::World { folder: folder.into(), name: folder.into(), last_played, mode: "survival", hardcore: false, dir: Default::default(), icon: None };
        let worlds = || vec![w("old", Some(1_000_000)), w("none", None), w("a", Some(5_000_000)), w("b", Some(6_000_000))];
        assert_eq!(recent_world(worlds(), 5_050_000).unwrap().folder, "b");
        assert!(recent_world(worlds(), 7_000_000).is_none(), "no world saved since: multiplayer");
    }

    #[test]
    fn backs_up_a_world_and_reads_benchmarks() {
        let d = tempfile::tempdir().unwrap();
        let world = d.path().join("saves").join("My World");
        std::fs::create_dir_all(world.join("region")).unwrap();
        std::fs::write(world.join("level.dat"), b"x").unwrap();
        std::fs::write(world.join("session.lock"), b"x").unwrap();
        std::fs::write(world.join("region").join("r.0.0.mca"), b"data").unwrap();
        let zip = backup_world(&world, &d.path().join("backups")).unwrap();
        let mut a = zip::ZipArchive::new(std::fs::File::open(&zip).unwrap()).unwrap();
        let mut names: Vec<String> = a.file_names().flatten().map(|n| n.to_string()).collect();
        names.sort();
        assert_eq!(names, vec!["My World/level.dat", "My World/region/r.0.0.mca"]);
        assert!(a.by_name("My World/region/r.0.0.mca").is_ok());
        assert!(backup_world(&d.path().join("saves"), &d.path().join("backups")).is_err());

        let diag = d.path().join("diagnostics");
        std::fs::create_dir_all(&diag).unwrap();
        let run = r#"{"benchmark":{"avgFps":120.5,"onePercentLowFps":60,"p99Ms":20,"frames":2000,"seconds":20},"renderer":{"gpuDevice":{"renderer":"GPU"}}}"#;
        std::fs::write(diag.join("benchmark-custom-pack-1797700000000.json"), run).unwrap();
        std::fs::write(diag.join("benchmark-other-1797700000000.json"), run).unwrap();
        assert!(benchmarks(&diag, "lumora-1-21").is_empty());
        let runs = benchmarks(&diag, "custom:pack");
        assert_eq!(runs.len(), 1);
        assert_eq!(runs[0].renderer.as_deref(), Some("GPU"));
    }
}
