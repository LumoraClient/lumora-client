//! Discord Rich Presence, as the Java launcher's `DiscordPresence`, `GameStatus` and `PresenceImages`: over the local
//! Discord app's named pipe (`\\.\pipe\discord-ipc-N`, a socket on macOS and Linux), frames of
//! `[opcode i32 LE][length i32 LE][JSON]`, with
//! Lumora's own application id. The launcher talks only to the local app; Discord loads the pictures (public links)
//! itself. Shown is "Im Launcher" or what the running game reports in its status file; Discord not running is no error.

use std::io::{self, Read, Write};
use std::path::Path;
use std::sync::mpsc;
use std::time::{Duration, Instant};

use serde_json::{json, Value};
use tauri::{AppHandle, Manager};

use crate::game::RunningGame;
use crate::i18n::t;
use crate::AppState;

/// Lumora's Discord application (a public identifier, no secret).
const APP_ID: &str = "1568277782901948486";
const LOGO: &str = "https://raw.githubusercontent.com/LumoraClient/lumora-client/main/launcher-tauri/resources/icon-256.png";
const POLL: Duration = Duration::from_secs(5);
/// How soon a Discord that was not running is looked for again.
const RETRY: Duration = Duration::from_secs(30);

/// Two lines, since when (epoch seconds), and the small picture with its hover text.
#[derive(Clone, Debug, PartialEq)]
struct Activity {
    details: String,
    state: String,
    start: i64,
    small: Option<(String, String)>,
}

/// What the running game wrote into its status file.
#[derive(Debug, PartialEq)]
struct GameStatus {
    state: String,
    server: String,
    since: i64,
    version: String,
}

/// Only a host name (and port), else nothing.
fn clean_server(s: &str) -> String {
    let s = s.trim().to_lowercase();
    let ok = s.len() <= 100 && s.bytes().all(|b| b.is_ascii_alphanumeric() || b"._:-[]".contains(&b));
    if ok {
        s
    } else {
        String::new()
    }
}

impl GameStatus {
    fn read(file: &Path) -> Option<Self> {
        if std::fs::metadata(file).ok()?.len() > 4096 {
            return None;
        }
        let o: Value = serde_json::from_slice(&std::fs::read(file).ok()?).ok()?;
        let text = |k: &str| o.get(k).and_then(Value::as_str).unwrap_or("").trim().to_string();
        let state = text("state");
        matches!(state.as_str(), "menu" | "singleplayer" | "multiplayer").then(|| Self {
            state,
            server: clean_server(&text("server")),
            since: o.get("since").and_then(Value::as_i64).unwrap_or(0),
            version: text("version"),
        })
    }
}

/// Where the player of a running game is, in words; none for games that do not report it.
pub(crate) fn place(status_file: &Path) -> Option<String> {
    let s = GameStatus::read(status_file)?;
    Some(match s.state.as_str() {
        "menu" => t("presence.menu", &[]),
        "singleplayer" => t("presence.singleplayer", &[]),
        _ if s.server.is_empty() => t("presence.multiplayer", &[]),
        _ => t("presence.discord.on_server", &[&s.server]),
    })
}

fn game_activity(g: &RunningGame, status: Option<&GameStatus>, show_server: bool) -> Activity {
    let started = g.started / 1000;
    let Some(s) = status else {
        // older clients and Vanilla: only the version
        return Activity { details: t("discord.playing", &[&g.minecraft_version]), state: g.label.to_string(), start: started, small: None };
    };
    let server = Some(s.server.as_str()).filter(|a| show_server && s.state == "multiplayer" && !a.is_empty());
    let line = match (s.state.as_str(), server) {
        ("menu", _) => t("presence.menu", &[]),
        ("singleplayer", _) => t("presence.singleplayer", &[]),
        (_, Some(a)) => t("presence.discord.on_server", &[a]),
        _ => t("presence.multiplayer", &[]),
    };
    Activity {
        details: format!("Lumora {}", if s.version.is_empty() { &g.minecraft_version } else { &s.version }),
        state: line,
        start: if s.state == "menu" || s.since <= 0 { started } else { s.since },
        small: server.map(|a| (format!("https://api.mcsrvstat.us/icon/{a}"), a.to_string())),
    }
}

