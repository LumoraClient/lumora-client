//! Abstürze (stage 5), port of the Java launcher's crash package (`CrashReports`, `CrashReportParser`, `CulpritFinder`,
//! `CrashAnalyzer`, `CrashDiagnosis`): Minecraft's own crash reports (`<game folder>/crash-reports/*.txt`) and the
//! launcher's records for games that ended with an error code without one (`lumora-exit-*.txt`, the masked end of the
//! game output), the mod that most likely caused it, known problems with advice, a plain-language analysis with the
//! fix the launcher can do itself, and a shareable, anonymized text / diagnostics zip. Everything works offline.

use std::collections::{HashMap, HashSet};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;
use std::time::{SystemTime, UNIX_EPOCH};

use regex::Regex;
use serde::Serialize;

use crate::i18n::t;

pub const LAUNCHER_PREFIX: &str = "lumora-exit-";
const MAX_READ: u64 = 512 * 1024;
const OUTPUT_TAIL_LINES: usize = 300;
const MAX_JAR_ENTRIES: usize = 200_000;

/// A mod that probably caused the crash.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Suspect {
    pub mod_id: String,
    pub name: String,
    /// The jar in mods/ (None if not found there).
    pub file: Option<PathBuf>,
    pub reason: String,
    pub score: i32,
    /// "core" (part of Lumora: a repair helps) or "user" (the player's own mod: can be disabled).
    pub kind: &'static str,
}

#[derive(Clone, Debug, Serialize)]
pub struct Hint {
    pub title: String,
    pub advice: String,
}

/// One crash of one instance, for the crash page.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Report {
    pub instance: String,
    pub file: PathBuf,
    pub file_name: String,
    /// Written by the launcher (game ended with an error code but left no crash report).
    pub launcher: bool,
    /// Epoch milliseconds.
    pub time: i64,
    pub description: String,
    pub exception: Option<String>,
    pub exit_code: Option<i32>,
    pub suspects: Vec<Suspect>,
    pub hints: Vec<Hint>,
}

/// An instance whose crash reports are listed.
pub struct Target {
    pub key: String,
    pub name: String,
    pub minecraft_version: String,
    pub game_dir: PathBuf,
    /// Jar file names that belong to Lumora itself (a repair restores them).
    pub core_files: HashSet<String>,
}

// ------------------------------------------------------------------------------------------------ list / read

/// All crashes of these instances, newest first. Instances sharing a game folder list its reports once, under the
/// first of them. Reads mod jars: call off the UI thread.
pub fn list(targets: &[Target]) -> Vec<Report> {
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for tg in targets {
        let dir = tg.game_dir.join("crash-reports");
        let norm = std::fs::canonicalize(&dir).unwrap_or_else(|_| dir.clone());
        if !seen.insert(norm) || !dir.is_dir() {
            continue;
        }
        let Ok(entries) = std::fs::read_dir(&dir) else { continue };
        let files: Vec<PathBuf> = entries.flatten().map(|e| e.path()).filter(|p| p.extension().is_some_and(|x| x == "txt")).collect();
        let mut index: Option<Vec<ModInfo>> = None;
        for f in files {
            let mods = index.get_or_insert_with(|| index_mods(&tg.game_dir.join("mods")));
            match read(tg, &f, mods) {
                Ok(r) => out.push(r),
                Err(e) => log::warn!("Could not read crash report {}: {e}", f.display()),
            }
        }
    }
    out.sort_by_key(|r| std::cmp::Reverse(r.time));
    out
}

/// One report, e.g. right after a crash.
pub fn load(target: &Target, file: &Path) -> std::io::Result<Report> {
    read(target, file, &index_mods(&target.game_dir.join("mods")))
}

fn read(tg: &Target, file: &Path, mods: &[ModInfo]) -> std::io::Result<Report> {
    let text = read_head(file, MAX_READ)?;
    let file_name = file.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    let launcher = file_name.starts_with(LAUNCHER_PREFIX);
    let p = parse(&text);
    let time = p.time.unwrap_or_else(|| std::fs::metadata(file).and_then(|m| m.modified()).map(millis).unwrap_or(0));
    static EXIT_CODE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?m)^Exit code: (-?\d+)\r?$").expect("valid regex"));
    let exit_code = EXIT_CODE.captures(&text).and_then(|c| c[1].parse().ok());
    let description = p.description.unwrap_or_else(|| t(if launcher { "crash.desc.no_report" } else { "crash.desc.unknown" }, &[]));
    let mut suspects = find_culprits(&text, mods);
    for s in &mut suspects {
        let core = s.file.as_ref().and_then(|f| f.file_name()).is_some_and(|n| tg.core_files.contains(&*n.to_string_lossy()));
        s.kind = if core { "core" } else { "user" };
    }
    Ok(Report {
        instance: tg.key.clone(),
        file: file.to_path_buf(),
        file_name,
        launcher,
        time,
        description,
        exception: p.exception,
        exit_code,
        suspects,
        hints: hints(&text),
    })
}

fn read_head(file: &Path, max: u64) -> std::io::Result<String> {
    let mut buf = Vec::new();
    std::fs::File::open(file)?.take(max).read_to_end(&mut buf)?;
    Ok(String::from_utf8_lossy(&buf).into_owned())
}

/// The last `lines` lines of a text file (at most the last 2 MB are read).
fn tail(file: &Path, lines: usize) -> Vec<String> {
    let Ok(all) = std::fs::read(file) else { return Vec::new() };
    let from = all.len().saturating_sub(2 * 1024 * 1024);
    let text = String::from_utf8_lossy(&all[from..]);
    let l: Vec<String> = text.lines().map(str::to_string).collect();
    l[l.len().saturating_sub(lines)..].to_vec()
}

