//! Live log: what every start and every running game does right now. Each start of an instance has a log of its own (the
//! launcher's steps, then the masked game output), next to it the launcher's own log. Everything is kept in memory only
//! and is limited; the full output is in the log files. Minecraft writes its output as log4j XML, which becomes readable
//! lines here.

use std::collections::VecDeque;
use std::io::{BufRead, BufReader, Read};
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex, MutexGuard};

use serde::Serialize;
use tauri::State;

use crate::game::error::GameError;
use crate::game::PlayEvent;
use crate::i18n::t;
use crate::{AppState, UiError};

/// Lines kept per log.
const MAX_LINES: usize = 5000;
/// Characters shown of a line (the log file has all of it).
const MAX_CHARS: usize = 2000;
/// Logs kept: ended ones go first, those of running games always stay.
const MAX_SESSIONS: usize = 8;
/// Number of the launcher's own log.
const LAUNCHER: u64 = 0;

/// Level of a line as the window gets it.
const STEP: u8 = 0;
const DEBUG: u8 = 1;
const INFO: u8 = 2;
const WARN: u8 = 3;
const ERROR: u8 = 4;
const LEVELS: [(&str, u8); 7] = [("TRACE", DEBUG), ("DEBUG", DEBUG), ("INFO", INFO), ("WARN", WARN), ("ERROR", ERROR), ("FATAL", ERROR), ("SEVERE", ERROR)];

#[derive(Serialize, Clone, Debug, PartialEq)]
pub struct Line(u8, String);

#[derive(Default)]
struct Buffer {
    /// Number of the first line in `lines`.
    first: u64,
    lines: VecDeque<Line>,
}

impl Buffer {
    fn push(&mut self, line: Line) {
        self.lines.push_back(line);
        if self.lines.len() > MAX_LINES {
            self.lines.pop_front();
            self.first += 1;
        }
    }

    /// The lines from number `from` on, the number for the next call, and whether the view starts over because lines
    /// before `from` are gone.
    fn since(&self, from: u64) -> (Vec<Line>, u64, bool) {
        let end = self.first + self.lines.len() as u64;
        let reset = from < self.first || from > end;
        let start = if reset { self.first } else { from };
        (self.lines.range((start - self.first) as usize..).cloned().collect(), end, reset)
    }
}

/// A start of an instance as the window shows it.
#[derive(Serialize, Clone, Default)]
#[serde(rename_all = "camelCase")]
pub struct Session {
    id: u64,
    instance: String,
    /// State, step and progress of the last [`PlayEvent`].
    state: &'static str,
    stage: String,
    detail: String,
    fraction: f64,
    pid: Option<u32>,
    exit_code: Option<i32>,
    /// Epoch milliseconds.
    started: i64,
    ended: Option<i64>,
    /// Where the player is ("Hauptmenü", a server), as far as the game reports it.
    place: Option<String>,
    file: Option<String>,
}

#[derive(Default)]
struct Entry {
    session: Session,
    buffer: Buffer,
    parser: Parser,
}

#[derive(Default)]
struct Live {
    last: u64,
    launcher: Buffer,
    entries: Vec<Entry>,
}

static LIVE: LazyLock<Mutex<Live>> = LazyLock::new(Default::default);

/// Never log while this is held: the launcher's log ends up here as well.
fn live() -> MutexGuard<'static, Live> {
    LIVE.lock().unwrap_or_else(|e| e.into_inner())
}

impl Live {
    fn begin(&mut self, instance: &str, now: i64) -> u64 {
        self.last += 1;
        let session = Session { id: self.last, instance: instance.into(), state: "preparing", fraction: -1.0, started: now, ..Default::default() };
        self.entries.push(Entry { session, ..Default::default() });
        while self.entries.len() > MAX_SESSIONS {
            let Some(old) = self.entries.iter().position(|e| e.session.ended.is_some()) else { break };
            self.entries.remove(old);
        }
        self.last
    }

    fn entry(&mut self, id: u64) -> Option<&mut Entry> {
        self.entries.iter_mut().find(|e| e.session.id == id)
    }