fn current(app: &AppHandle, launcher_started: i64) -> Activity {
    let state = app.state::<AppState>();
    let show_server = state.game.config().0.bool_or("discordShowServer", true);
    let mut a = match state.game.running().last() {
        Some(g) => game_activity(g, GameStatus::read(&g.status_file).as_ref(), show_server),
        None => Activity {
            details: t("discord.in_launcher", &[]),
            state: format!("Lumora {}", crate::VERSION),
            start: launcher_started,
            small: None,
        },
    };
    if a.small.is_none() {
        let list = state.accounts.list();
        a.small = list.accounts.into_iter().find(|x| Some(&x.uuid) == list.active.as_ref()).map(|x| {
            (format!("https://mc-heads.net/avatar/{}/128", x.uuid.replace('-', "").to_lowercase()), t("discord.signed_in", &[&x.username]))
        });
    }
    a
}

/// Discord takes 2 to 128 characters per field.
fn limit(s: &str) -> String {
    let s = s.trim();
    match s.chars().count() {
        0 | 1 => format!("{s}  "),
        n if n > 128 => s.chars().take(127).chain(['…']).collect(),
        _ => s.to_string(),
    }
}

fn command(a: &Activity, nonce: u64) -> Value {
    let mut assets = json!({"large_image": LOGO, "large_text": "Lumora Client"});
    if let Some((image, text)) = &a.small {
        assets["small_image"] = image.as_str().into();
        assets["small_text"] = limit(text).into();
    }
    let activity = json!({"details": limit(&a.details), "state": limit(&a.state), "timestamps": {"start": a.start}, "assets": assets});
    json!({"cmd": "SET_ACTIVITY", "args": {"pid": std::process::id(), "activity": activity}, "nonce": format!("{nonce:016x}")})
}

struct Connection<T: Read + Write>(T);

impl<T: Read + Write> Connection<T> {
    fn open(io: T) -> io::Result<Self> {
        let mut c = Self(io);
        c.exchange(0, &json!({"v": 1, "client_id": APP_ID}))?;
        Ok(c)
    }

    /// Sends a frame and reads the answer; Discord's refusal is an error.
    fn exchange(&mut self, op: i32, body: &Value) -> io::Result<()> {
        let body = body.to_string();
        let mut frame = Vec::with_capacity(8 + body.len());
        frame.extend_from_slice(&op.to_le_bytes());
        frame.extend_from_slice(&(body.len() as i32).to_le_bytes());
        frame.extend_from_slice(body.as_bytes());
        self.0.write_all(&frame)?;
        let mut head = [0; 8];
        self.0.read_exact(&mut head)?;
        let op = i32::from_le_bytes([head[0], head[1], head[2], head[3]]);
        let len = i32::from_le_bytes([head[4], head[5], head[6], head[7]]);
        if !(0..=1 << 20).contains(&len) {
            return Err(io::Error::other("invalid answer"));
        }
        let mut answer = vec![0; len as usize];
        self.0.read_exact(&mut answer)?;
        let answer: Value = serde_json::from_slice(&answer).map_err(io::Error::other)?;
        if op == 2 || answer.get("evt").and_then(Value::as_str) == Some("ERROR") {
            let m = answer.get("message").or_else(|| answer.pointer("/data/message")).and_then(Value::as_str).unwrap_or("no reason");
            return Err(io::Error::other(format!("refused: {m}")));
        }
        Ok(())
    }
}

#[cfg(windows)]
type Pipe = std::fs::File;
#[cfg(unix)]
type Pipe = std::os::unix::net::UnixStream;

/// The first reachable `discord-ipc-0..9` of the local Discord app.
#[cfg(windows)]
fn pipe() -> io::Result<Pipe> {
    (0..10)
        .find_map(|i| std::fs::OpenOptions::new().read(true).write(true).open(format!(r"\\.\pipe\discord-ipc-{i}")).ok())
        .ok_or_else(|| io::Error::other("Discord is not running"))
}

/// On macOS and Linux a socket in the folder for temporary files, named the same.
#[cfg(unix)]
fn pipe() -> io::Result<Pipe> {
    let dir = ["XDG_RUNTIME_DIR", "TMPDIR"].iter().find_map(|v| std::env::var_os(v).filter(|d| !d.is_empty())).unwrap_or_else(|| "/tmp".into());
    let s = (0..10)
        .find_map(|i| Pipe::connect(Path::new(&dir).join(format!("discord-ipc-{i}"))).ok())
        .ok_or_else(|| io::Error::other("Discord is not running"))?;
    // a Discord that hangs must not hold this thread for good
    s.set_read_timeout(Some(Duration::from_secs(10)))?;
    s.set_write_timeout(Some(Duration::from_secs(10)))?;
    Ok(s)
}

/// Tells the presence thread to look now instead of at its next poll (game started or ended, other account).
pub struct Presence(mpsc::Sender<()>);