fn millis(t: SystemTime) -> i64 {
    t.duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

// ------------------------------------------------------------------------------------------------ parser

struct Parsed {
    time: Option<i64>,
    description: Option<String>,
    exception: Option<String>,
}

fn parse(text: &str) -> Parsed {
    let lines: Vec<&str> = text.lines().take(4000).collect();
    let (mut time, mut description, mut exception) = (None, None, None);
    for (i, raw) in lines.iter().enumerate() {
        let l = raw.trim();
        if time.is_none() && l.starts_with("Time: ") {
            time = parse_time(l[6..].trim());
        } else if description.is_none() && l.starts_with("Description: ") {
            description = Some(l[13..].trim().to_string());
            // Minecraft puts the exception right after a blank line following the description
            exception = lines[i + 1..lines.len().min(i + 6)].iter().map(|c| c.trim()).find(|c| !c.is_empty() && looks_like_exception(c)).map(str::to_string);
        }
    }
    if exception.is_none() {
        // launcher records / plain logs: last "Caused by" or first exception-looking line wins
        for raw in &lines {
            let l = raw.trim();
            if let Some(idx) = l.find("Caused by: ") {
                exception = Some(l[idx + 11..].to_string());
            } else if exception.is_none() && looks_like_exception(l) && !l.starts_with("at ") {
                exception = Some(l.to_string());
            }
        }
    }
    let exception = exception.map(|e| if e.chars().count() > 300 { e.chars().take(297).collect::<String>() + "…" } else { e });
    Parsed { time, description, exception }
}

fn looks_like_exception(l: &str) -> bool {
    static HEAD: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^(?:[a-z][\w$]*\.)+[A-Z][\w$]*(?:Exception|Error|Throwable)$").expect("valid regex"));
    let head = l.split(':').next().unwrap_or(l);
    HEAD.is_match(head) || l.starts_with("Exception in thread")
}

/// "2025-01-02 13:45:12[.123]" and "1/2/25, 1:45 PM" (local time), or an ISO instant ("…Z", launcher records).
fn parse_time(s: &str) -> Option<i64> {
    static ISO: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.\d+)?Z$").expect("valid regex"));
    static LOCAL: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^(\d{4})-(\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})(?:\.\d{3})?$").expect("valid regex"));
    static US: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(\d{1,2})/(\d{1,2})/(\d{2}), (\d{1,2}):(\d{2}) ([AP]M)$").expect("valid regex"));
    let n = |c: &regex::Captures, i: usize| c[i].parse::<i64>().unwrap_or(0);
    if let Some(c) = ISO.captures(s) {
        return Some(epoch_utc(n(&c, 1), n(&c, 2), n(&c, 3), n(&c, 4), n(&c, 5), n(&c, 6)) * 1000);
    }
    if let Some(c) = LOCAL.captures(s) {
        return local_to_epoch(n(&c, 1), n(&c, 2), n(&c, 3), n(&c, 4), n(&c, 5), n(&c, 6));
    }
    if let Some(c) = US.captures(s) {
        let hour = n(&c, 4) % 12 + if &c[6] == "PM" { 12 } else { 0 };
        return local_to_epoch(2000 + n(&c, 3), n(&c, 1), n(&c, 2), hour, n(&c, 5), 0);
    }
    None
}

