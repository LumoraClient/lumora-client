//! Forge and NeoForge: version lists from their Maven, and the install from the official installer jar without running
//! the installer itself (ported from the Java launcher's `ForgeModLoader`, `NeoForgeModLoader` and `ForgeInstaller`).
//! The installer only describes what to do; this module does the client side of it:
//! 1. download the installer from the project's Maven (verified with the `.sha1` published next to it)
//! 2. read `install_profile.json` and the launch profile `version.json`
//! 3. download every library with the SHA-1 the profile states, or take it from the installer's `maven/`
//! 4. run the client "processors" (the projects' own tools that patch the Minecraft jar) with the version's Java and
//!    check each declared output against its SHA-1
//! 5. write the launch profile to `versions/<id>/<id>.json`
//!
//! Three formats are supported: the old `install` + `versionInfo` profile (e.g. 1.8.9), spec 0 (1.12.2) and spec 1
//! (1.13 and later, NeoForge). The Mojang mappings newer Forge versions let a processor download are downloaded here
//! instead, through the launcher's verified downloader.

use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicU64;
use std::sync::{Arc, LazyLock, Mutex};
use std::time::{Duration, Instant};

use regex::Regex;
use serde_json::{json, Map, Value};
use zip::ZipArchive;

use super::super::download::{Downloader, Progress, Task, Verify};
use super::super::error::{bail, GResult, GameError};
use super::super::hashing::{self, Algo, Expected};
use super::super::install::Report;
use super::super::mojang::{inside, Maven, VersionJson};
use super::{library_path, maven, InstallRequest, Kind, LoaderVersion};
use crate::fsutil;
use crate::i18n::t;

pub const FORGE_MAVEN: &str = "https://maven.minecraftforge.net/net/minecraftforge/forge/";
pub const FORGE_PROMOTIONS: &str = "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json";
pub const NEOFORGE_MAVEN: &str = "https://maven.neoforged.net/releases/net/neoforged/";
/// Written next to the launch profile once processors and libraries are complete (lists the processor outputs).
pub const DONE_MARKER: &str = ".lumora-installed";
const PROCESSOR_TIMEOUT: Duration = Duration::from_secs(10 * 60);
/// Max. size of one old Forge library (the Scala compiler is the largest, about 13 MB).
const MAX_LEGACY_LIBRARY: usize = 64 << 20;

static TOKEN: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\{([A-Z0-9_]+)\}").expect("valid regex"));
static FORGE_LABEL: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\d+(\.\d+){2,3}$").expect("valid regex"));

/// The Maven lists change rarely: kept 10 minutes in memory.
static BODIES: LazyLock<Mutex<HashMap<String, (Instant, String)>>> = LazyLock::new(Default::default);

async fn cached(dl: &Downloader, url: &str) -> GResult<String> {
    if let Some((t, body)) = BODIES.lock().unwrap_or_else(|e| e.into_inner()).get(url) {
        if t.elapsed() < Duration::from_secs(600) {
            return Ok(body.clone());
        }
    }
    let body = dl.fetch_string(url).await?;
    BODIES.lock().unwrap_or_else(|e| e.into_inner()).insert(url.to_string(), (Instant::now(), body.clone()));
    Ok(body)
}

// ---------------------------------------------------------------- version lists

pub async fn forge_versions(dl: &Downloader, mc: &str) -> GResult<Vec<LoaderVersion>> {
    let all = maven::versions(&cached(dl, &format!("{FORGE_MAVEN}maven-metadata.xml")).await?);
    // no recommendation: the newest version is offered first anyway
    let recommended = cached(dl, FORGE_PROMOTIONS).await.ok().and_then(|body| {
        let v: Value = serde_json::from_str(&body).ok()?;
        let promos = v.get("promos")?;
        promos.get(format!("{mc}-recommended")).or_else(|| promos.get(format!("{mc}-latest")))?.as_str().map(str::to_string)
    });
    Ok(forge_list(&all, mc, recommended.as_deref()))
}

fn forge_label(maven_version: &str, mc: &str) -> String {
    let s = &maven_version[mc.len() + 1..];
    s.strip_suffix(&format!("-{mc}")).unwrap_or(s).to_string()
}

