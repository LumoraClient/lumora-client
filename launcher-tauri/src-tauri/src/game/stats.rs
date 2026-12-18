//! Play time, number of starts and last start per instance (`config/playstats.json`), shared with the Java launcher's
//! `PlayStats`. Only real game sessions are counted; one session counts at most two days.

use std::collections::BTreeMap;
use std::path::Path;
use std::sync::Mutex;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::fsutil;

#[derive(Clone, Copy, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Entry {
    #[serde(default)]
    pub seconds: u64,
    #[serde(default)]
    pub launches: u64,
    /// Epoch milliseconds of the last start, 0 = never.
    #[serde(default)]
    pub last_played: u64,
}

/// One writer at a time (games of "multiple instances" may end together).
static LOCK: Mutex<()> = Mutex::new(());

fn read(file: &Path) -> Map<String, Value> {
    match std::fs::read_to_string(file).ok().and_then(|s| serde_json::from_str::<Value>(&s).ok()) {
        Some(Value::Object(m)) => m,
        _ => Map::new(),
    }
}

/// All entries by instance key.
pub fn all(file: &Path) -> BTreeMap<String, Entry> {
    let doc = read(file);
    doc.get("profiles")
        .and_then(Value::as_object)
        .map(|m| m.iter().filter_map(|(k, v)| Some((k.clone(), serde_json::from_value::<Entry>(v.clone()).ok()?))).collect())
        .unwrap_or_default()
}

pub fn now_millis() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

/// Adds one session of `instance` that began at `start` (epoch ms) and ends now.
pub fn record(file: &Path, instance: &str, start: u64) {
    let _guard = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let mut doc = read(file);
    let seconds = (now_millis().saturating_sub(start) / 1000).min(Duration::from_secs(2 * 86_400).as_secs());
    let profiles = doc.entry("profiles").or_insert_with(|| Value::Object(Map::new()));
    if !profiles.is_object() {
        *profiles = Value::Object(Map::new());
    }
    let map = profiles.as_object_mut().expect("object");
    let mut e: Entry = map.get(instance).and_then(|v| serde_json::from_value(v.clone()).ok()).unwrap_or_default();
    e.seconds += seconds;
    e.launches += 1;
    e.last_played = start;
    map.insert(instance.to_string(), serde_json::to_value(e).expect("plain struct"));
    match serde_json::to_string_pretty(&doc) {
        Ok(s) => {
            if let Err(err) = fsutil::write_atomically(file, s.as_bytes()) {
                log::warn!("Could not save play statistics: {err}");
            }
        }
        Err(err) => log::warn!("Could not save play statistics: {err}"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn records_and_keeps_other_entries() {
        let dir = tempfile::tempdir().unwrap();
        let f = dir.path().join("playstats.json");
        std::fs::write(&f, r#"{"profiles":{"lumora-26.1":{"seconds":60,"launches":2,"lastPlayed":5}}}"#).unwrap();
        record(&f, "custom:test", now_millis() - 90_000);
        let all = all(&f);
        assert_eq!(all["lumora-26.1"].launches, 2);
        assert_eq!(all["custom:test"].launches, 1);
        assert!(all["custom:test"].seconds >= 89);
    }
}