/// Days since 1970-01-01 of a proleptic Gregorian date (Howard Hinnant's algorithm).
fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let mp = (m + 9) % 12;
    let doy = (153 * mp + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

fn epoch_utc(y: i64, mo: i64, d: i64, h: i64, mi: i64, s: i64) -> i64 {
    days_from_civil(y, mo, d) * 86_400 + h * 3600 + mi * 60 + s
}

/// Civil date and time (UTC) of epoch seconds.
fn civil(secs: i64) -> (i64, i64, i64, i64, i64, i64) {
    let (days, rem) = (secs.div_euclid(86_400), secs.rem_euclid(86_400));
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (yoe + era * 400 + i64::from(m <= 2), m, d, rem / 3600, rem % 3600 / 60, rem % 60)
}

/// Epoch milliseconds of a local date and time (with the time zone rules of that date, incl. DST).
fn local_to_epoch(y: i64, mo: i64, d: i64, h: i64, mi: i64, s: i64) -> Option<i64> {
    if !(1..=12).contains(&mo) || !(1..=31).contains(&d) || h > 23 || mi > 59 || s > 60 {
        return None;
    }
    #[cfg(windows)]
    {
        use windows::Win32::Foundation::SYSTEMTIME;
        use windows::Win32::System::Time::TzSpecificLocalTimeToSystemTime;
        let local = SYSTEMTIME {
            wYear: y as u16,
            wMonth: mo as u16,
            wDayOfWeek: 0,
            wDay: d as u16,
            wHour: h as u16,
            wMinute: mi as u16,
            wSecond: s as u16,
            wMilliseconds: 0,
        };
        let mut utc = SYSTEMTIME::default();
        // SAFETY: both structs live for the call; None = the current time zone
        if unsafe { TzSpecificLocalTimeToSystemTime(None, &local, &mut utc) }.is_ok() {
            let u = |v: u16| i64::from(v);
            return Some(epoch_utc(u(utc.wYear), u(utc.wMonth), u(utc.wDay), u(utc.wHour), u(utc.wMinute), u(utc.wSecond)) * 1000);
        }
        None
    }
    #[cfg(unix)]
    {
        // SAFETY: all zeros is a valid tm; mktime reads and corrects it during the call
        let mut tm: libc::tm = unsafe { std::mem::zeroed() };
        tm.tm_year = i32::try_from(y - 1900).ok()?;
        (tm.tm_mon, tm.tm_mday, tm.tm_hour, tm.tm_min, tm.tm_sec) = (mo as i32 - 1, d as i32, h as i32, mi as i32, s as i32);
        tm.tm_isdst = -1; // the rules of that date decide
        let secs = unsafe { libc::mktime(&mut tm) };
        (secs != -1).then_some(secs * 1000)
    }
}

/// Year, month, day, hour, minute and second of now in local time.
pub(crate) fn local_now() -> (i64, i64, i64, i64, i64, i64) {
    #[cfg(windows)]
    {
        use windows::Win32::System::SystemInformation::GetLocalTime;
        // SAFETY: plain call without arguments
        let t = unsafe { GetLocalTime() };
        let n = |v: u16| i64::from(v);
        (n(t.wYear), n(t.wMonth), n(t.wDay), n(t.wHour), n(t.wMinute), n(t.wSecond))
    }
    #[cfg(unix)]
    {
        let now = millis(SystemTime::now()) / 1000;
        // SAFETY: all zeros is a valid tm; both pointers are valid for the call
        let mut tm: libc::tm = unsafe { std::mem::zeroed() };
        if unsafe { libc::localtime_r(&now, &mut tm) }.is_null() {
            return civil(now);
        }
        let n = |v: i32| i64::from(v);
        (n(tm.tm_year) + 1900, n(tm.tm_mon) + 1, n(tm.tm_mday), n(tm.tm_hour), n(tm.tm_min), n(tm.tm_sec))
    }
}

/// yyyy-MM-dd_HH.mm.ss in local time (file names of launcher records).
pub(crate) fn local_file_stamp() -> String {
    let (y, m, d, h, mi, s) = local_now();
    format!("{y:04}-{m:02}-{d:02}_{h:02}.{mi:02}.{s:02}")
}

fn iso_now() -> String {
    let (y, m, d, h, mi, s) = civil(millis(SystemTime::now()) / 1000);
    format!("{y:04}-{m:02}-{d:02}T{h:02}:{mi:02}:{s:02}Z")
}

// ------------------------------------------------------------------------------------------------ culprits

struct ModInfo {
    id: String,
    name: String,
    version: String,
    file: PathBuf,
    mixin_configs: HashSet<String>,
    packages: HashSet<String>,
}

const IGNORED: &[&str] = &[
    "java.", "javax.", "jdk.", "sun.", "com.sun.", "net.minecraft.", "com.mojang.", "net.fabricmc.loader.", "org.spongepowered.",
    "com.llamalad7.mixinextras.", "org.lwjgl.", "io.netty.", "com.google.", "org.apache.", "it.unimi.", "org.slf4j.", "org.objectweb.",
];

/// Guesses which mod caused a crash, read-only from the outside: mixin configs named in the report (strong signal),
/// stack frames whose class belongs to a mod's packages (weighted by how high up they are) and mod ids named in
/// Fabric Loader's error messages. Minecraft, Java, Loader and Mixin frames are ignored. A hint, not a proof.
fn find_culprits(report: &str, mods: &[ModInfo]) -> Vec<Suspect> {
    static FRAME: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?m)^\s*at\s+(?:[\w.\-]+//)?([\w$.]+)\.[\w$<>]+\(").expect("valid regex"));
    static MIXIN_CONFIG: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"([\w.\-]+\.json)").expect("valid regex"));
    static LOADER_MOD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[Mm]od '([^']+)' \(([a-z0-9_\-]+)\)").expect("valid regex"));
    let mut order: Vec<String> = Vec::new();
    let mut score: HashMap<String, i32> = HashMap::new();
    let mut reason: HashMap<String, String> = HashMap::new();
    let mut add = |order: &mut Vec<String>, id: &str, s: i32| {
        if !score.contains_key(id) {
            order.push(id.to_string());
        }
        *score.entry(id.to_string()).or_insert(0) += s;
    };
    let lower = report.to_lowercase();
    // 1) mixin configs named anywhere in the report
    let configs: HashSet<String> = MIXIN_CONFIG.captures_iter(report).map(|c| c[1].to_lowercase()).collect();
    if lower.contains("mixin") {
        for m in mods {
            for cfg in &m.mixin_configs {
                if configs.contains(&cfg.to_lowercase()) {
                    add(&mut order, &m.id, 60);
                    reason.insert(m.id.clone(), t("crash.culprit.mixin", &[cfg]));
                }
            }
        }
    }
    // 2) stack frames, the topmost ones count most
    let mut frames: HashMap<String, usize> = HashMap::new();
    for (position, c) in FRAME.captures_iter(report).take(400).enumerate() {
        let cls = &c[1];
        if IGNORED.iter().any(|p| cls.starts_with(p)) {
            continue;
        }
        if let Some(m) = owner(cls, mods) {
            let pos = position + 1;
            add(&mut order, &m.id, if pos <= 10 { 8 } else if pos <= 40 { 3 } else { 1 });
            *frames.entry(m.id.clone()).or_insert(0) += 1;
        }
    }
    for (id, n) in frames {
        reason.entry(id).or_insert_with(|| t(if n == 1 { "crash.culprit.frames.one" } else { "crash.culprit.frames.other" }, &[&n.to_string()]));
    }
    // 3) Fabric Loader dependency/format errors name the mod directly
    for c in LOADER_MOD.captures_iter(report) {
        let id = &c[2];
        if mods.iter().any(|m| m.id == id) {
            add(&mut order, id, 40);
            reason.insert(id.to_string(), t("crash.culprit.fabric", &[]));
        }
    }
    let mut out: Vec<Suspect> = order
        .iter()
        .filter_map(|id| {
            let s = score[id];
            let m = mods.iter().find(|m| &m.id == id)?;
            (s >= 3).then(|| Suspect {
                mod_id: id.clone(),
                name: m.name.clone(),
                file: Some(m.file.clone()),
                reason: reason.get(id).cloned().unwrap_or_default(),
                score: s,
                kind: "user",
            })
        })
        .collect();
    out.sort_by_key(|s| std::cmp::Reverse(s.score));
    out.truncate(3);
    out
}