pub fn forge_list(maven: &[String], mc: &str, recommended: Option<&str>) -> Vec<LoaderVersion> {
    let mut out: Vec<LoaderVersion> = maven
        .iter()
        .filter(|v| v.starts_with(&format!("{mc}-")))
        .filter_map(|v| {
            let label = forge_label(v, mc);
            // branch builds with odd names are left out
            FORGE_LABEL.is_match(&label).then(|| LoaderVersion::new(v, &label, true, Some(label.as_str()) == recommended))
        })
        .collect();
    out.sort_by(|a, b| maven::compare(&b.label, &a.label));
    if !out.iter().any(|v| v.recommended) {
        if let Some(first) = out.first_mut() {
            first.recommended = true;
        }
    }
    out
}

/// NeoForge for 1.20.1 is still published as `net.neoforged:forge`.
fn neo_old_artifact(mc: &str) -> bool {
    mc == "1.20.1"
}

/// Version prefix of NeoForge for a Minecraft version: 1.21.1 -> "21.1.", 26.1 -> "26.1.0."; None before 1.20.2.
pub fn neo_prefix(mc: &str) -> Option<String> {
    let p: Vec<&str> = mc.split('.').collect();
    if !(p.len() == 2 || p.len() == 3) || p.iter().any(|s| s.is_empty() || !s.bytes().all(|b| b.is_ascii_digit())) {
        return None;
    }
    let patch = p.get(2).copied().unwrap_or("0");
    if mc.starts_with("1.") {
        let minor: u32 = p[1].parse().ok()?;
        let patch_n: u32 = patch.parse().ok()?;
        if minor < 20 || (minor == 20 && p.len() == 3 && patch_n < 2) {
            return None;
        }
        return Some(format!("{}.{patch}.", p[1]));
    }
    Some(format!("{}.{}.{patch}.", p[0], p[1]))
}

pub fn neo_supports(mc: &str) -> bool {
    neo_old_artifact(mc) || neo_prefix(mc).is_some()
}

pub async fn neoforge_versions(dl: &Downloader, mc: &str) -> GResult<Vec<LoaderVersion>> {
    if neo_old_artifact(mc) {
        let maven = maven::versions(&cached(dl, &format!("{NEOFORGE_MAVEN}forge/maven-metadata.xml")).await?);
        let out = maven
            .iter()
            .filter(|v| v.starts_with(&format!("{mc}-")))
            .map(|v| LoaderVersion::new(v, &v[mc.len() + 1..], !maven::is_pre_release(v), false))
            .collect();
        return Ok(with_recommended(out));
    }
    let Some(prefix) = neo_prefix(mc) else { return Ok(Vec::new()) };
    let maven = maven::versions(&cached(dl, &format!("{NEOFORGE_MAVEN}neoforge/maven-metadata.xml")).await?);
    Ok(neo_list(&maven, &prefix))
}

pub fn neo_list(maven: &[String], prefix: &str) -> Vec<LoaderVersion> {
    with_recommended(maven.iter().filter(|v| v.starts_with(prefix)).map(|v| LoaderVersion::new(v, v, !maven::is_pre_release(v), false)).collect())
}

/// Newest first; the newest stable one is recommended.
fn with_recommended(mut out: Vec<LoaderVersion>) -> Vec<LoaderVersion> {
    out.sort_by(|a, b| maven::compare(&b.label, &a.label));
    if let Some(v) = out.iter_mut().find(|v| v.stable) {
        v.recommended = true;
    }
    out
}

// ---------------------------------------------------------------- install

fn installer_error(name: &str, detail: impl ToString) -> GameError {
    GameError::new("loader.error.installer", &[&name, &detail.to_string()])
}

