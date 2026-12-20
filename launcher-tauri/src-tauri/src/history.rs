//! Local connection history of this PC (`config/connections.json` of the data folder), port of the Java launcher's
//! `ConnectionHistory` with the same file: sign-ins, renewals, sign-outs and game starts per account, plus the servers
//! the game connected to. Holds names, UUIDs, versions and server addresses only, never tokens. Switched off with the
//! `connectionHistory` setting; a broken file is ignored and replaced on the next write.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex};

use regex::Regex;
use serde::{Deserialize, Serialize};

/// Kept events (oldest dropped first).
const MAX_EVENTS: usize = 400;
/// Kept servers (least recently used dropped first).
const MAX_SERVERS: usize = 200;
/// Renewals of the same account within this time update the last entry instead of adding one.
const MERGE_REFRESH_MS: i64 = 6 * 3600 * 1000;

pub const KINDS: &[&str] = &["SIGN_IN", "REFRESH", "SIGN_OUT", "REMOVED", "GAME_START"];

#[derive(Serialize, Deserialize, Clone, Default)]
#[serde(default)]
struct StoredEvent {
    time: i64,
    kind: String,
    uuid: String,
    username: String,
    detail: String,
}

#[derive(Serialize, Deserialize, Clone, Default)]
#[serde(default)]
struct StoredServer {
    first: i64,
    last: i64,
    visits: u32,
    username: String,
    version: String,
}

/// The file: events in order, servers in visiting order (most recent last), as Gson writes the Java document.
#[derive(Default)]
struct Document {
    events: Vec<StoredEvent>,
    servers: Vec<(String, StoredServer)>,
}

impl Document {
    fn read(file: &Path) -> Self {
        let Ok(text) = std::fs::read_to_string(file) else { return Self::default() };
        // the Java launcher writes servers as a JSON object (insertion order = visiting order)
        #[derive(Deserialize, Default)]
        #[serde(default)]
        struct Raw {
            events: Vec<Option<StoredEvent>>,
            servers: serde_json::Map<String, serde_json::Value>,
        }
        match serde_json::from_str::<Raw>(&text) {
            Ok(r) => {
                let mut servers: Vec<(String, StoredServer)> =
                    r.servers.into_iter().filter_map(|(k, v)| serde_json::from_value(v).ok().map(|s| (k, s))).collect();
                // visiting order (the map does not keep the file's order)
                servers.sort_by_key(|(_, s)| s.last);
                Self { events: r.events.into_iter().flatten().filter(|e| KINDS.contains(&e.kind.as_str())).collect(), servers }
            }
            Err(e) => {
                log::warn!("Ignoring unreadable {}: {e}", file.display());
                Self::default()
            }
        }
    }

    fn write(&self, file: &Path) {
        // written by hand so the servers object keeps the visiting order (the Java launcher drops the first key first)
        let result = (|| -> std::io::Result<()> {
            let mut out = String::from("{\n  \"events\": ");
            out.push_str(&serde_json::to_string(&self.events)?);
            out.push_str(",\n  \"servers\": {");
            for (i, (k, s)) in self.servers.iter().enumerate() {
                out.push_str(if i == 0 { "\n    " } else { ",\n    " });
                out.push_str(&serde_json::to_string(k)?);
                out.push_str(": ");
                out.push_str(&serde_json::to_string(s)?);
            }
            out.push_str(if self.servers.is_empty() { "}\n}\n" } else { "\n  }\n}\n" });
            std::fs::create_dir_all(file.parent().unwrap_or(file))?;
            crate::fsutil::write_atomically(file, out.as_bytes())
        })();
        if let Err(e) = result {
            log::warn!("Could not save the connection history: {e}");
        }
    }
}

/// One account event; `detail` is the instance for game starts, otherwise empty.
#[derive(Serialize, Clone)]
pub struct Event {
    pub time: i64,
    pub kind: String,
    pub uuid: String,
    pub username: String,
    pub detail: String,
}

#[derive(Serialize, Clone)]
pub struct Server {
    pub address: String,
    pub first: i64,
    pub last: i64,
    pub visits: u32,
    pub username: String,
    pub version: String,
}