/// The mod whose packages contain this class (longest matching package wins).
fn owner<'a>(class: &str, mods: &'a [ModInfo]) -> Option<&'a ModInfo> {
    let mut best: Option<(&ModInfo, usize)> = None;
    for m in mods {
        for p in &m.packages {
            if class.starts_with(p.as_str()) && class[p.len()..].starts_with('.') && best.is_none_or(|(_, l)| p.len() > l) {
                best = Some((m, p.len()));
            }
        }
    }
    best.map(|(m, _)| m)
}

/// All Fabric mods in the folder (enabled jars only); unreadable jars are skipped. Packages claimed by several jars
/// say nothing about the culprit and are dropped.
fn index_mods(dir: &Path) -> Vec<ModInfo> {
    let Ok(entries) = std::fs::read_dir(dir) else { return Vec::new() };
    let mut out: Vec<ModInfo> =
        entries.flatten().map(|e| e.path()).filter(|p| p.extension().is_some_and(|x| x == "jar")).filter_map(|p| read_mod(&p, true)).collect();
    let mut owners: HashMap<String, usize> = HashMap::new();
    for m in &out {
        for p in &m.packages {
            *owners.entry(p.clone()).or_insert(0) += 1;
        }
    }
    for m in &mut out {
        m.packages.retain(|p| owners.get(p) == Some(&1));
    }
    out
}

fn read_mod(jar: &Path, with_packages: bool) -> Option<ModInfo> {
    let mut zip = zip::ZipArchive::new(std::fs::File::open(jar).ok()?).ok()?;
    let json: serde_json::Value = {
        let mut entry = zip.by_name("fabric.mod.json").ok()?;
        let mut buf = Vec::new();
        (&mut entry).take(1024 * 1024).read_to_end(&mut buf).ok()?;
        serde_json::from_slice(&buf).ok()?
    };
    let id = json.get("id")?.as_str()?.to_string();
    let name = json.get("name").and_then(|v| v.as_str()).unwrap_or(&id).to_string();
    let version = json.get("version").and_then(|v| v.as_str()).unwrap_or("").to_string();
    let mixin_configs = json
        .get("mixins")
        .and_then(|v| v.as_array())
        .map(|a| a.iter().filter_map(|e| e.as_str().or_else(|| e.get("config").and_then(|c| c.as_str()))).map(str::to_string).collect())
        .unwrap_or_default();
    let mut packages = HashSet::new();
    if with_packages {
        // class packages, shortened to at most 4 segments (e.g. net.caffeinemc.mods.sodium)
        for name in zip.file_names().take(MAX_JAR_ENTRIES).flatten() {
            if !name.ends_with(".class") || name.starts_with("META-INF/") {
                continue;
            }
            let Some(slash) = name.rfind('/') else { continue };
            let parts: Vec<&str> = name[..slash].split('/').take(4).collect();
            if parts.len() >= 2 {
                packages.insert(parts.join("."));
            }
        }
    }
    Some(ModInfo { id, name, version, file: jar.to_path_buf(), mixin_configs, packages })
}

// ------------------------------------------------------------------------------------------------ hints

/// Common failure signatures turned into actionable hints (CrashAnalyzer).
pub fn hints(text: &str) -> Vec<Hint> {
    let l = text.to_lowercase();
    let mut out = Vec::new();
    let mut hint = |key: &str| out.push(Hint { title: t(key, &[]), advice: t(&format!("{key}.text"), &[]) });
    if l.contains("incompatible mods found") || l.contains("incompatible mod set") || l.contains("net.fabricmc.loader.impl.formaterror") {
        hint("crash.hint.incompatible");
    }
    if l.contains("java.lang.outofmemoryerror") {
        hint("crash.hint.memory");
    }
    if l.contains("mixin apply failed") || l.contains("mixintransformererror") {
        hint("crash.hint.mixin");
    }
    if l.contains("glfw error 65542") || l.contains("wgl: the driver does not appear to support opengl") {
        hint("crash.hint.opengl");
    }
    if l.contains("invalid session") || l.contains("failed to verify username") {
        hint("crash.hint.session");
    }
    out
}

// ------------------------------------------------------------------------------------------------ exit records

/// Called when the game ended with an error code and Minecraft wrote no crash report: keeps the masked end of the
/// game output as the launcher's own record, so the crash appears on the crash page. Returns that file.
pub fn record_exit(game_dir: &Path, instance: &str, exit_code: i32, output_log: &Path) -> std::io::Result<PathBuf> {
    let dir = game_dir.join("crash-reports");
    std::fs::create_dir_all(&dir)?;
    let file = crate::fsutil::resolve_inside(&dir, &format!("{LAUNCHER_PREFIX}{}.txt", local_file_stamp()))?;
    let tail = tail(output_log, OUTPUT_TAIL_LINES);
    let code = exit_code.to_string();
    let mut s = t("crash.record.header", &[]);
    s.push_str(&format!("Time: {}\n", iso_now()));
    s.push_str(&format!("Description: {}\n", t("crash.record.description", &[&code])));
    s.push_str(&format!("Profile: {instance}\nExit code: {code}\n\n"));
    s.push_str(&t("crash.record.tail", &[&tail.len().to_string()]));
    s.push('\n');
    for l in &tail {
        s.push_str(l);
        s.push('\n');
    }
    // the output log is already masked; masked again in case it came from elsewhere
    let safe = crate::game::process::Redactor::new(Vec::new()).redact(&s);
    crate::fsutil::write_atomically(&file, safe.as_bytes())?;
    Ok(file)
}