pub async fn install(dl: &Downloader, libraries: &Path, versions: &Path, kind: Kind, req: &InstallRequest<'_>, report: &Report) -> GResult<VersionJson> {
    let (mc, v, name) = (req.minecraft_version, req.loader_version, kind.display_name());
    let wrong_mc = || GameError::new("loader.error.wrong_mc", &[&format!("{name} {v}"), &mc]);
    let coord = match kind {
        Kind::Forge if v.starts_with(&format!("{mc}-")) => format!("net.minecraftforge:forge:{v}:installer"),
        Kind::NeoForge if neo_old_artifact(mc) && v.starts_with(&format!("{mc}-")) => format!("net.neoforged:forge:{v}:installer"),
        Kind::NeoForge if !neo_old_artifact(mc) && neo_prefix(mc).is_some_and(|p| v.starts_with(&p)) => format!("net.neoforged:neoforge:{v}:installer"),
        _ => return Err(wrong_mc()),
    };
    let coord = Maven::parse(&coord)?;
    let url = match kind {
        Kind::Forge => format!("{FORGE_MAVEN}{v}/{}", coord.file_name()),
        _ => format!("{NEOFORGE_MAVEN}{}/{v}/{}", coord.artifact, coord.file_name()),
    };
    let profile_id = kind.profile_id(mc, v);
    let profile_file = inside(versions, &format!("{profile_id}/{profile_id}.json"))?;
    let done = profile_file.with_file_name(DONE_MARKER);
    if !req.repair && profile_file.is_file() && done.is_file() && outputs_present(&done) {
        return Ok(serde_json::from_str(&std::fs::read_to_string(&profile_file)?)?);
    }
    report(Some(t("loader.stage.installer", &[name, v])), -1.0, String::new());
    let installer = inside(libraries, &coord.path())?;
    let verify = if req.repair { Verify::Full } else { Verify::Quick };
    let expected = dl.maven_sha1(&url).await?;
    dl.download(&Task { url, target: installer.clone(), expected, size: 0 }, verify, &AtomicU64::new(0)).await?;
    let work = inside(versions, &format!("{profile_id}/.install"))?;
    let _ = std::fs::remove_dir_all(&work);
    std::fs::create_dir_all(&work)?;
    let job = Job { dl, libraries, req, name, report, verify, work: &work, installer: &installer };
    let result = job.run(&profile_id, &profile_file, &done).await;
    let _ = std::fs::remove_dir_all(&work);
    result
}

/// All processor outputs listed in the marker still exist (a cleaned libraries folder needs a new install).
fn outputs_present(done: &Path) -> bool {
    std::fs::read_to_string(done).is_ok_and(|s| s.lines().map(str::trim).filter(|l| !l.is_empty()).all(|l| Path::new(l).is_file()))
}

struct Job<'a> {
    dl: &'a Downloader,
    libraries: &'a Path,
    req: &'a InstallRequest<'a>,
    name: &'static str,
    report: &'a Report,
    verify: Verify,
    work: &'a Path,
    installer: &'a Path,
}

struct Installer(ZipArchive<File>);

impl Installer {
    fn open(path: &Path, name: &str) -> GResult<Self> {
        Ok(Self(ZipArchive::new(File::open(path)?).map_err(|e| installer_error(name, e))?))
    }

    fn has(&self, entry: &str) -> bool {
        self.0.index_for_name(entry).is_some()
    }

    fn bytes(&mut self, entry: &str) -> GResult<Vec<u8>> {
        let mut f = match self.0.by_name(entry) {
            Ok(f) if !f.is_dir() => f,
            _ => return Err(GameError::new("loader.error.installer_entry", &[&entry])),
        };
        let mut out = Vec::with_capacity(f.size().min(256 << 20) as usize);
        f.read_to_end(&mut out)?;
        Ok(out)
    }

    fn json(&mut self, entry: &str, name: &str) -> GResult<Value> {
        let v: Value = serde_json::from_slice(&self.bytes(entry)?).map_err(|e| installer_error(name, e))?;
        if !v.is_object() {
            return Err(installer_error(name, entry));
        }
        Ok(v)
    }

    /// Extracts one entry to `target` (resolved by the caller inside a known folder).
    fn extract(&mut self, entry: &str, target: &Path) -> GResult<()> {
        let data = self.bytes(entry)?;
        fsutil::write_atomically(target, &data)?;
        Ok(())
    }
}

