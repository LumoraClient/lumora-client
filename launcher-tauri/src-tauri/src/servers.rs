//! Server page (stage 5), ported from the Java launcher's `ServerDirectory` and `ServerHistory`: the bundled list of
//! public servers plus the player's own (`customServers` in the settings), the player's own ratings and the player counts
//! this launcher measured itself (`<root>/servers/ratings.json` and `server-history.json`, same files as the Java
//! launcher). Nothing comes from a rating or statistics service.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex};

use regex::Regex;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use tauri::State;

use crate::game::error::GameError;
use crate::library::{blocking, ping, Status};
use crate::{fsutil, AppState, UiError};

const SERVERS_JSON: &str = include_str!("../../../launcher-core/src/main/resources/lumora/servers.json");
const MIN_GAP_SEC: i64 = 600;
const DAY: i64 = 24 * 3600;
const KEEP_SEC: i64 = 8 * DAY;
const BUCKETS: usize = 24;

type CmdResult<T> = Result<T, UiError>;
/// Per server (lower-case address): `[epoch seconds, players]`, oldest first.
type History = BTreeMap<String, Vec<(i64, i64)>>;
type Ratings = BTreeMap<String, u8>;

/// The files are read, changed and written by one command at a time (several servers answer at once).
static LOCK: Mutex<()> = Mutex::new(());

#[derive(Deserialize, Clone, Debug)]
struct Entry {
    name: String,
    address: String,
    #[serde(default)]
    modes: Vec<String>,
    #[serde(default)]
    languages: Vec<String>,
    #[serde(skip)]
    custom: bool,
}

#[derive(Serialize)]
pub struct Server {
    name: String,
    address: String,
    modes: Vec<String>,
    languages: Vec<String>,
    /// added by the player
    custom: bool,
    /// 1-5, 0 = not rated
    rating: u8,
    /// Average players per hour of the last 24 hours (oldest first), None without a measurement.
    day: Vec<Option<i64>>,
}

#[derive(Serialize)]
pub struct Measured {
    status: Status,
    day: Vec<Option<i64>>,
    /// Change in percent compared with a week ago; None while there is no measurement that old.
    week: Option<f64>,
}

/// host[:port] with a plausible host name; no spaces, no leading '-' (it becomes a Quick Play argument).
fn valid_address(a: &str) -> bool {
    static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[A-Za-z0-9][A-Za-z0-9.-]{0,252}(:[0-9]{1,5})?$").expect("valid regex"));
    RE.is_match(a)
}

fn bundled() -> Vec<Entry> {
    #[derive(Deserialize)]
    struct Doc {
        servers: Vec<Entry>,
    }
    serde_json::from_str::<Doc>(SERVERS_JSON).expect("servers.json shipped with the launcher is valid").servers
}

/// Bundled servers and the player's own.
fn all(custom: &[String]) -> Vec<Entry> {
    let mut out = bundled();
    for a in custom.iter().map(|a| a.trim()) {
        if valid_address(a) && !out.iter().any(|e| e.address.eq_ignore_ascii_case(a)) {
            out.push(Entry { name: a.into(), address: a.into(), modes: vec![], languages: vec![], custom: true });
        }
    }
    out
}

fn read<T: DeserializeOwned + Default>(file: &Path) -> T {
    let Ok(bytes) = std::fs::read(file) else { return T::default() };
    serde_json::from_slice(&bytes).unwrap_or_else(|e| {
        log::warn!("{} unreadable, starting empty: {e}", file.display());
        T::default()
    })
}

fn write<T: Serialize>(file: &Path, value: &T) -> CmdResult<()> {
    let json = serde_json::to_vec(value).map_err(|e| GameError::plain(e.to_string()))?;
    fsutil::write_atomically(file, &json).map_err(|e| UiError::from(GameError::from(e)))
}

fn dir(state: &AppState) -> PathBuf {
    state.game.config().1.root().join("servers")
}