// ------------------------------------------------------------------------------------------------ sharing

/// The report as text for a support chat: tokens removed, the user folder and the Windows account name replaced.
pub fn share_text(file: &Path) -> std::io::Result<String> {
    Ok(anonymize(&read_head(file, MAX_READ)?))
}

pub fn anonymize(text: &str) -> String {
    let mut out = crate::game::process::Redactor::new(Vec::new()).redact(text);
    let home = std::env::var("USERPROFILE").or_else(|_| std::env::var("HOME")).unwrap_or_default();
    if home.len() > 3 {
        out = out.replace(&home, "%USERPROFILE%").replace(&home.replace('\\', "/"), "%USERPROFILE%");
        out = out.replace(&home.replace('\\', "\\\\"), "%USERPROFILE%");
    }
    let user = std::env::var("USERNAME").or_else(|_| std::env::var("USER")).unwrap_or_default();
    if user.chars().count() >= 3 {
        if let Ok(re) = Regex::new(&format!(r"(?i)(^|[^\w]){}([^\w]|$)", regex::escape(&user))) {
            // twice: two names next to each other share the separator
            for _ in 0..2 {
                out = re.replace_all(&out, "${1}<user>${2}").into_owned();
            }
        }
    }
    out
}

/// The mods of a game folder for the diagnostics zip: "[x] Name version (file)", disabled ones "[ ]".
fn mod_list(game_dir: &Path) -> String {
    let Ok(entries) = std::fs::read_dir(game_dir.join("mods")) else { return String::new() };
    let mut lines: Vec<String> = entries
        .flatten()
        .map(|e| e.path())
        .filter_map(|p| {
            let name = p.file_name()?.to_string_lossy().into_owned();
            let enabled = name.ends_with(".jar");
            if !enabled && !name.ends_with(".jar.disabled") {
                return None;
            }
            let m = read_mod(&p, false);
            let label = m.map(|m| format!("{} {}", m.name, m.version)).unwrap_or_else(|| name.clone());
            Some(format!("{} {label}  ({name})", if enabled { "[x]" } else { "[ ]" }))
        })
        .collect();
    lines.sort_by_key(|l| l.to_lowercase());
    lines.join("\n")
}

/// Zip for support: the crash report, the end of the game logs and of the launcher log and a summary (instance,
/// suspects, hints, mod list, system check). Everything anonymized; no account data, no settings with IDs.
pub fn write_diagnostics_zip(r: &Report, game_dir: &Path, launcher_log: &Path, system_check: &str, target: &Path) -> std::io::Result<()> {
    let tmp = target.with_extension("zip.part");
    {
        let mut zip = zip::ZipWriter::new(std::fs::File::create(&tmp)?);
        let opts = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
        let mut entry = |name: &str, text: &str| -> std::io::Result<()> {
            zip.start_file(name, opts).map_err(std::io::Error::other)?;
            zip.write_all(text.as_bytes())
        };
        entry(&format!("crash/{}", r.file_name), &anonymize(&read_head(&r.file, MAX_READ)?))?;
        for log in ["latest.log", "lumora-game-output.log"] {
            let p = game_dir.join("logs").join(log);
            if p.is_file() {
                entry(&format!("game/{log}"), &anonymize(&tail(&p, 3000).join("\n")))?;
            }
        }
        if launcher_log.is_file() {
            entry("launcher/launcher.log", &anonymize(&tail(launcher_log, 2000).join("\n")))?;
        }
        let mut s = format!("{}\n\n", t("crash.zip.title", &[]));
        s.push_str(&format!("{} {}\n", t("crash.zip.profile", &[]), r.instance));
        s.push_str(&format!("{} {}\n", t("crash.zip.time", &[]), iso_of(r.time)));
        s.push_str(&format!("{} {}\n", t("crash.zip.description", &[]), r.description));
        s.push_str(&format!("{} {}\n", t("crash.zip.exception", &[]), r.exception.as_deref().unwrap_or("-")));
        for x in &r.suspects {
            s.push_str(&format!("{} {} ({}) - {}\n", t("crash.zip.suspect", &[]), x.name, x.mod_id, x.reason));
        }
        for h in &r.hints {
            s.push_str(&format!("{} {} - {}\n", t("browser.install.note", &[]), h.title, h.advice));
        }
        s.push_str(&format!("\nMods:\n{}\n", mod_list(game_dir)));
        s.push_str(&format!("\n{}:\n{system_check}\n", t("diag.system_check", &[])));
        entry("summary.txt", &anonymize(&s))?;
        zip.finish().map_err(std::io::Error::other)?;
    }
    std::fs::rename(&tmp, target).inspect_err(|_| {
        let _ = std::fs::remove_file(&tmp);
    })
}

fn iso_of(ms: i64) -> String {
    let (y, m, d, h, mi, s) = civil(ms.div_euclid(1000));
    format!("{y:04}-{m:02}-{d:02}T{h:02}:{mi:02}:{s:02}Z")
}

