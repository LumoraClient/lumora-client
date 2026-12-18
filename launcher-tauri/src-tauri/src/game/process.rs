//! A running Minecraft process, as the Java launcher's `GameProcess`: an exclusive lock file in the game folder while
//! it runs (slot 1 `.lumora-running.lock`, further runs with "multiple instances" `.lumora-running-<n>.lock`; the lock
//! is the same OS file lock the Java launcher takes, so both launchers see each other's games), the output written
//! to `logs/lumora-game-output[-n].log` with tokens masked, and the newest crash report when it ends with an error.

use std::fs::{File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::{Arc, Mutex};
use std::time::SystemTime;

use tokio::io::{AsyncBufReadExt, AsyncRead, BufReader};

use super::error::{GResult, GameError};

pub const MAX_SLOTS: u32 = 8;

#[derive(Debug)]
pub struct Slot {
    pub number: u32,
    _file: File,
}

impl Slot {
    /// "" for the first run, "-2", "-3", .. for further runs of the same instance.
    pub fn suffix(&self) -> String {
        if self.number == 1 {
            String::new()
        } else {
            format!("-{}", self.number)
        }
    }
}

/// Locks the first free slot of the game folder.
pub fn lock(game_dir: &Path, instance_id: &str, multiple: bool) -> GResult<Slot> {
    std::fs::create_dir_all(game_dir)?;
    for n in 1..=if multiple { MAX_SLOTS } else { 1 } {
        let name = if n == 1 { ".lumora-running.lock".to_string() } else { format!(".lumora-running-{n}.lock") };
        let f = OpenOptions::new().create(true).write(true).truncate(false).open(game_dir.join(name))?;
        if f.try_lock().is_ok() {
            return Ok(Slot { number: n, _file: f });
        }
    }
    Err(GameError::new("play.error.already_running", &[&instance_id]))
}

/// Masks the access token and anything that looks like a token in a line of game output.
pub struct Redactor {
    secrets: Vec<String>,
    patterns: Vec<regex::Regex>,
}

impl Redactor {
    pub fn new(secrets: Vec<String>) -> Self {
        let patterns = [
            r"(?i)(Bearer\s+)[A-Za-z0-9._~+/=-]+",
            r"(?i)(--accessToken\s+)\S+",
            r#"(?i)("(?:access_token|refresh_token|id_token|accessToken|refreshToken|Token|token)"\s*:\s*")[^"]+"#,
            r"(?i)((?:access_token|refresh_token|code)=)[^&\s]+",
            r"()eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}",
        ]
        .iter()
        .map(|p| regex::Regex::new(p).expect("valid regex"))
        .collect();
        Self { secrets: secrets.into_iter().filter(|s| s.len() >= 8).collect(), patterns }
    }

    pub fn redact(&self, line: &str) -> String {
        let mut out = line.to_string();
        for s in &self.secrets {
            out = out.replace(s.as_str(), "<redacted>");
        }
        for p in &self.patterns {
            out = p.replace_all(&out, "${1}<redacted>").into_owned();
        }
        out
    }
}

pub struct Exit {
    pub code: i32,
    pub crash_report: Option<PathBuf>,
    pub output_log: PathBuf,
}

pub struct Started {
    pub pid: u32,
    pub child: tokio::process::Child,
    pub output_log: PathBuf,
    pub started_at: SystemTime,
    pub pumps: Vec<tokio::task::JoinHandle<()>>,
}

/// Starts the game in `game_dir`; its output goes to the slot's output log (masked) and to `on_line`.
pub fn start(
    command: &[String],
    game_dir: &Path,
    slot: &Slot,
    env: &std::collections::HashMap<String, String>,
    redactor: Arc<Redactor>,
    on_line: Arc<dyn Fn(String) + Send + Sync>,
) -> GResult<Started> {
    std::fs::create_dir_all(game_dir.join("logs"))?;
    let output_log = game_dir.join("logs").join(format!("lumora-game-output{}.log", slot.suffix()));
    let mut cmd = tokio::process::Command::new(&command[0]);
    cmd.args(&command[1..]).current_dir(game_dir).envs(env).stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped());
    let started_at = SystemTime::now();
    let mut child = cmd.spawn().map_err(|e| GameError::new("play.error.java_start", &[&e]))?;
    let log = Arc::new(Mutex::new(File::create(&output_log)?));
    let mut pumps = Vec::new();
    if let Some(out) = child.stdout.take() {
        pumps.push(pump(out, log.clone(), redactor.clone(), on_line.clone()));
    }
    if let Some(err) = child.stderr.take() {
        pumps.push(pump(err, log, redactor, on_line));
    }
    Ok(Started { pid: child.id().unwrap_or(0), child, output_log, started_at, pumps })
}