fn now() -> i64 {
    (crate::game::stats::now_millis() / 1000) as i64
}

/// Adds a measurement unless the last one is younger than 10 minutes; false when nothing changed.
fn record(samples: &mut Vec<(i64, i64)>, online: i64, now: i64) -> bool {
    if samples.last().is_some_and(|s| now - s.0 < MIN_GAP_SEC) {
        return false;
    }
    samples.push((now, online.max(0)));
    samples.retain(|s| now - s.0 <= KEEP_SEC);
    true
}

/// Averages of the last 24 hours in 24 slots, oldest first.
fn sparkline(samples: &[(i64, i64)], now: i64) -> Vec<Option<i64>> {
    let mut slots = [(0i64, 0i64); BUCKETS];
    for (at, online) in samples {
        let age = now - at;
        if (0..DAY).contains(&age) {
            let s = &mut slots[BUCKETS - 1 - (age * BUCKETS as i64 / DAY) as usize];
            s.0 += online;
            s.1 += 1;
        }
    }
    slots.iter().map(|(sum, n)| (*n > 0).then(|| sum / n)).collect()
}

/// Current value against the average of the samples 6-8 days old.
fn week_change(samples: &[(i64, i64)], current: i64, now: i64) -> Option<f64> {
    let old: Vec<i64> = samples.iter().filter(|s| (6 * DAY..=8 * DAY).contains(&(now - s.0))).map(|s| s.1).collect();
    if old.is_empty() {
        return None;
    }
    let before = old.iter().sum::<i64>() as f64 / old.len() as f64;
    Some(match before {
        b if b > 0.0 => (current as f64 - b) / b * 100.0,
        _ if current > 0 => 100.0,
        _ => 0.0,
    })
}

fn servers(dir: &Path, custom: &[String], now: i64) -> Vec<Server> {
    let _guard = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let ratings: Ratings = read(&dir.join("ratings.json"));
    let history: History = read(&dir.join("server-history.json"));
    all(custom)
        .into_iter()
        .map(|e| {
            let key = e.address.to_lowercase();
            Server {
                rating: ratings.get(&key).copied().filter(|r| (1..=5).contains(r)).unwrap_or(0),
                day: sparkline(history.get(&key).map_or(&[], Vec::as_slice), now),
                name: e.name,
                address: e.address,
                modes: e.modes,
                languages: e.languages,
                custom: e.custom,
            }
        })
        .collect()
}

fn rate(dir: &Path, address: &str, stars: u8) -> CmdResult<()> {
    let _guard = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let file = dir.join("ratings.json");
    let mut ratings: Ratings = read(&file);
    match stars {
        0 => ratings.remove(&address.to_lowercase()),
        s => ratings.insert(address.to_lowercase(), s.min(5)),
    };
    write(&file, &ratings)
}

#[tauri::command]
pub async fn servers_list(state: State<'_, AppState>) -> CmdResult<Vec<Server>> {
    let (dir, custom) = (dir(&state), state.game.config().0.custom_servers());
    blocking(move || Ok(servers(&dir, &custom, now()))).await
}

/// Asks a server of the page for its live status and keeps the player count for the curve and the weekly trend.
#[tauri::command]
pub async fn servers_ping(state: State<'_, AppState>, address: String) -> CmdResult<Measured> {
    if !valid_address(&address) {
        return Err(UiError { key: "servers.add.invalid_text".into(), args: vec![address] });
    }
    let dir = dir(&state);
    let status = ping(&address).await.map_err(GameError::plain)?;
    blocking(move || {
        let _guard = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let file = dir.join("server-history.json");
        let mut history: History = read(&file);
        let samples = history.entry(address.to_lowercase()).or_default();
        let now = now();
        // -1: the server does not say how many are playing
        let changed = status.online >= 0 && record(samples, status.online, now);
        let week = if status.online >= 0 { week_change(samples, status.online, now) } else { None };
        let day = sparkline(samples, now);
        if changed {
            if let Err(e) = write(&file, &history) {
                log::warn!("Saving server history failed: {} {:?}", e.key, e.args);
            }
        }
        Ok(Measured { status, day, week })
    })
    .await
}