// ------------------------------------------------------------------------------------------------ analysis

/// What the launcher can do about it with one button.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Fix {
    /// more_memory, less_memory, graphics_backend, repair, disable_suspect, sign_in, open_library, none
    pub action: &'static str,
    pub memory_mb: u32,
    pub backend: Option<&'static str>,
    pub suspect: Option<Suspect>,
}

impl Fix {
    fn of(action: &'static str) -> Self {
        Self { action, memory_mb: 0, backend: None, suspect: None }
    }
}

/// "Analysieren": what happened, why, what helps, the line that gave it away and the fix button.
#[derive(Clone, Debug, Serialize)]
pub struct Diagnosis {
    pub key: &'static str,
    pub what: String,
    pub why: String,
    pub steps: Vec<String>,
    pub evidence: String,
    pub fix: Fix,
}

/// Settings the advice depends on.
pub struct Context {
    pub minecraft_version: String,
    pub max_memory_mb: u32,
    pub total_ram_mb: u64,
    pub graphics_backend: String,
}

const GPU_DRIVERS: &[&str] = &[
    "nvoglv64.dll", "nvoglv32.dll", "atio6axx.dll", "atig6pxx.dll", "atioglxx.dll", "amdvlk64.dll", "ig9icd64.dll", "ig8icd64.dll",
    "ig7icd64.dll", "igxelpicd64.dll", "ig75icd64.dll", "nvwgf2umx.dll", "libnvidia", "radeonsi", "iris_dri",
];

/// Reads everything that belongs to the crash (the report, the end of the game output logs, a JVM crash log written
/// within two minutes of it) and diagnoses it.
pub fn analyze(r: &Report, game_dir: &Path, ctx: &Context) -> Diagnosis {
    diagnose(r, &collect(r, game_dir), ctx)
}

fn collect(r: &Report, game_dir: &Path) -> String {
    let mut sb = read_head(&r.file, MAX_READ).unwrap_or_default();
    sb.push('\n');
    if let Ok(entries) = std::fs::read_dir(game_dir.join("logs")) {
        for p in entries.flatten().map(|e| e.path()) {
            if p.file_name().is_some_and(|n| n.to_string_lossy().starts_with("lumora-game-output")) {
                if let Ok(all) = std::fs::read(&p) {
                    sb.push_str(&String::from_utf8_lossy(&all[all.len().saturating_sub(128 * 1024)..]));
                    sb.push('\n');
                }
            }
        }
    }
    if let Ok(entries) = std::fs::read_dir(game_dir) {
        for p in entries.flatten().map(|e| e.path()) {
            let name = p.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
            let near = std::fs::metadata(&p).and_then(|m| m.modified()).map(|m| (millis(m) - r.time).abs() <= 120_000).unwrap_or(false);
            if name.starts_with("hs_err_pid") && name.ends_with(".log") && near {
                sb.push_str(&read_head(&p, 64 * 1024).unwrap_or_default());
                sb.push('\n');
            }
        }
    }
    sb
}