fn str_of<'v>(v: &'v Value, key: &str) -> Option<&'v str> {
    v.get(key).and_then(Value::as_str)
}

fn unquote(v: &str) -> &str {
    if v.len() >= 2 && v.starts_with('\'') && v.ends_with('\'') {
        &v[1..v.len() - 1]
    } else {
        v
    }
}

fn abs(p: &Path) -> String {
    std::path::absolute(p).unwrap_or_else(|_| p.to_path_buf()).display().to_string()
}

impl Job<'_> {
    async fn run(&self, profile_id: &str, profile_file: &Path, done: &Path) -> GResult<VersionJson> {
        let mut zip = Installer::open(self.installer, self.name)?;
        let profile = zip.json("install_profile.json", self.name)?;
        let mut outputs = Vec::new();
        let mut version = if profile.get("install").is_some() && profile.get("versionInfo").is_some() {
            self.legacy(&mut zip, &profile).await?
        } else {
            let json_path = str_of(&profile, "json").unwrap_or("/version.json");
            let version = zip.json(json_path.trim_start_matches('/'), self.name)?;
            let mut libs: Vec<Value> = Vec::new();
            for list in [profile.get("libraries"), version.get("libraries")] {
                libs.extend(list.and_then(Value::as_array).cloned().unwrap_or_default());
            }
            self.fetch_libraries(&mut zip, &libs).await?;
            outputs = self.run_processors(&mut zip, &profile).await?;
            version
        };
        let obj = version.as_object_mut().ok_or_else(|| installer_error(self.name, "version.json"))?;
        obj.insert("id".into(), Value::String(profile_id.into()));
        obj.insert("inheritsFrom".into(), Value::String(self.req.minecraft_version.into()));
        let body = serde_json::to_string_pretty(&version)?;
        let parsed: VersionJson = serde_json::from_str(&body).map_err(|e| installer_error(self.name, e))?;
        if parsed.main_class.is_none() {
            return Err(installer_error(self.name, "mainClass"));
        }
        fsutil::write_atomically(profile_file, body.as_bytes())?;
        fsutil::write_atomically(done, outputs.join("\n").as_bytes())?;
        Ok(parsed)
    }

    // ---- old format: install + versionInfo (Forge 1.8.9 and other builds before 1.12.2-14.23.5.2851)

    async fn legacy(&self, zip: &mut Installer, profile: &Value) -> GResult<Value> {
        let install = &profile["install"];
        let mut info = profile["versionInfo"].clone();
        let (Some(path), Some(file_path)) = (str_of(install, "path"), str_of(install, "filePath")) else {
            return Err(installer_error(self.name, "install"));
        };
        let forge = Maven::parse(path)?;
        let forge_jar = inside(self.libraries, &forge.path())?;
        (self.report)(Some(t("loader.stage.extract", &[&forge.file_name()])), -1.0, String::new());
        zip.extract(file_path, &forge_jar)?;
        let mut libs = Vec::new();
        for l in info.get("libraries").and_then(Value::as_array).cloned().unwrap_or_default() {
            if l.get("clientreq").and_then(Value::as_bool) == Some(false) {
                continue; // server only
            }
            let Some(coords) = str_of(&l, "name") else { return Err(installer_error(self.name, "library name")) };
            let c = Maven::parse(coords)?;
            let mut artifact = Map::new();
            artifact.insert("path".into(), json!(c.path()));
            if c.dedupe_key() == forge.dedupe_key() {
                // taken from the installer above
                artifact.insert("url".into(), json!(""));
                artifact.insert("sha1".into(), json!(hashing::file(&forge_jar, Algo::Sha1)?));
                artifact.insert("size".into(), json!(std::fs::metadata(&forge_jar)?.len()));
            } else {
                let base = str_of(&l, "url").unwrap_or("https://libraries.minecraft.net/");
                let url = format!("{}{}", if base.ends_with('/') { base.to_string() } else { format!("{base}/") }, c.path());
                artifact.insert("url".into(), json!(url));
                if let Some(sums) = l.get("checksums").and_then(Value::as_array) {
                    // the old profile lists the accepted SHA-1s itself (the Maven has no .sha1 for some of them)
                    let accepted: Vec<String> = sums.iter().filter_map(Value::as_str).map(str::to_lowercase).collect();
                    let sha1 = self.fetch_checked(&url, &inside(self.libraries, &c.path())?, &accepted).await?;
                    artifact.insert("sha1".into(), json!(sha1));
                }
                // otherwise no sha1: the game preparation reads the .sha1 the Maven publishes next to the jar
            }
            libs.push(json!({ "name": c.coordinates(), "downloads": { "artifact": artifact } }));
        }
        info["libraries"] = Value::Array(libs);
        Ok(info)
    }

    /// Makes sure `target` is the file at `url` and its SHA-1 is one of `accepted`; returns that hash. An existing
    /// file that matches is kept.
    async fn fetch_checked(&self, url: &str, target: &Path, accepted: &[String]) -> GResult<String> {
        if target.is_file() {
            let have = hashing::file(target, Algo::Sha1)?;
            if accepted.contains(&have) {
                return Ok(have);
            }
        }
        let data = self.dl.fetch_bytes(url, MAX_LEGACY_LIBRARY).await?;
        let sha1 = hashing::bytes(&data, Algo::Sha1);
        if !accepted.contains(&sha1) {
            return Err(GameError::new("loader.error.checksum", &[&target.file_name().unwrap_or_default().to_string_lossy()]));
        }
        fsutil::write_atomically(target, &data)?;
        Ok(sha1)
    }

    // ---- spec 0 / spec 1

    async fn fetch_libraries(&self, zip: &mut Installer, libs: &[Value]) -> GResult<()> {
        let stage = t("loader.stage.libraries", &[self.name]);
        (self.report)(Some(stage.clone()), -1.0, String::new());
        let mut tasks = Vec::new();
        let mut seen = HashSet::new();
        for l in libs {
            let a = l.get("downloads").and_then(|d| d.get("artifact"));
            let Some(coords) = str_of(l, "name") else { return Err(installer_error(self.name, "library name")) };
            let c = Maven::parse(coords)?;
            let path = a.and_then(|a| str_of(a, "path")).filter(|p| !p.is_empty()).map(str::to_string).unwrap_or_else(|| c.path());
            if !seen.insert(path.clone()) {
                continue;
            }
            let target = inside(self.libraries, &path)?;
            let url = a.and_then(|a| str_of(a, "url")).unwrap_or("");
            let sha1 = a.and_then(|a| str_of(a, "sha1")).unwrap_or("");
            if !url.is_empty() {
                let expected = if sha1.is_empty() { self.dl.maven_sha1(url).await? } else { Expected::sha1(sha1).map_err(|e| installer_error(self.name, e))? };
                let size = a.and_then(|a| a.get("size")).and_then(Value::as_u64).unwrap_or(0);
                tasks.push(Task { url: url.to_string(), target, expected, size });
            } else if zip.has(&format!("maven/{path}")) {
                // shipped inside the installer (e.g. the Forge jar of 1.12.2)
                let expected = if sha1.is_empty() { None } else { Some(Expected::sha1(sha1).map_err(|e| installer_error(self.name, e))?) };
                let ok = |p: &Path| expected.as_ref().is_none_or(|e| hashing::matches(p, e));
                if self.req.repair || !target.is_file() || !ok(&target) {
                    zip.extract(&format!("maven/{path}"), &target)?;
                }
                if !ok(&target) {
                    return Err(GameError::new("loader.error.checksum", &[&path]));
                }
            }
            // else: produced by a processor below
        }
        let report = self.report.clone();
        let progress = Arc::new(move |p: Progress| {
            let f = if p.files_total == 0 { 1.0 } else { p.files_done as f64 / p.files_total as f64 };
            report(None, f, format!("{stage}: {}/{}", p.files_done, p.files_total));
        });
        self.dl.download_all(tasks, self.verify, Some(progress)).await
    }

    async fn run_processors(&self, zip: &mut Installer, profile: &Value) -> GResult<Vec<String>> {
        let mut data: HashMap<String, String> = HashMap::new();
        data.insert("SIDE".into(), "client".into());
        data.insert("MINECRAFT_JAR".into(), abs(self.req.vanilla_jar));
        data.insert("MINECRAFT_VERSION".into(), self.req.minecraft_version.into());
        data.insert("INSTALLER".into(), abs(self.installer));
        data.insert("LIBRARY_DIR".into(), abs(self.libraries));
        data.insert("ROOT".into(), abs(self.libraries.parent().unwrap_or(self.libraries)));
        if let Some(entries) = profile.get("data").and_then(Value::as_object) {
            for (k, sides) in entries {
                if let Some(client) = str_of(sides, "client") {
                    let v = self.data_value(zip, client)?;
                    data.insert(k.clone(), v);
                }
            }
        }
        let processors: Vec<&Value> = profile
            .get("processors")
            .and_then(Value::as_array)
            .map(|a| {
                a.iter()
                    .filter(|p| p.get("sides").and_then(Value::as_array).is_none_or(|s| s.iter().any(|x| x.as_str() == Some("client"))))
                    .collect()
            })
            .unwrap_or_default();
        let mut all_outputs: Vec<String> = Vec::new();
        for (i, p) in processors.iter().enumerate() {
            (self.report)(Some(t("loader.stage.processor", &[self.name, &(i + 1).to_string(), &processors.len().to_string()])), i as f64 / processors.len() as f64, String::new());
            let mut args = Vec::new();
            for a in p.get("args").and_then(Value::as_array).map(Vec::as_slice).unwrap_or_default() {
                args.push(self.resolve(a.as_str().unwrap_or(""), &data)?);
            }
            let mut outputs: Vec<(PathBuf, String)> = Vec::new();
            if let Some(o) = p.get("outputs").and_then(Value::as_object) {
                for (k, v) in o {
                    let file = PathBuf::from(self.resolve(k, &data)?);
                    let sha = self.resolve(v.as_str().unwrap_or(""), &data)?;
                    outputs.push((file, unquote(&sha).to_string()));
                }
            }
            all_outputs.extend(outputs.iter().map(|(f, _)| f.display().to_string()));
            if !outputs.is_empty() && !self.req.repair && outputs_match(&outputs) {
                continue;
            }
            if args.iter().position(|a| a == "--task").and_then(|i| args.get(i + 1)).is_some_and(|t| t == "DOWNLOAD_MOJMAPS") {
                self.download_mojmaps(&args).await?;
                continue;
            }
            let jar = str_of(p, "jar").unwrap_or("");
            self.run_tool(zip, p, jar, &args).await?;
            if !outputs_match(&outputs) {
                return Err(GameError::new("loader.error.processor_checksum", &[&self.name, &jar]));
            }
        }
        // outputs without a stated hash (e.g. the patched jar of NeoForge) must at least exist
        if let Some(patched) = data.get("PATCHED") {
            let used = processors.iter().any(|p| p.get("args").and_then(Value::as_array).is_some_and(|a| a.iter().any(|x| x.as_str() == Some("{PATCHED}"))));
            if used {
                let file = PathBuf::from(unquote(patched));
                if !file.is_file() {
                    return Err(GameError::new("loader.error.not_created", &[&self.name, &file.file_name().unwrap_or_default().to_string_lossy()]));
                }
                let s = file.display().to_string();
                if !all_outputs.contains(&s) {
                    all_outputs.push(s);
                }
            }
        }
        (self.report)(None, 1.0, String::new());
        Ok(all_outputs)
    }

    /// Newer Forge versions let a processor download Mojang's mappings; done here with the verified downloader.
    async fn download_mojmaps(&self, args: &[String]) -> GResult<()> {
        let side = value_after(args, "--side").unwrap_or("client");
        let Some(output) = value_after(args, "--output") else { return Err(GameError::new("loader.error.installer_arg", &[&"--output"])) };
        let d = self.req.vanilla.downloads.get(&format!("{side}_mappings"));
        let Some((url, sha1, size)) = d.and_then(|d| Some((d.url.clone()?, d.sha1.clone()?, d.size))) else {
            return Err(GameError::new("loader.error.no_mappings", &[&self.req.minecraft_version, &side]));
        };
        let expected = Expected::sha1(&sha1).map_err(GameError::tech)?;
        self.dl.download(&Task { url, target: PathBuf::from(output), expected, size }, self.verify, &AtomicU64::new(0)).await?;
        Ok(())
    }

    async fn run_tool(&self, _zip: &mut Installer, p: &Value, coord: &str, args: &[String]) -> GResult<()> {
        let name = self.name;
        let jar = library_path(self.libraries, coord)?;
        let file_name = jar.file_name().unwrap_or_default().to_string_lossy().to_string();
        if !jar.is_file() {
            return Err(GameError::new("loader.error.tool_missing", &[&name, &file_name]));
        }
        let main = main_class(&jar).filter(|m| !m.is_empty() && m.bytes().all(|b| b.is_ascii_alphanumeric() || b"_.$".contains(&b)));
        let Some(main) = main else { return Err(GameError::new("loader.error.tool_main", &[&name, &file_name])) };
        let mut cp = vec![abs(&jar)];
        for c in p.get("classpath").and_then(Value::as_array).map(Vec::as_slice).unwrap_or_default() {
            cp.push(abs(&library_path(self.libraries, c.as_str().unwrap_or(""))?));
        }
        let Some(java) = self.req.java else { bail!("{name}: no Java for the installer tools") };
        let log_file = self.work.join("processor.log");
        let out = File::create(&log_file)?;
        let mut cmd = tokio::process::Command::new(java);
        cmd.arg("-cp").arg(cp.join(if cfg!(windows) { ";" } else { ":" })).arg(&main).args(args);
        crate::child::clean(cmd.as_std_mut());
        cmd.current_dir(self.work).stdin(std::process::Stdio::null()).stdout(out.try_clone()?).stderr(out).kill_on_drop(true);
        #[cfg(windows)]
        cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
        log::info!("{name} processor {coord}");
        let mut child = cmd.spawn()?;
        let cancel = self.dl.cancel_token();
        let status = tokio::select! {
            s = child.wait() => s?,
            _ = tokio::time::sleep(PROCESSOR_TIMEOUT) => {
                let _ = child.kill().await;
                return Err(GameError::new("loader.error.tool_timeout", &[&name, &coord, &(PROCESSOR_TIMEOUT.as_secs() / 60).to_string()]));
            }
            _ = cancel.cancelled() => {
                let _ = child.kill().await;
                return Err(GameError::new("install.cancelled", &[]));
            }
        };
        if !status.success() {
            let text = String::from_utf8_lossy(&std::fs::read(&log_file).unwrap_or_default()).to_string();
            let lines: Vec<&str> = text.lines().collect();
            log::warn!("{name} processor failed:\n{}", lines[lines.len().saturating_sub(12)..].join("\n"));
            let code = status.code().unwrap_or(-1).to_string();
            return Err(GameError::new("loader.error.tool_failed", &[&name, &coord, &code, &lines.last().copied().unwrap_or("")]));
        }
        Ok(())
    }

    /// A data entry: [maven coordinate] -> library path, 'literal' -> kept, /path -> extracted from the installer.
    fn data_value(&self, zip: &mut Installer, value: &str) -> GResult<String> {
        if value.len() >= 2 && value.starts_with('[') && value.ends_with(']') {
            return Ok(abs(&library_path(self.libraries, &value[1..value.len() - 1])?));
        }
        if value.len() >= 2 && value.starts_with('\'') && value.ends_with('\'') {
            return Ok(value.to_string()); // quotes are removed where the literal is used
        }
        if let Some(entry) = value.strip_prefix('/') {
            let target = inside(self.work, entry)?;
            zip.extract(entry, &target)?;
            return Ok(abs(&target));
        }
        Ok(value.to_string())
    }

    /// Replaces {TOKEN}s and a whole-argument [maven coordinate].
    fn resolve(&self, arg: &str, data: &HashMap<String, String>) -> GResult<String> {
        if arg.len() >= 2 && arg.starts_with('[') && arg.ends_with(']') {
            return Ok(abs(&library_path(self.libraries, &arg[1..arg.len() - 1])?));
        }
        let mut out = String::new();
        let mut last = 0;
        for c in TOKEN.captures_iter(arg) {
            let m = c.get(0).expect("whole match");
            let Some(v) = data.get(&c[1]) else { return Err(GameError::new("loader.error.placeholder", &[&&c[1]])) };
            out.push_str(&arg[last..m.start()]);
            out.push_str(unquote(v));
            last = m.end();
        }
        out.push_str(&arg[last..]);
        Ok(out)
    }
}