/// Serialises all access to the file (game output and UI write it).
static LOCK: Mutex<()> = Mutex::new(());

pub struct History {
    file: PathBuf,
}

fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

impl History {
    pub fn new(data_root: &Path) -> Self {
        Self { file: data_root.join("config").join("connections.json") }
    }

    /// Records an account event (no-op without an account; the caller checks the setting).
    pub fn record(&self, kind: &str, uuid: &str, username: &str, detail: &str) {
        self.record_at(kind, uuid, username, detail, now_ms());
    }

    fn record_at(&self, kind: &str, uuid: &str, username: &str, detail: &str, now: i64) {
        if !KINDS.contains(&kind) || uuid.trim().is_empty() {
            return;
        }
        let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let mut doc = Document::read(&self.file);
        if kind == "REFRESH" {
            if let Some(last) = doc.events.last_mut() {
                if last.kind == "REFRESH" && last.uuid == uuid && now - last.time < MERGE_REFRESH_MS {
                    last.time = now;
                    doc.write(&self.file);
                    return;
                }
            }
        }
        doc.events.push(StoredEvent { time: now, kind: kind.into(), uuid: uuid.into(), username: username.into(), detail: detail.into() });
        let extra = doc.events.len().saturating_sub(MAX_EVENTS);
        doc.events.drain(..extra);
        doc.write(&self.file);
    }

    /// Records a server visit; the address is normalised (lower case, default port left out).
    pub fn record_server(&self, address: &str, username: &str, version: &str) {
        let Some(key) = normalise(address) else { return };
        let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let mut doc = Document::read(&self.file);
        let now = now_ms();
        let mut s = match doc.servers.iter().position(|(k, _)| *k == key) {
            Some(i) => doc.servers.remove(i).1,
            None => StoredServer { first: now, ..Default::default() },
        };
        s.last = now;
        s.visits += 1;
        s.username = username.into();
        s.version = version.into();
        // most recent last, so the oldest entry is the first one dropped
        doc.servers.push((key, s));
        let extra = doc.servers.len().saturating_sub(MAX_SERVERS);
        doc.servers.drain(..extra);
        doc.write(&self.file);
    }

    /// Account events, newest first.
    pub fn events(&self) -> Vec<Event> {
        let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let mut out: Vec<Event> = Document::read(&self.file)
            .events
            .into_iter()
            .map(|e| Event { time: e.time, kind: e.kind, uuid: e.uuid, username: e.username, detail: e.detail })
            .collect();
        out.sort_by_key(|e| std::cmp::Reverse(e.time));
        out
    }

    /// Servers, most recently visited first.
    pub fn servers(&self) -> Vec<Server> {
        let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let mut out: Vec<Server> = Document::read(&self.file)
            .servers
            .into_iter()
            .map(|(address, s)| Server { address, first: s.first, last: s.last, visits: s.visits, username: s.username, version: s.version })
            .collect();
        out.sort_by_key(|s| std::cmp::Reverse(s.last));
        out
    }

    /// First and last event per account (the sessions table).
    pub fn spans(&self) -> HashMap<String, (i64, i64)> {
        let mut out: HashMap<String, (i64, i64)> = HashMap::new();
        for e in self.events() {
            let s = out.entry(e.uuid).or_insert((e.time, e.time));
            s.0 = s.0.min(e.time);
            s.1 = s.1.max(e.time);
        }
        out
    }

    pub fn remove_server(&self, address: &str) {
        let Some(key) = normalise(address) else { return };
        let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let mut doc = Document::read(&self.file);
        let before = doc.servers.len();
        doc.servers.retain(|(k, _)| *k != key);
        if doc.servers.len() != before {
            doc.write(&self.file);
        }
    }

    pub fn clear_events(&self) {
        let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let mut doc = Document::read(&self.file);
        doc.events.clear();
        doc.write(&self.file);
    }

    pub fn clear_servers(&self) {
        let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let mut doc = Document::read(&self.file);
        doc.servers.clear();
        doc.write(&self.file);
    }
}