fn diagnose(r: &Report, text: &str, ctx: &Context) -> Diagnosis {
    let suspect = r.suspects.first();
    let own_code = suspect.is_some_and(|s| !s.reason.contains("lumora.mixins.json"));
    let suspect_name = suspect.map(|s| s.name.clone()).unwrap_or_default();
    let disable = || Fix { action: "disable_suspect", memory_mb: 0, backend: None, suspect: suspect.cloned() };
    // the computer itself ran out of memory: less for Minecraft leaves more for the rest
    if let Some(ev) = find(text, &["native memory allocation", "insufficient memory for the java runtime", "could not reserve enough space"]) {
        let half = if ctx.total_ram_mb > 0 { ctx.total_ram_mb / 2 } else { 4096 };
        let less = round_down((i64::from(ctx.max_memory_mb) - 1024).min(half as i64).max(2048));
        let fix = if less < ctx.max_memory_mb { Fix { action: "less_memory", memory_mb: less, backend: None, suspect: None } } else { Fix::of("none") };
        return result("system_memory", ev, fix, &[&gb(less)]);
    }
    if let Some(ev) = find(text, &["java.lang.outofmemoryerror"]) {
        let cap = if ctx.total_ram_mb > 0 { ctx.total_ram_mb * 6 / 10 } else { 8192 } as i64;
        let more = round_down((i64::from(ctx.max_memory_mb) + 2048).max(4096).min(cap.max(2048)));
        let (key, fix) = if more > ctx.max_memory_mb {
            ("memory", Fix { action: "more_memory", memory_mb: more, backend: None, suspect: None })
        } else {
            ("memory_full", Fix::of("none"))
        };
        return result(key, ev, fix, &[&gb(more)]);
    }
    // graphics driver / render backend
    let switchable = crate::game::launch::graphics_backend_supported(&ctx.minecraft_version);
    if let Some(ev) = find(text, &["vk_error", "failed to create vulkan", "vulkan error", "vkcreatedevice", "vulkan device lost"]) {
        if switchable && ctx.graphics_backend != "opengl" {
            return result("vulkan", ev, Fix { action: "graphics_backend", memory_mb: 0, backend: Some("opengl"), suspect: None }, &[]);
        }
    }
    let driver = find(text, GPU_DRIVERS).or_else(|| {
        find(
            text,
            &[
                "glfw error 65542",
                "glfw error 65543",
                "glfw error 65544",
                "pixel format not accelerated",
                "wgl: the driver does not appear to support opengl",
                "no opengl context",
                "couldn't set pixel format",
            ],
        )
    });
    if let Some(ev) = driver {
        if switchable && ctx.graphics_backend != "vulkan" {
            return result("driver_switch", ev, Fix { action: "graphics_backend", memory_mb: 0, backend: Some("vulkan"), suspect: None }, &[]);
        }
        return result("driver", ev, Fix::of("none"), &[]);
    }
    // wrong Java
    if let Some(ev) = find(text, &["unsupportedclassversionerror", "has been compiled by a more recent version of the java runtime"]) {
        return result("java", ev, Fix::of("repair"), &[]);
    }
    // sign-in
    if let Some(ev) = find(text, &["invalid session", "failed to verify username", "not authenticated with minecraft.net"]) {
        return result("session", ev, Fix::of("sign_in"), &[]);
    }
    // damaged or mismatched files
    if let Some(ev) =
        find(text, &["zipexception", "invalid loc header", "zip end header not found", "error in opening zip file", "zip file is empty", "invalid cen header"])
    {
        return result("files", ev, Fix::of("repair"), &[]);
    }
    if let Some(ev) = find(
        text,
        &["nosuchmethoderror", "nosuchfielderror", "noclassdeffounderror", "classnotfoundexception", "incompatibleclasschangeerror", "abstractmethoderror"],
    ) {
        if own_code {
            return result("mod_mismatch", ev, disable(), &[&suspect_name]);
        }
        return result("mismatch", ev, Fix::of("repair"), &[]);
    }
    // a mod could not hook into the game
    let mixin = find(text, &["mixintransformererror", "mixin apply failed", "invalidinjectionexception", "injectionerror"])
        .or_else(|| suspect.filter(|s| s.reason.contains(".mixins.json")).map(|s| s.reason.clone()));
    if let Some(ev) = mixin {
        if own_code {
            return result("mod_mixin", ev, disable(), &[&suspect_name]);
        }
        return result("lumora_mixin", ev, Fix::of("repair"), &[]);
    }
    // a mod that shows up in the stack trace
    if own_code {
        return result("mod", suspect.map(|s| s.reason.clone()).unwrap_or_default(), disable(), &[&suspect_name]);
    }
    // the world
    if let Some(ev) = find(
        text,
        &["exception reading", "level.dat", "chunk file at", "failed to load level", "exception ticking world", "ticking entity", "ticking block entity"],
    ) {
        return result("world", ev, Fix::of("open_library"), &[]);
    }
    // resource packs and shaders
    if let Some(ev) =
        find(text, &["resource reload", "failed to load shader", "shader compilation", "couldn't load resource pack", "failed to load texture"])
    {
        return result("resources", ev, Fix::of("repair"), &[]);
    }
    // the game ended without a report (native crash, killed, ...)
    if r.launcher {
        return result("exit", r.exit_code.map(|c| format!("exit code {c}")).unwrap_or_default(), Fix::of("repair"), &[]);
    }
    result("unknown", r.exception.clone().unwrap_or_default(), Fix::of("repair"), &[])
}

fn result(key: &'static str, evidence: String, fix: Fix, args: &[&str]) -> Diagnosis {
    let p = format!("crash.analysis.{key}.");
    let steps = t(&format!("{p}steps"), args).split('\n').map(str::trim).filter(|s| !s.is_empty()).map(str::to_string).collect();
    Diagnosis {
        key,
        what: t(&format!("{p}what"), args),
        why: t(&format!("{p}why"), args),
        steps,
        evidence: evidence.trim().to_string(),
        fix,
    }
}

/// The first line of `text` that contains one of the needles (case-insensitive), cut to 200 characters.
fn find(text: &str, needles: &[&str]) -> Option<String> {
    for line in text.split('\n') {
        let l = line.to_lowercase();
        if needles.iter().any(|n| l.contains(n)) {
            let s = line.trim();
            return Some(if s.chars().count() > 200 { s.chars().take(197).collect::<String>() + "..." } else { s.to_string() });
        }
    }
    None
}

fn round_down(mb: i64) -> u32 {
    (mb / 512 * 512).max(1024) as u32
}