impl Presence {
    pub fn poke(&self) {
        let _ = self.0.send(());
    }
}

/// Starts the presence thread (its own, because the pipe is blocking).
pub fn start(app: &AppHandle) {
    let (tx, rx) = mpsc::channel();
    app.manage(Presence(tx));
    let app = app.clone();
    let run = move || {
        let started = (crate::game::stats::now_millis() / 1000) as i64;
        let mut connection = None;
        let mut shown: Option<Activity> = None;
        let mut retry_at = Instant::now();
        let mut nonce = 0;
        let mut warned = false;
        loop {
            let now = current(&app, started);
            if shown.as_ref() != Some(&now) && (connection.is_some() || Instant::now() >= retry_at) {
                nonce += 1;
                let first = connection.is_none();
                let result = match connection.take() {
                    Some(c) => Ok(c),
                    None => pipe().and_then(Connection::open),
                }
                .and_then(|mut c| c.exchange(1, &command(&now, nonce)).map(|()| c));
                match result {
                    Ok(c) => {
                        if first {
                            log::info!("Discord Rich Presence: connected");
                        }
                        connection = Some(c);
                        shown = Some(now);
                        warned = false;
                    }
                    Err(e) => {
                        if !warned {
                            log::info!("Discord Rich Presence: {e}");
                        }
                        warned = true;
                        shown = None;
                        retry_at = Instant::now() + RETRY;
                    }
                }
            }
            if let Err(mpsc::RecvTimeoutError::Disconnected) = rx.recv_timeout(POLL) {
                return;
            }
        }
    };
    if let Err(e) = std::thread::Builder::new().name("discord-presence".into()).spawn(run) {
        log::warn!("Discord Rich Presence not available: {e}");
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    struct Fake {
        answers: Cursor<Vec<u8>>,
        written: Vec<u8>,
    }

    impl Read for Fake {
        fn read(&mut self, b: &mut [u8]) -> io::Result<usize> {
            self.answers.read(b)
        }
    }

    impl Write for Fake {
        fn write(&mut self, b: &[u8]) -> io::Result<usize> {
            self.written.extend_from_slice(b);
            Ok(b.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }

    fn frame(op: i32, body: &str) -> Vec<u8> {
        [&op.to_le_bytes()[..], &(body.len() as i32).to_le_bytes(), body.as_bytes()].concat()
    }

    fn game() -> RunningGame {
        RunningGame { instance_id: "26.3".into(), pid: 1, status_file: Default::default(), started: 5_000, minecraft_version: "26.3".into(), label: "Vanilla", build: None }
    }

    #[test]
    fn handshake_and_refusal() {
        let answers = [frame(1, r#"{"cmd":"DISPATCH","evt":"READY"}"#), frame(1, r#"{"evt":null}"#), frame(1, r#"{"evt":"ERROR","data":{"message":"no"}}"#)].concat();
        let mut c = Connection::open(Fake { answers: Cursor::new(answers), written: Vec::new() }).unwrap();
        assert_eq!(&c.0.written[..4], &0i32.to_le_bytes());
        assert!(String::from_utf8_lossy(&c.0.written).contains(APP_ID));
        let a = Activity { details: "x".into(), state: "y".repeat(200), start: 7, small: None };
        let body = command(&a, 1);
        assert_eq!(body["args"]["activity"]["details"], "x  ");
        assert_eq!(body["args"]["activity"]["state"].as_str().unwrap().chars().count(), 128);
        c.exchange(1, &body).unwrap();
        assert!(c.exchange(1, &body).unwrap_err().to_string().contains("no"));
    }

    #[test]
    fn server_only_when_it_may_be_shown() {
        let dir = tempfile::tempdir().unwrap();
        let f = dir.path().join("status.json");
        std::fs::write(&f, r#"{"state":"multiplayer","server":"Play.Example.net","since":9,"version":"1.21.4"}"#).unwrap();
        let s = GameStatus::read(&f).unwrap();
        let a = game_activity(&game(), Some(&s), true);
        assert_eq!((a.details.as_str(), a.start), ("Lumora 1.21.4", 9));
        assert!(a.state.contains("play.example.net") && a.small.unwrap().0.ends_with("/play.example.net"));
        let hidden = game_activity(&game(), Some(&s), false);
        assert!(!hidden.state.contains("example") && hidden.small.is_none());
        assert_eq!(clean_server("a b/../c"), "");
        std::fs::write(&f, r#"{"state":"unknown"}"#).unwrap();
        assert_eq!(GameStatus::read(&f), None);
        assert_eq!(game_activity(&game(), None, true).start, 5);
    }
}