    fn event(&mut self, id: u64, e: &PlayEvent, now: i64, time: &str) {
        let Some(entry) = self.entry(id) else { return };
        let s = &mut entry.session;
        let step = |text: &str| Line(STEP, clean(&format!("[{time}] {text}")));
        if !e.stage.is_empty() && e.stage != s.stage {
            entry.buffer.push(step(&e.stage));
        }
        if let Some(report) = &e.crash_report {
            entry.buffer.push(step(&t("play.status.crash_report", &[report])));
        }
        if let Some((key, args)) = &e.error {
            let text = t(key, &args.iter().map(String::as_str).collect::<Vec<_>>());
            for (i, l) in text.lines().filter(|l| !l.trim().is_empty()).enumerate() {
                entry.buffer.push(Line(ERROR, clean(&if i == 0 { format!("[{time}] {}: {l}", t("play.failed", &[])) } else { l.to_string() })));
            }
        }
        s.state = e.state;
        s.stage.clone_from(&e.stage);
        s.detail.clone_from(&e.detail);
        s.fraction = e.fraction;
        s.pid = e.pid.or(s.pid);
        s.exit_code = e.exit_code;
        if e.output_log.is_some() {
            s.file.clone_from(&e.output_log);
        }
        if matches!(e.state, "exited" | "failed" | "cancelled") {
            s.ended = Some(now);
        }
    }

    fn output(&mut self, id: u64, raw: &str, time: &str) {
        if let Some(e) = self.entry(id) {
            let buffer = &mut e.buffer;
            e.parser.feed(raw, time, &mut |l| buffer.push(l));
        }
    }
}

// ------------------------------------------------------------------------------------------------ reading the output

/// Turns the game's output into lines: log4j XML events as `[time] [thread/LEVEL] [logger]: message`, the rest as it is.
#[derive(Default)]
struct Parser {
    event: Option<Event>,
    /// Level of the last line, for the lines of a stack trace.
    last: u8,
}

struct Event {
    /// `[time] [thread/LEVEL] [logger]: `, taken by the first line of the message.
    head: Option<String>,
    level: u8,
    /// Inside of `<![CDATA[ ... ]]>`.
    text: bool,
}

const EVENT: &str = "<log4j:Event ";
const EVENT_END: &str = "</log4j:Event>";
const TEXT: &str = "<![CDATA[";
const TEXT_END: &str = "]]>";

impl Parser {
    fn feed(&mut self, raw: &str, time: &str, out: &mut dyn FnMut(Line)) {
        let mut rest = raw;
        loop {
            // a new event also ends one whose end never came
            if !self.event.as_ref().is_some_and(|e| e.text) {
                if let Some((attributes, after)) = rest.trim_start().strip_prefix(EVENT).and_then(|r| r.split_once('>')) {
                    self.event = Some(Event::new(attributes, time));
                    rest = after;
                }
            }
            let Some(e) = &mut self.event else {
                self.last = level_of(rest).unwrap_or_else(|| if continues(rest) { self.last } else if rest.starts_with("Exception in ") { ERROR } else { INFO });
                return out(Line(self.last, clean(rest)));
            };
            if e.text {
                let (text, after) = match rest.split_once(TEXT_END) {
                    Some((text, after)) => (text, Some(after)),
                    None => (rest, None),
                };
                let head = e.head.take();
                if head.is_some() || !text.trim().is_empty() {
                    self.last = e.level;
                    out(Line(e.level, clean(&(head.unwrap_or_default() + text))));
                }
                let Some(after) = after else { return };
                e.text = false;
                rest = after;
            } else if let Some((_, after)) = rest.split_once(TEXT) {
                e.text = true;
                rest = after;
            } else {
                if rest.contains(EVENT_END) {
                    self.event = None;
                } else if !rest.trim().is_empty() && !rest.trim_start().starts_with('<') {
                    // the error output got in between
                    out(Line(level_of(rest).unwrap_or(INFO), clean(rest)));
                }
                return;
            }
        }
    }
}