/// The server address in a game log line ("Connecting to host, port", logged by every supported version), or None.
pub fn server_from_log(line: &str) -> Option<String> {
    static CONNECTING: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"Connecting to ([A-Za-z0-9._\-\[\]:]{1,253}), (\d{1,5})(?:[^\d]|$)").expect("valid regex"));
    if line.len() > 4096 || !line.contains("Connecting to ") {
        return None;
    }
    let c = CONNECTING.captures(line)?;
    normalise(&format!("{}:{}", &c[1], &c[2]))
}

/// "Play.Example.net:25565" -> "play.example.net"; None for anything that is not a host with an optional port.
pub fn normalise(address: &str) -> Option<String> {
    static HOST: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^(?:[A-Za-z0-9._\-]{1,253}|\[[0-9A-Fa-f:.]{2,45}\]|[0-9A-Fa-f:.]{2,45})$").expect("valid regex"));
    let a = address.trim().to_lowercase();
    let (mut host, port): (String, Option<String>) = if a.starts_with('[') {
        // [IPv6] or [IPv6]:port
        let end = a.find(']')?;
        let rest = &a[end + 1..];
        let port = if rest.is_empty() {
            None
        } else {
            Some(rest.strip_prefix(':')?.to_string())
        };
        (a[..=end].to_string(), port)
    } else if a.matches(':').count() == 1 {
        let (h, p) = a.split_once(':')?;
        (h.to_string(), Some(p.to_string()))
    } else {
        // several colons: a bare IPv6 address without port
        (a.clone(), None)
    };
    let p: u32 = match port {
        Some(p) if (1..=5).contains(&p.len()) && p.bytes().all(|b| b.is_ascii_digit()) => p.parse().ok()?,
        Some(_) => return None,
        None => 25565,
    };
    if host.ends_with('.') {
        host.pop();
    }
    if host.is_empty() || !(1..=65535).contains(&p) || !HOST.is_match(&host) {
        return None;
    }
    Some(if p == 25565 { host } else { format!("{host}:{p}") })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn addresses() {
        assert_eq!(normalise("Play.Example.net:25565").as_deref(), Some("play.example.net"));
        assert_eq!(normalise("mc.example.org:25570").as_deref(), Some("mc.example.org:25570"));
        assert_eq!(normalise("[::1]:25566").as_deref(), Some("[::1]:25566"));
        assert_eq!(normalise("bad host"), None);
        assert_eq!(normalise("x:99999"), None);
        assert_eq!(server_from_log("[12:00:00] [Server Connector #1/INFO]: Connecting to Hypixel.net, 25565").as_deref(), Some("hypixel.net"));
        assert_eq!(server_from_log("nothing here"), None);
    }

    #[test]
    fn records_and_reads_the_java_format() {
        let d = tempfile::tempdir().unwrap();
        let file = d.path().join("config").join("connections.json");
        std::fs::create_dir_all(file.parent().unwrap()).unwrap();
        std::fs::write(
            &file,
            r#"{"events":[{"time":1000,"kind":"SIGN_IN","uuid":"u1","username":"A","detail":""},{"time":5,"kind":"BOGUS","uuid":"x"}],
               "servers":{"old.net":{"first":1,"last":2,"visits":1,"username":"A","version":"1.21"}}}"#,
        )
        .unwrap();
        let h = History::new(d.path());
        assert_eq!(h.events().len(), 1);
        h.record_at("REFRESH", "u1", "A", "", 2000);
        h.record_at("REFRESH", "u1", "A", "", 3000);
        assert_eq!(h.events().len(), 2, "renewals within 6 h are merged");
        h.record_server("New.net", "A", "26.1");
        h.record_server("new.net:25565", "A", "26.1");
        let s = h.servers();
        assert_eq!((s[0].address.as_str(), s[0].visits), ("new.net", 2));
        assert_eq!(s.len(), 2);
        assert_eq!(h.spans()["u1"], (1000, 3000));
        h.remove_server("old.net");
        h.clear_events();
        assert_eq!((h.servers().len(), h.events().len()), (1, 0));
        let text = std::fs::read_to_string(&file).unwrap();
        assert!(text.contains("\"servers\": {"), "servers stay a JSON object for the Java launcher");
    }
}