fn pump<R: AsyncRead + Unpin + Send + 'static>(
    stream: R,
    log: Arc<Mutex<File>>,
    redactor: Arc<Redactor>,
    on_line: Arc<dyn Fn(String) + Send + Sync>,
) -> tokio::task::JoinHandle<()> {
    tokio::spawn(async move {
        let mut lines = BufReader::new(stream).lines();
        loop {
            match lines.next_line().await {
                Ok(Some(line)) => {
                    let safe = redactor.redact(&line);
                    if let Ok(mut f) = log.lock() {
                        let _ = writeln!(f, "{safe}");
                    }
                    on_line(safe);
                }
                Ok(None) => break,
                // not UTF-8 or the pipe broke: the game keeps running, only its output is no longer logged
                Err(e) => {
                    log::warn!("Game output pump stopped: {e}");
                    break;
                }
            }
        }
    })
}

/// Waits for the end of the process (not of its output: a child process may keep the pipe open), then releases
/// the slot and looks for a crash report written since the start.
pub async fn wait(mut s: Started, slot: Slot, game_dir: PathBuf) -> Exit {
    let code = match s.child.wait().await {
        Ok(st) => st.code().unwrap_or(-1),
        Err(_) => -1,
    };
    for p in s.pumps.drain(..) {
        let _ = tokio::time::timeout(std::time::Duration::from_secs(3), p).await;
    }
    drop(slot);
    let crash_report = if code != 0 { newest_crash_report(&game_dir, s.started_at) } else { None };
    log::info!("Minecraft exited with code {code}{}", crash_report.as_ref().map(|c| format!(", crash report: {}", c.display())).unwrap_or_default());
    Exit { code, crash_report, output_log: s.output_log }
}

fn newest_crash_report(game_dir: &Path, since: SystemTime) -> Option<PathBuf> {
    let since = since.checked_sub(std::time::Duration::from_secs(1)).unwrap_or(since);
    std::fs::read_dir(game_dir.join("crash-reports"))
        .ok()?
        .flatten()
        .filter(|e| e.file_name().to_string_lossy().ends_with(".txt"))
        .filter_map(|e| e.metadata().ok().and_then(|m| m.modified().ok()).map(|t| (t, e.path())))
        .filter(|(t, _)| *t >= since)
        .max_by_key(|(t, _)| *t)
        .map(|(_, p)| p)
}

/// Ends the game and the processes it started (loader error window, helpers of mods).
pub fn stop(pid: u32) {
    #[cfg(windows)]
    {
        let mut cmd = std::process::Command::new("taskkill");
        cmd.args(["/T", "/F", "/PID", &pid.to_string()]).stdout(Stdio::null()).stderr(Stdio::null());
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000);
        let _ = cmd.status();
    }
    #[cfg(not(windows))]
    {
        let _ = std::process::Command::new("kill").args(["-TERM", &pid.to_string()]).status();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn slots_exclude_each_other() {
        let d = tempfile::tempdir().unwrap();
        let a = lock(d.path(), "x", false).unwrap();
        assert_eq!(lock(d.path(), "x", false).unwrap_err().key, "play.error.already_running");
        let b = lock(d.path(), "x", true).unwrap();
        assert_eq!((a.number, b.number), (1, 2));
        assert_eq!(b.suffix(), "-2");
        drop(a);
        assert_eq!(lock(d.path(), "x", false).unwrap().number, 1);
    }

    #[test]
    fn redacts_tokens() {
        let r = Redactor::new(vec!["supersecrettoken".into()]);
        assert_eq!(r.redact("token supersecrettoken here"), "token <redacted> here");
        assert_eq!(r.redact("Authorization: Bearer abc.def"), "Authorization: Bearer <redacted>");
        assert_eq!(r.redact(r#"{"accessToken":"xyz"}"#), r#"{"accessToken":"<redacted>"}"#);
        assert!(r.redact("eyJhbGciOiJIUzI1.eyJzdWIiOiIxMjM0.SflKxwRJSMeKKF2Q").contains("<redacted>"));
        assert_eq!(r.redact("[Render thread/INFO]: Setting user: Steve"), "[Render thread/INFO]: Setting user: Steve");
    }
}