fn gb(mb: u32) -> String {
    format!("{:.1} GB", f64::from(mb) / 1024.0)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn jar(dir: &Path, name: &str, json: &str, classes: &[&str]) -> PathBuf {
        let p = dir.join(name);
        let mut z = zip::ZipWriter::new(std::fs::File::create(&p).unwrap());
        let o = zip::write::SimpleFileOptions::default();
        z.start_file("fabric.mod.json", o).unwrap();
        z.write_all(json.as_bytes()).unwrap();
        for c in classes {
            z.start_file(*c, o).unwrap();
        }
        z.finish().unwrap();
        p
    }

    fn report(text: &str, mods: &Path) -> Report {
        let d = mods.parent().unwrap();
        let f = d.join("crash-reports").join("crash-2025-01-02_13.45.12-client.txt");
        std::fs::create_dir_all(f.parent().unwrap()).unwrap();
        std::fs::write(&f, text).unwrap();
        let tg = Target { key: "x".into(), name: String::new(), minecraft_version: "1.21.1".into(), game_dir: d.to_path_buf(), core_files: HashSet::from(["lumora.jar".to_string()]) };
        load(&tg, &f).unwrap()
    }

    const REPORT: &str = "---- Minecraft Crash Report ----\nTime: 2025-01-02 13:45:12\nDescription: Ticking entity\n\njava.lang.NullPointerException: boom\n\tat com.example.cool.Thing.tick(Thing.java:10)\n\tat com.example.cool.Other.run(Other.java:3)\n\tat net.minecraft.class_1.method(class_1.java:1)\n";

    #[test]
    fn parses_report_and_finds_the_culprit() {
        let d = tempfile::tempdir().unwrap();
        let mods = d.path().join("mods");
        std::fs::create_dir_all(&mods).unwrap();
        jar(&mods, "cool.jar", r#"{"id":"cool","name":"Cool Mod","version":"1.0","mixins":["cool.mixins.json"]}"#, &["com/example/cool/Thing.class"]);
        jar(&mods, "lumora.jar", r#"{"id":"lumora","name":"Lumora"}"#, &["dev/lumora/client/A.class"]);
        let r = report(REPORT, &mods);
        assert_eq!(r.description, "Ticking entity");
        assert_eq!(r.exception.as_deref(), Some("java.lang.NullPointerException: boom"));
        assert!(r.time > 1_735_700_000_000 && r.time < 1_735_900_000_000, "{}", r.time);
        assert_eq!(r.suspects.len(), 1);
        assert_eq!(r.suspects[0].mod_id, "cool");
        assert_eq!(r.suspects[0].kind, "user");
        assert_eq!(r.suspects[0].score, 16);
        let ctx = Context { minecraft_version: "1.21.1".into(), max_memory_mb: 4096, total_ram_mb: 16384, graphics_backend: "default".into() };
        let dg = diagnose(&r, REPORT, &ctx);
        assert_eq!(dg.key, "mod");
        assert_eq!(dg.fix.action, "disable_suspect");
    }

    #[test]
    fn memory_and_driver_diagnosis() {
        let d = tempfile::tempdir().unwrap();
        let mods = d.path().join("mods");
        let r = report("Description: Out\n\njava.lang.OutOfMemoryError: Java heap space\n", &mods);
        let ctx = Context { minecraft_version: "26.2".into(), max_memory_mb: 4096, total_ram_mb: 16384, graphics_backend: "default".into() };
        let dg = diagnose(&r, "java.lang.OutOfMemoryError: Java heap space", &ctx);
        assert_eq!((dg.key, dg.fix.action, dg.fix.memory_mb), ("memory", "more_memory", 6144));
        let dg = diagnose(&r, "# Problematic frame: C [nvoglv64.dll+0x1234]", &ctx);
        assert_eq!((dg.key, dg.fix.backend), ("driver_switch", Some("vulkan")));
        assert_eq!(hints("java.lang.OutOfMemoryError").len(), 1);
    }

    #[test]
    fn exit_records_are_listed_and_anonymized() {
        let d = tempfile::tempdir().unwrap();
        let out = d.path().join("out.log");
        std::fs::write(&out, "line 1\n--accessToken secret123456 x\nlast line\n").unwrap();
        let f = record_exit(d.path(), "lumora-1.21.1", -1073741819, &out).unwrap();
        let tg = Target { key: "k".into(), name: String::new(), minecraft_version: "1.21.1".into(), game_dir: d.path().to_path_buf(), core_files: HashSet::new() };
        let all = list(&[tg]);
        assert_eq!(all.len(), 1);
        assert!(all[0].launcher);
        assert_eq!(all[0].exit_code, Some(-1073741819));
        let text = share_text(&f).unwrap();
        assert!(text.contains("last line") && !text.contains("secret123456"));
        // notes about friends lie in the launcher's folder and must never get into a package
        std::fs::create_dir(d.path().join("social")).unwrap();
        std::fs::write(d.path().join("social").join(format!("{}.json", "0".repeat(32))), "private note").unwrap();
        let zip = d.path().join("diag.zip");
        write_diagnostics_zip(&all[0], d.path(), &d.path().join("none.log"), "ok", &zip).unwrap();
        let z = zip::ZipArchive::new(std::fs::File::open(&zip).unwrap()).unwrap();
        assert!(z.file_names().flatten().any(|n| n == "summary.txt"));
        let known = |n: &str| n == "summary.txt" || ["crash/", "game/", "launcher/"].iter().any(|p| n.starts_with(p));
        assert!(z.file_names().flatten().all(|n| known(&n)));
    }

    #[test]
    fn local_time_there_and_back() {
        let now = millis(SystemTime::now()) / 1000;
        let (y, m, d, h, mi, s) = local_now();
        let back = local_to_epoch(y, m, d, h, mi, s).unwrap() / 1000;
        // the hour that a clock change repeats is ambiguous
        assert!([0, 3600].iter().any(|o| ((back - now).abs() - o).abs() <= 2), "{back} {now}");
        assert_eq!(local_to_epoch(2025, 13, 1, 0, 0, 0), None);
    }

    /// The rules of the date count, not those of today: compared with the system's own `date`.
    #[cfg(target_os = "macos")]
    #[test]
    fn local_time_matches_the_system() {
        for (text, mo) in [("2025-01-15 12:00:00", 1), ("2025-07-15 12:00:00", 7)] {
            let out = std::process::Command::new("/bin/date").args(["-j", "-f", "%Y-%m-%d %H:%M:%S", text, "+%s"]).output().unwrap();
            let secs: i64 = String::from_utf8(out.stdout).unwrap().trim().parse().unwrap();
            assert_eq!(local_to_epoch(2025, mo, 15, 12, 0, 0), Some(secs * 1000));
        }
    }

    #[test]
    fn times() {
        assert_eq!(parse_time("2025-01-02T10:00:00Z"), Some(1_735_812_000_000));
        assert!(parse_time("1/2/25, 1:45 PM").is_some());
        assert_eq!(parse_time("nonsense"), None);
        assert!(looks_like_exception("org.spongepowered.asm.mixin.transformer.throwables.MixinTransformerError: x"));
        assert!(!looks_like_exception("Description: foo"));
    }
}
