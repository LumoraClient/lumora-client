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

/// Locks the first free slot of the game folder. Several instances can share the folder, so the error names none.
pub fn lock(game_dir: &Path, multiple: bool) -> GResult<Slot> {
    std::fs::create_dir_all(game_dir)?;
    for n in 1..=if multiple { MAX_SLOTS } else { 1 } {
        let name = if n == 1 { ".lumora-running.lock".to_string() } else { format!(".lumora-running-{n}.lock") };
        let f = OpenOptions::new().create(true).write(true).truncate(false).open(game_dir.join(name))?;
        if f.try_lock().is_ok() {
            return Ok(Slot { number: n, _file: f });
        }
    }
    Err(if multiple { GameError::new("play.error.too_many", &[&MAX_SLOTS]) } else { GameError::new("play.already_running", &[]) })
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

/// Starts the game in `game_dir`; its output goes to the slot's output log (masked) and to `on_line`. `input`: what it
/// reads from its standard input, for secrets that must not be in the command line or the environment.
#[allow(clippy::too_many_arguments)]
pub fn start(
    command: &[String],
    game_dir: &Path,
    slot: &Slot,
    env: &std::collections::HashMap<String, String>,
    input: Option<&[u8]>,
    redactor: Arc<Redactor>,
    on_line: Arc<dyn Fn(String) + Send + Sync>,
) -> GResult<Started> {
    std::fs::create_dir_all(game_dir.join("logs"))?;
    let output_log = game_dir.join("logs").join(format!("lumora-game-output{}.log", slot.suffix()));
    let mut cmd = tokio::process::Command::new(&command[0]);
    crate::child::clean(cmd.as_std_mut());
    cmd.args(&command[1..]).current_dir(game_dir).envs(env).stdin(if input.is_some() { Stdio::piped() } else { Stdio::null() }).stdout(Stdio::piped()).stderr(Stdio::piped());
    // a process group of its own, so stop() reaches everything the game started and nothing else
    #[cfg(unix)]
    cmd.process_group(0);
    let started_at = SystemTime::now();
    let mut child = cmd.spawn().map_err(|e| GameError::new("play.error.java_start", &[&e]))?;
    if let (Some(pipe), Some(input)) = (child.stdin.take(), input) {
        // the plain handle: tokio's own type would leave a copy of the secret in a buffer
        #[cfg(windows)]
        let handle = pipe.into_owned_handle();
        #[cfg(unix)]
        let handle = pipe.into_owned_fd();
        // fits into the empty pipe, so nothing waits; then the end. A game that is gone already needs no keys
        if let Err(e) = handle.and_then(|h| File::from(h).write_all(input)) {
            log::warn!("The game did not take its input: {}", e.kind());
        }
    }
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
        Ok(st) => exit_code(st),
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

/// The exit code; a process ended by a signal has 128 + its number, as shells and Java show it.
fn exit_code(st: std::process::ExitStatus) -> i32 {
    #[cfg(unix)]
    if let Some(signal) = std::os::unix::process::ExitStatusExt::signal(&st) {
        return 128 + signal;
    }
    st.code().unwrap_or(-1)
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
    #[cfg(unix)]
    stop_group(pid, STOP_GRACE);
}

/// How long a game may take to save and end before it is ended by force.
#[cfg(unix)]
const STOP_GRACE: std::time::Duration = std::time::Duration::from_secs(10);

/// Asks the process group that [`start`] made for the game to end, and ends by force (in the background) what is still
/// there after `grace`: a hanging game, or helpers that outlive it. The number of a group is not given to another process
/// while the group has members, and the wait ends as soon as it has none, so no other program can be hit.
#[cfg(unix)]
fn stop_group(pid: u32, grace: std::time::Duration) {
    let Ok(group) = libc::pid_t::try_from(pid) else { return };
    // 0 and 1 would mean "my own group" and "everything"
    if group <= 1 {
        return;
    }
    // SAFETY: kill has no memory effects; an error means that the group is gone
    let signal = move |sig| unsafe { libc::kill(-group, sig) } == 0;
    if !signal(libc::SIGTERM) {
        return;
    }
    std::thread::spawn(move || {
        let end = std::time::Instant::now() + grace;
        while std::time::Instant::now() < end {
            std::thread::sleep(std::time::Duration::from_millis(100));
            if !signal(0) {
                return;
            }
        }
        log::warn!("The game (PID {group}) did not end in time, ending it by force");
        signal(libc::SIGKILL);
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn slots_exclude_each_other() {
        let d = tempfile::tempdir().unwrap();
        let a = lock(d.path(), false).unwrap();
        assert_eq!(lock(d.path(), false).unwrap_err().key, "play.already_running");
        let b = lock(d.path(), true).unwrap();
        assert_eq!((a.number, b.number), (1, 2));
        assert_eq!(b.suffix(), "-2");
        drop(a);
        assert_eq!(lock(d.path(), false).unwrap().number, 1);
        let all: Vec<Slot> = (0..MAX_SLOTS - 1).map(|_| lock(d.path(), true).unwrap()).collect();
        assert_eq!(all.len() as u32 + 1, MAX_SLOTS);
        let e = lock(d.path(), true).unwrap_err();
        assert_eq!((e.key, e.args), ("play.error.too_many", vec![MAX_SLOTS.to_string()]));
    }

    /// A game that ignores the request to end, with a helper that does the same: both are gone after the grace time,
    /// and a process next to them is not touched.
    #[cfg(unix)]
    #[tokio::test]
    async fn stop_ends_a_hanging_game_with_its_helpers() {
        let d = tempfile::tempdir().unwrap();
        let mut other = std::process::Command::new("/bin/sleep").arg("60").spawn().unwrap();
        let run = |script: &str| {
            let slot = lock(d.path(), true).unwrap();
            let (tx, rx) = std::sync::mpsc::channel();
            let command = ["/bin/sh", "-c", script].map(String::from);
            let started = start(&command, d.path(), &slot, &Default::default(), None, Arc::new(Redactor::new(vec![])), Arc::new(move |l| drop(tx.send(l)))).unwrap();
            (started, slot, rx)
        };
        let line = |rx: std::sync::mpsc::Receiver<String>| tokio::task::spawn_blocking(move || rx.recv_timeout(std::time::Duration::from_secs(10)).unwrap());

        let (hanging, slot, rx) = run("trap '' TERM; sleep 60 & echo $!; while true; do sleep 1; done");
        let helper: libc::pid_t = line(rx).await.unwrap().parse().unwrap();
        stop_group(hanging.pid, std::time::Duration::from_millis(500));
        assert_eq!(wait(hanging, slot, d.path().into()).await.code, 128 + libc::SIGKILL);
        let gone = || unsafe { libc::kill(helper, 0) } != 0;
        for _ in 0..50 {
            if !gone() {
                tokio::time::sleep(std::time::Duration::from_millis(100)).await;
            }
        }
        assert!(gone(), "the helper still runs");

        // one that listens may save and end itself
        let (polite, slot, rx) = run("trap 'echo saved; exit 7' TERM; echo ready; while true; do sleep 0.1; done");
        line(rx).await.unwrap();
        stop(polite.pid);
        assert_eq!(wait(polite, slot, d.path().into()).await.code, 7);
        assert!(std::fs::read_to_string(d.path().join("logs/lumora-game-output.log")).unwrap().contains("saved"));

        assert!(other.try_wait().unwrap().is_none(), "a process that is not part of the game was ended");
        other.kill().unwrap();
        other.wait().unwrap();
    }

    /// What the game reads arrives complete, with an end, and nowhere else.
    #[tokio::test]
    async fn input_reaches_only_the_game() {
        let d = tempfile::tempdir().unwrap();
        let slot = lock(d.path(), true).unwrap();
        let script: &[&str] = if cfg!(windows) { &["cmd", "/d", "/c", "findstr /n ."] } else { &["/bin/sh", "-c", "cat -n"] };
        let command: Vec<String> = script.iter().map(|s| s.to_string()).collect();
        let (tx, rx) = std::sync::mpsc::channel();
        let on_line = Arc::new(move |l: String| drop(tx.send(l)));
        let started = start(&command, d.path(), &slot, &Default::default(), Some(b"geheim\n"), Arc::new(Redactor::new(vec![])), on_line).unwrap();
        assert!(!command.join(" ").contains("geheim"));
        assert_eq!(wait(started, slot, d.path().into()).await.code, 0, "it saw the end of its input");
        assert!(rx.try_iter().any(|l| l.ends_with("geheim")));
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