fn outputs_match(outputs: &[(PathBuf, String)]) -> bool {
    outputs.iter().all(|(f, sha)| Expected::sha1(sha).is_ok_and(|e| f.is_file() && hashing::matches(f, &e)))
}

fn value_after<'a>(args: &'a [String], option: &str) -> Option<&'a str> {
    args.iter().position(|a| a == option).and_then(|i| args.get(i + 1)).map(String::as_str)
}

/// `Main-Class` from a jar's manifest (continuation lines start with a space).
fn main_class(jar: &Path) -> Option<String> {
    let mut zip = ZipArchive::new(File::open(jar).ok()?).ok()?;
    let mut text = String::new();
    zip.by_name("META-INF/MANIFEST.MF").ok()?.read_to_string(&mut text).ok()?;
    let mut value: Option<String> = None;
    for line in text.lines() {
        if let Some(v) = &mut value {
            match line.strip_prefix(' ') {
                Some(more) => v.push_str(more),
                None => break,
            }
        } else if let Some(v) = line.strip_prefix("Main-Class:") {
            value = Some(v.trim().to_string());
        }
    }
    value
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn forge_lists_and_labels() {
        let maven: Vec<String> = ["1.8.9-11.15.1.2318-1.8.9", "1.8.9-11.15.1.1722", "1.8.9-11.15.1.2318-1.8.9-odd", "1.20.1-47.4.10", "1.20.1-47.4.9"]
            .iter()
            .map(|s| s.to_string())
            .collect();
        let l = forge_list(&maven, "1.8.9", Some("11.15.1.1722"));
        let v: Vec<_> = l.iter().map(|x| (x.label.as_str(), x.recommended)).collect();
        assert_eq!(v, [("11.15.1.2318", false), ("11.15.1.1722", true)]);
        let l = forge_list(&maven, "1.20.1", None);
        assert_eq!(l[0].label, "47.4.10");
        assert!(l[0].recommended);
    }

    #[test]
    fn neoforge_prefixes() {
        assert_eq!(neo_prefix("1.21.1").as_deref(), Some("21.1."));
        assert_eq!(neo_prefix("1.21").as_deref(), Some("21.0."));
        assert_eq!(neo_prefix("1.20.2").as_deref(), Some("20.2."));
        assert_eq!(neo_prefix("1.20.1"), None);
        assert_eq!(neo_prefix("26.1").as_deref(), Some("26.1.0."));
        assert!(neo_supports("1.20.1") && !neo_supports("1.19.4"));
        let maven: Vec<String> = ["21.1.9", "21.1.10-beta", "21.1.8", "21.0.1"].iter().map(|s| s.to_string()).collect();
        let l = neo_list(&maven, "21.1.");
        let v: Vec<_> = l.iter().map(|x| (x.version.as_str(), x.recommended)).collect();
        assert_eq!(v, [("21.1.10-beta", false), ("21.1.9", true), ("21.1.8", false)]);
    }

    #[test]
    fn manifest_main_class_with_continuation() {
        let dir = tempfile::tempdir().unwrap();
        let jar = dir.path().join("t.jar");
        let mut w = zip::ZipWriter::new(File::create(&jar).unwrap());
        w.start_file("META-INF/MANIFEST.MF", zip::write::SimpleFileOptions::default()).unwrap();
        std::io::Write::write_all(&mut w, b"Manifest-Version: 1.0\r\nMain-Class: net.minecraftforge.installertools.Consol\r\n eProgram\r\nX: y\r\n").unwrap();
        w.finish().unwrap();
        assert_eq!(main_class(&jar).as_deref(), Some("net.minecraftforge.installertools.ConsoleProgram"));
    }
}