impl Event {
    fn new(attributes: &str, time: &str) -> Self {
        let value = |name: &str| {
            let after = attributes.split_once(&format!("{name}=\""))?.1;
            Some(after.split_once('"')?.0.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&"))
        };
        let level = value("level").unwrap_or_else(|| "INFO".into());
        let logger = value("logger").unwrap_or_default();
        let logger = logger.rsplit('.').next().unwrap_or_default();
        let logger = if logger.is_empty() { String::new() } else { format!(" [{logger}]") };
        Self {
            head: Some(format!("[{time}] [{}/{level}]{logger}: ", value("thread").unwrap_or_default())),
            level: LEVELS.iter().find(|(n, _)| *n == level).map_or(INFO, |l| l.1),
            text: false,
        }
    }
}

/// A line that belongs to the one before it (stack trace).
fn continues(line: &str) -> bool {
    line.starts_with([' ', '\t']) || line.starts_with("Caused by: ")
}

/// The first level named as `[INFO]`, `[main/INFO]` or ` INFO ` at the start of a line.
fn level_of(line: &str) -> Option<u8> {
    let head = &line.as_bytes()[..line.len().min(160)];
    head.iter().enumerate().filter(|(_, b)| matches!(b, b'/' | b'[' | b' ')).find_map(|(i, before)| {
        let after = &head[i + 1..];
        LEVELS.iter().find(|(name, _)| {
            after.starts_with(name.as_bytes()) && matches!((before, after.get(name.len())), (b'/' | b'[', Some(b']')) | (b' ', Some(b' ')))
        })
    }).map(|l| l.1)
}

/// Without Minecraft's and the terminal's colour codes and control characters, tabs as spaces, not endlessly long.
fn clean(line: &str) -> String {
    let mut out = String::with_capacity(line.len().min(MAX_CHARS));
    let mut chars = line.chars();
    let mut n = 0;
    while let Some(c) = chars.next() {
        match c {
            '§' => {
                chars.next();
            }
            '\u{1b}' => {
                chars.by_ref().find(|c| c.is_ascii_alphabetic());
            }
            '\t' => {
                out.push_str("    ");
                n += 4;
            }
            c if c.is_control() => {}
            c => {
                out.push(c);
                n += 1;
            }
        }
        if n >= MAX_CHARS {
            out.push('…');
            break;
        }
    }
    out
}

// ------------------------------------------------------------------------------------------------ writing

fn now() -> i64 {
    crate::game::stats::now_millis() as i64
}

fn clock() -> String {
    let (_, _, _, h, m, s) = crate::crash::local_now();
    format!("{h:02}:{m:02}:{s:02}")
}

/// A new start of an instance; the number of its log.
pub fn begin(instance: &str) -> u64 {
    live().begin(instance, now())
}

/// A step of the start, the running game or its end.
pub fn event(id: u64, e: &PlayEvent) {
    live().event(id, e, now(), &clock());
}

/// A line of the game's output (already masked).
pub fn output(id: u64, line: &str) {
    live().output(id, line, &clock());
}

/// Log target of the launcher log that feeds the live log.
pub fn log_target() -> tauri_plugin_log::Target {
    let dispatch = tauri_plugin_log::fern::Dispatch::new().chain(tauri_plugin_log::fern::Output::call(|record| {
        let level = match record.level() {
            log::Level::Error => ERROR,
            log::Level::Warn => WARN,
            log::Level::Info => INFO,
            _ => DEBUG,
        };
        let text = record.args().to_string();
        let mut live = live();
        text.lines().for_each(|l| live.launcher.push(Line(level, clean(l))));
    }));
    tauri_plugin_log::Target::new(tauri_plugin_log::TargetKind::Dispatch(dispatch))
}

// ------------------------------------------------------------------------------------------------ commands

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Chunk {
    /// Every start that is kept, the oldest first.
    sessions: Vec<Session>,
    lines: Vec<Line>,
    /// Pass back as `from` for the next lines.
    next: u64,
    /// The view starts over with `lines`.
    reset: bool,
    file: Option<String>,
}

/// The launcher's log file (logs/launcher-tauri.log of the launcher folder).
pub(crate) fn launcher_log(state: &AppState) -> PathBuf {
    state.paths.logs().join("launcher-tauri.log")
}

/// All starts and the lines of one log (0 = the launcher) from number `from` on.
#[tauri::command(async)]
pub fn live_log(state: State<'_, AppState>, session: u64, from: u64) -> Chunk {
    let mut chunk = {
        let live = live();
        let entry = live.entries.iter().find(|e| e.session.id == session);
        let (lines, next, reset) = match entry {
            Some(e) => e.buffer.since(from),
            None if session == LAUNCHER => live.launcher.since(from),
            None => (Vec::new(), 0, true),
        };
        Chunk { sessions: live.entries.iter().map(|e| e.session.clone()).collect(), lines, next, reset, file: entry.and_then(|e| e.session.file.clone()) }
    };
    if session == LAUNCHER {
        chunk.file = Some(launcher_log(&state).display().to_string());
    }
    for g in state.game.running() {
        if let Some(s) = chunk.sessions.iter_mut().find(|s| s.pid == Some(g.pid) && s.ended.is_none()) {
            s.place = crate::discord::place(&g.status_file);
        }
    }
    chunk
}

/// Opens the folder with the log file.
#[tauri::command(async)]
pub fn live_log_folder(state: State<'_, AppState>, session: u64) -> Result<(), UiError> {
    let file = live().entry(session).and_then(|e| e.session.file.clone()).map(PathBuf::from).unwrap_or_else(|| launcher_log(&state));
    let dir = file.parent().map(Path::to_path_buf).ok_or_else(|| GameError::tech("no folder"))?;
    crate::diagnostics::open_dir(&dir)
}

// ------------------------------------------------------------------------------------------------ older logs

/// Older logs offered per instance, the newest first.
const MAX_OLD: usize = 200;
/// Unpacked bytes read of one: the end of a longer log is not shown.
const MAX_OLD_BYTES: u64 = 256 * 1024 * 1024;

/// A log file Minecraft wrote in an earlier run.
#[derive(Serialize)]
pub struct OldLog {
    name: String,
    /// Epoch milliseconds of the last line.
    written: i64,
}

fn old_name(name: &str) -> bool {
    name == "latest.log" || crate::storage::archived_log(name)
}

fn list_old(logs: &Path) -> Vec<OldLog> {
    let Ok(files) = std::fs::read_dir(logs) else { return Vec::new() };
    let mut out: Vec<OldLog> = files
        .flatten()
        .filter_map(|f| {
            let name = f.file_name().into_string().ok().filter(|n| old_name(n))?;
            let meta = f.metadata().ok().filter(|m| m.is_file() && m.len() > 0)?;
            let written = meta.modified().ok()?.duration_since(std::time::UNIX_EPOCH).ok()?.as_millis() as i64;
            Some(OldLog { name, written })
        })
        .collect();
    out.sort_by(|a, b| b.written.cmp(&a.written));
    out.truncate(MAX_OLD);
    out
}

/// The last lines of an older log, tokens masked like in the live log.
fn read_old(logs: &Path, name: &str) -> std::io::Result<Vec<Line>> {
    if !old_name(name) {
        return Err(std::io::ErrorKind::InvalidInput.into());
    }
    let file = std::fs::File::open(logs.join(name))?;
    let raw: Box<dyn Read> = if name.ends_with(".gz") { Box::new(flate2::read::MultiGzDecoder::new(file)) } else { Box::new(file) };
    let mut raw = BufReader::new(raw.take(MAX_OLD_BYTES));
    let mut last: VecDeque<Vec<u8>> = VecDeque::new();
    let mut line = Vec::new();
    // a file cut off in the middle shows what is there
    while raw.read_until(b'\n', &mut line).or_else(|e| if last.is_empty() { Err(e) } else { Ok(0) })? > 0 {
        last.push_back(line);
        // the buffer of a line that leaves is used again
        line = if last.len() > MAX_LINES { last.pop_front().unwrap_or_default() } else { Vec::new() };
        line.clear();
    }
    let redactor = crate::game::process::Redactor::new(Vec::new());
    let (mut out, mut parser) = (Vec::with_capacity(last.len()), Parser::default());
    for line in last {
        parser.feed(redactor.redact(String::from_utf8_lossy(&line).trim_end()).as_str(), "", &mut |l| out.push(l));
    }
    Ok(out)
}

/// The older logs of an instance.
#[tauri::command(async)]
pub fn old_logs(state: State<'_, AppState>, instance: String) -> Result<Vec<OldLog>, UiError> {
    Ok(list_old(&state.game.instance_game_dir(&instance)?.join("logs")))
}

/// Opens the folder with them.
#[tauri::command(async)]
pub fn old_logs_folder(state: State<'_, AppState>, instance: String) -> Result<(), UiError> {
    crate::diagnostics::open_dir(&state.game.instance_game_dir(&instance)?.join("logs"))
}

/// One of them.
#[tauri::command(async)]
pub fn old_log(state: State<'_, AppState>, instance: String, name: String) -> Result<Vec<Line>, UiError> {
    let logs = state.game.instance_game_dir(&instance)?.join("logs");
    Ok(read_old(&logs, &name).map_err(GameError::from)?)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn read(lines: &[&str]) -> Vec<Line> {
        let mut out = Vec::new();
        let mut p = Parser::default();
        lines.iter().for_each(|l| p.feed(l, "12:00:00", &mut |l| out.push(l)));
        out
    }

    fn line(level: u8, text: &str) -> Line {
        Line(level, text.into())
    }

    #[test]
    fn minecrafts_xml_becomes_lines() {
        let lines = read(&[
            r#"  <log4j:Event logger="net.minecraft.client.Minecraft" timestamp="1797625543577" level="INFO" thread="Render thread">"#,
            "    <log4j:Message><![CDATA[Setting user: Steve]]></log4j:Message>",
            "  </log4j:Event>",
            r#"  <log4j:Event logger="" timestamp="1" level="ERROR" thread="Worker &lt;1&gt;">"#,
            "    <log4j:Message><![CDATA[Failed:",
            "\t- a mod]]></log4j:Message>",
            "    <log4j:Throwable><![CDATA[java.io.IOException: gone",
            "\tat a.B.c(B.java:1)",
            "]]></log4j:Throwable>",
            "  </log4j:Event>",
            "plain",
        ]);
        assert_eq!(
            lines,
            [
                line(INFO, "[12:00:00] [Render thread/INFO] [Minecraft]: Setting user: Steve"),
                line(ERROR, "[12:00:00] [Worker <1>/ERROR]: Failed:"),
                line(ERROR, "    - a mod"),
                line(ERROR, "java.io.IOException: gone"),
                line(ERROR, "    at a.B.c(B.java:1)"),
                line(INFO, "plain"),
            ]
        );
    }

    #[test]
    fn broken_and_mixed_xml_loses_nothing() {
        let lines = read(&[
            r#"<log4j:Event logger="a" level="WARN" thread="t">"#,
            "from the error output",
            r#"<log4j:Event logger="b" level="INFO" thread="t"><log4j:Message><![CDATA[in one line]]></log4j:Message></log4j:Event>"#,
            "after it",
            "<log4j:Event without an end",
        ]);
        assert_eq!(
            lines,
            [
                line(INFO, "from the error output"),
                line(INFO, "[12:00:00] [t/INFO] [b]: in one line"),
                line(INFO, "after it"),
                line(INFO, "<log4j:Event without an end"),
            ]
        );
    }

    #[test]
    fn levels_of_plain_lines() {
        let lines = read(&[
            "[15:00:12] [mixin/INFO] an ERROR in the text",
            "2026-12-25T14:00:15Z main WARN Error parsing URI",
            "[15:00:12] [main/FATAL]: end",
            "\tat a.B.c(B.java:1)",
            "Caused by: java.lang.Error",
            "[INFORMATION] of no level",
            "Exception in thread \"main\" java.lang.Error",
            "ü [ERROR",
        ]);
        assert_eq!(lines.iter().map(|l| l.0).collect::<Vec<_>>(), [INFO, WARN, ERROR, ERROR, ERROR, INFO, ERROR, INFO]);
    }

    #[test]
    fn colour_codes_and_endless_lines_are_cut() {
        assert_eq!(clean("§aHello §lWorld§r\u{1b}[31m!\u{1b}[0m\r"), "Hello World!");
        assert_eq!(clean("§"), "");
        assert_eq!(clean(&"ä".repeat(MAX_CHARS * 2)).chars().count(), MAX_CHARS + 1);
    }

    #[test]
    fn buffer_keeps_the_newest_lines() {
        let mut b = Buffer::default();
        (0..MAX_LINES + 10).for_each(|i| b.push(line(INFO, &i.to_string())));
        let (lines, next, reset) = b.since(0);
        assert_eq!((lines.len(), next, reset, lines[0].1.as_str()), (MAX_LINES, MAX_LINES as u64 + 10, true, "10"));
        assert_eq!(b.since(next), (vec![], next, false));
        assert_eq!(b.since(next - 1).0.len(), 1);
        // a number of another log
        assert!(b.since(next + 1).2);
    }

    #[test]
    fn each_start_has_its_own_log() {
        let mut l = Live::default();
        let (a, b) = (l.begin("26.1", 1), l.begin("26.1", 2));
        let step = |state, stage: &str| PlayEvent { state, stage: stage.into(), ..Default::default() };
        l.event(a, &step("preparing", "Files"), 3, "t");
        l.event(a, &PlayEvent { detail: "3/9".into(), ..step("preparing", "Files") }, 3, "t");
        l.event(a, &PlayEvent { pid: Some(7), output_log: Some("x.log".into()), ..step("running", "Runs") }, 3, "t");
        l.output(a, "hello", "t");
        l.output(b, "other", "t");
        l.output(99, "nobody", "t");
        let e = l.entry(a).unwrap();
        // a step appears once, however often its progress is reported
        assert_eq!(Vec::from(e.buffer.lines.clone()), [line(STEP, "[t] Files"), line(STEP, "[t] Runs"), line(INFO, "hello")]);
        assert_eq!((e.session.pid, e.session.ended, e.session.file.as_deref()), (Some(7), None, Some("x.log")));
        l.event(a, &PlayEvent { exit_code: Some(1), ..step("exited", "Ended") }, 9, "t");
        let e = l.entry(a).unwrap();
        assert_eq!((e.session.pid, e.session.exit_code, e.session.ended), (Some(7), Some(1), Some(9)));
        assert_eq!(l.entry(b).unwrap().buffer.lines.len(), 1);
    }

    #[test]
    fn a_failed_start_says_why() {
        let mut l = Live::default();
        let id = l.begin("x", 1);
        l.event(id, &PlayEvent { state: "failed", error: Some(("error.plain".into(), vec!["x".into()])), ..Default::default() }, 2, "t");
        let e = l.entry(id).unwrap();
        assert_eq!(e.session.ended, Some(2));
        assert!(e.buffer.lines[0].0 == ERROR && e.buffer.lines[0].1.contains('x'));
        let id = l.begin("x", 3);
        l.event(id, &PlayEvent { state: "cancelled", stage: "Cancelled.".into(), ..Default::default() }, 4, "t");
        let e = l.entry(id).unwrap();
        assert_eq!((e.session.ended, e.buffer.lines[0].0), (Some(4), STEP), "no error: the player wanted it");
    }

    #[test]
    fn older_logs_of_an_instance() {
        use std::io::Write;
        let d = tempfile::tempdir().unwrap();
        assert!(list_old(d.path()).is_empty());
        for n in ["latest.log", "debug.log", "2026-12-01-1.log", "options.txt"] {
            std::fs::write(d.path().join(n), "[12:00:00] [main/WARN]: old\n\tat a.B\n").unwrap();
        }
        let mut gz = flate2::write::GzEncoder::new(std::fs::File::create(d.path().join("2026-12-02-1.log.gz")).unwrap(), Default::default());
        for i in 0..MAX_LINES + 10 {
            writeln!(gz, "[12:00:00] [main/INFO]: line {i} --accessToken secretsecret").unwrap();
        }
        gz.finish().unwrap();
        let mut names: Vec<String> = list_old(d.path()).into_iter().map(|l| l.name).collect();
        names.sort();
        assert_eq!(names, ["2026-12-01-1.log", "2026-12-02-1.log.gz", "latest.log"]);
        let lines = read_old(d.path(), "2026-12-02-1.log.gz").unwrap();
        assert_eq!(lines.len(), MAX_LINES);
        assert_eq!(lines[0], line(INFO, "[12:00:00] [main/INFO]: line 10 --accessToken <redacted>"));
        assert_eq!(read_old(d.path(), "latest.log").unwrap()[1], line(WARN, "    at a.B"));
        for bad in ["../latest.log", "debug.log", "options.txt", "2026-12-09-1.log"] {
            assert!(read_old(d.path(), bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn running_games_keep_their_log() {
        let mut l = Live::default();
        let ids: Vec<u64> = (0..MAX_SESSIONS).map(|i| l.begin("x", i as i64)).collect();
        l.event(ids[2], &PlayEvent { state: "exited", ..Default::default() }, 5, "t");
        l.begin("x", 6);
        assert!(l.entry(ids[2]).is_none() && l.entry(ids[0]).is_some());
        assert_eq!(l.entries.len(), MAX_SESSIONS);
        l.begin("x", 7);
        assert_eq!(l.entries.len(), MAX_SESSIONS + 1);
    }
}