/// Own rating, 1-5 stars, 0 removes it.
#[tauri::command]
pub async fn servers_rate(state: State<'_, AppState>, address: String, stars: u8) -> CmdResult<()> {
    let dir = dir(&state);
    blocking(move || rate(&dir, &address, stars)).await
}

/// Adds an own server; the list as it is afterwards.
#[tauri::command]
pub async fn servers_add(state: State<'_, AppState>, address: String) -> CmdResult<Vec<Server>> {
    let address = address.trim().to_string();
    if !valid_address(&address) {
        return Err(UiError { key: "servers.add.invalid_text".into(), args: vec![address] });
    }
    let (mut config, _) = state.game.config();
    let mut custom = config.custom_servers();
    if !custom.iter().any(|a| a.eq_ignore_ascii_case(&address)) {
        custom.push(address);
        config.set("customServers", &custom);
        config.save().map_err(GameError::from)?;
    }
    servers_list(state).await
}

#[tauri::command]
pub async fn servers_remove(state: State<'_, AppState>, address: String) -> CmdResult<Vec<Server>> {
    let (mut config, _) = state.game.config();
    let mut custom = config.custom_servers();
    custom.retain(|a| !a.trim().eq_ignore_ascii_case(&address));
    config.set("customServers", &custom);
    config.save().map_err(GameError::from)?;
    servers_list(state).await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bundled_servers_are_valid_and_own_ones_are_added() {
        let b = bundled();
        assert!(b.len() >= 10 && b.iter().all(|e| valid_address(&e.address)));
        for bad in ["-quickPlayMultiplayer x", "-a.net", ".a.net", "a b", "", "a.net:123456", "a.net/x"] {
            assert!(!valid_address(bad), "{bad}");
        }
        assert!(valid_address("play.example.de:25566"));
        let own = ["play.example.de", "MC.HYPIXEL.NET", "bad address"].map(String::from);
        let all = all(&own);
        assert_eq!(all.len(), b.len() + 1);
        assert!(all.last().unwrap().custom);
    }

    #[test]
    fn ratings_are_saved_without_case() {
        let dir = tempfile::tempdir().unwrap();
        let rating = || servers(dir.path(), &[], 0).into_iter().find(|s| s.address == "mc.hypixel.net").unwrap().rating;
        rate(dir.path(), "MC.hypixel.net", 4).unwrap();
        assert_eq!(rating(), 4);
        rate(dir.path(), "mc.hypixel.net", 0).unwrap();
        assert_eq!(rating(), 0);
    }

    #[test]
    fn curve_and_week_trend_from_own_measurements() {
        let now = 1_000_000_000;
        let mut s = Vec::new();
        assert!(record(&mut s, 100, now - 7 * DAY));
        assert!(!record(&mut s, 120, now - 7 * DAY + 300), "less than 10 minutes later");
        assert!(record(&mut s, 200, now - 3600));
        assert!(record(&mut s, 300, now - 60));
        assert_eq!(week_change(&s, 200, now), Some(100.0));
        assert_eq!(week_change(&[], 5, now), None);
        let day = sparkline(&s, now);
        assert_eq!((day.len(), day[23], day[22], day[0]), (24, Some(300), Some(200), None));
        record(&mut s, 1, now + 2 * DAY);
        assert_eq!(s.len(), 3, "older than 8 days is dropped");
    }

    #[test]
    fn reads_the_java_launchers_history() {
        let h: History = serde_json::from_str(r#"{"a.net":[[1000,5],[1700,7]]}"#).unwrap();
        assert_eq!(h["a.net"], vec![(1000, 5), (1700, 7)]);
        assert_eq!(serde_json::to_string(&h).unwrap(), r#"{"a.net":[[1000,5],[1700,7]]}"#);
    }
}
