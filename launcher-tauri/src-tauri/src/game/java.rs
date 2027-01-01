//! Java for the game: Mojang's official runtimes (all.json -> component manifest (SHA-1) -> files (SHA-1 each)) in
//! `runtime/<component>/<platform>`, as the Java launcher's `JavaRuntimeInstaller`, or a java executable the player
//! chose, whose version is asked from the executable itself.

use std::collections::HashMap;
use std::path::{Component, Path, PathBuf};
use std::process::Stdio;
use std::time::Duration;

use serde::Deserialize;

use super::download::{Downloader, ProgressFn, Task, Verify};
use super::error::{bail, GResult, GameError};
use super::hashing::Expected;
use super::mojang::{inside, Os, VersionJson};
use crate::fsutil;

pub const ALL_JSON: &str =
    "https://launchermeta.mojang.com/v1/products/java-runtime/2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json";
const MARKER: &str = ".lumora-manifest.sha1";

/// Java major version of Mojang's runtime components.
pub fn component_major(component: &str) -> Option<u32> {
    match component {
        "jre-legacy" => Some(8),
        "java-runtime-alpha" => Some(16),
        "java-runtime-beta" | "java-runtime-gamma" | "java-runtime-gamma-snapshot" => Some(17),
        "java-runtime-delta" => Some(21),
        "java-runtime-epsilon" => Some(25),
        _ => None,
    }
}

#[derive(Deserialize)]
struct Ref {
    sha1: String,
    #[serde(default)]
    size: u64,
    url: String,
}

#[derive(Deserialize)]
struct Entry {
    manifest: Ref,
}

#[derive(Deserialize)]
struct RuntimeManifest {
    files: HashMap<String, FileEntry>,
}

#[derive(Deserialize)]
struct FileEntry {
    #[serde(rename = "type", default)]
    kind: String,
    #[serde(default)]
    downloads: Option<HashMap<String, Ref>>,
    #[serde(default)]
    #[cfg_attr(not(unix), allow(dead_code))]
    executable: bool,
    /// Where a "link" points to, relative to its own folder.
    #[serde(default)]
    target: Option<String>,
}

fn home(runtimes: &Path, component: &str, os: &Os) -> GResult<PathBuf> {
    if !component.chars().all(|c| c.is_ascii_alphanumeric() || c == '-') || component.is_empty() {
        bail!("Invalid Java runtime component: {component}");
    }
    Ok(runtimes.join(component).join(os.java_runtime_platform()))
}

fn executable(home: &Path, os: &Os) -> PathBuf {
    match os.name {
        "osx" => home.join("jre.bundle/Contents/Home/bin/java"),
        "windows" => home.join("bin").join("javaw.exe"),
        _ => home.join("bin").join("java"),
    }
}

/// Installs (or checks) the runtime and returns its java executable. Without network an installed runtime is used.
pub async fn install(dl: &Downloader, runtimes: &Path, component: &str, os: &Os, verify: Verify, progress: Option<ProgressFn>) -> GResult<PathBuf> {
    let home = home(runtimes, component, os)?;
    let marker = home.join(MARKER);
    let exe = executable(&home, os);
    let entry = match dl.fetch_string(ALL_JSON).await.and_then(|s| select(&s, component, os)) {
        Ok(e) => e,
        Err(e) if exe.is_file() && marker.is_file() => {
            log::warn!("Java runtime metadata unavailable, using installed {component}: {e}");
            return Ok(exe);
        }
        Err(e) => return Err(e),
    };
    let expected = Expected::sha1(&entry.manifest.sha1).map_err(GameError::tech)?;
    let manifest: RuntimeManifest = serde_json::from_str(&dl.fetch_verified(&entry.manifest.url, &expected).await?)?;
    let mut tasks = Vec::new();
    let links = checked_links(&manifest.files)?;
    for (name, f) in &manifest.files {
        let target = inside(&home, name)?;
        match f.kind.as_str() {
            "directory" => std::fs::create_dir_all(&target)?,
            "file" => {
                let Some(raw) = f.downloads.as_ref().and_then(|d| d.get("raw")) else {
                    bail!("Runtime file without raw download: {name}");
                };
                tasks.push(Task { url: raw.url.clone(), target, expected: Expected::sha1(&raw.sha1).map_err(GameError::tech)?, size: raw.size });
            }
            // made after the downloads
            "link" => {}
            other => bail!("Unknown runtime entry type '{other}' for {name}"),
        }
    }
    // a runtime whose manifest changed since the last install is always fully re-verified
    let same = std::fs::read_to_string(&marker).map(|s| s.trim() == entry.manifest.sha1).unwrap_or(false);
    dl.download_all(tasks, if same { verify } else { Verify::Full }, progress).await?;
    #[cfg(unix)]
    finish_unix(&home, &manifest.files, &links)?;
    #[cfg(not(unix))]
    drop(links); // only the macOS and Linux runtimes have any
    fsutil::write_atomically(&marker, entry.manifest.sha1.as_bytes())?;
    if !exe.is_file() {
        bail!("Java runtime installed but executable missing: {}", exe.display());
    }
    Ok(exe)
}

/// The symbolic links of a manifest (path, target) after checking that none of them can lead out of the runtime folder:
/// a target is relative, goes up only at its start and at most to that folder, and nothing is placed below a link.
fn checked_links(files: &HashMap<String, FileEntry>) -> GResult<Vec<(&str, &str)>> {
    let mut out = Vec::new();
    for (name, f) in files.iter().filter(|(_, f)| f.kind == "link") {
        let Some(target) = f.target.as_deref() else { bail!("Runtime link without target: {name}") };
        let depth = Path::new(name).components().count().saturating_sub(1);
        let (mut up, mut down) = (0, 0);
        let safe = !target.contains('\\')
            && Path::new(target).components().all(|c| match c {
                Component::ParentDir if down == 0 => {
                    up += 1;
                    up <= depth
                }
                Component::Normal(_) => {
                    down += 1;
                    true
                }
                _ => false,
            });
        if !safe || down == 0 {
            bail!("Unsafe link in the Java runtime: {name} -> {target}");
        }
        out.push((name.as_str(), target));
    }
    for name in files.keys() {
        if let Some(l) = Path::new(name).ancestors().skip(1).filter_map(Path::to_str).find(|a| files.get(*a).is_some_and(|f| f.kind == "link")) {
            bail!("Runtime entry below a link: {name} in {l}");
        }
    }
    Ok(out)
}

/// Executable bits and symbolic links, as the manifest states them. Running it again changes nothing.
#[cfg(unix)]
fn finish_unix(home: &Path, files: &HashMap<String, FileEntry>, links: &[(&str, &str)]) -> GResult<()> {
    use std::os::unix::fs::{symlink, PermissionsExt};
    for (name, _) in files.iter().filter(|(_, f)| f.kind == "file" && f.executable) {
        let file = home.join(name);
        if std::fs::metadata(&file)?.permissions().mode() & 0o777 != 0o755 {
            std::fs::set_permissions(&file, std::fs::Permissions::from_mode(0o755))?;
        }
    }
    for (name, target) in links {
        let link = inside(home, name)?;
        if std::fs::read_link(&link).is_ok_and(|t| t == Path::new(target)) {
            continue;
        }
        if let Some(dir) = link.parent() {
            std::fs::create_dir_all(dir)?;
        }
        if std::fs::symlink_metadata(&link).is_ok_and(|m| m.is_dir()) {
            std::fs::remove_dir_all(&link)?;
        }
        // renamed into place, so a game that runs with this Java never misses the file
        let tmp = link.with_file_name(format!(".lumora-link-{}", std::process::id()));
        let _ = std::fs::remove_file(&tmp);
        symlink(target, &tmp)?;
        std::fs::rename(&tmp, &link)?;
    }
    Ok(())
}

fn select(all: &str, component: &str, os: &Os) -> GResult<Entry> {
    let v: serde_json::Value = serde_json::from_str(all)?;
    let list = v.get(os.java_runtime_platform()).and_then(|p| p.get(component)).and_then(|c| c.as_array());
    let Some(first) = list.and_then(|l| l.first()) else {
        bail!("Mojang provides no Java runtime '{component}' for platform {}", os.java_runtime_platform());
    };
    Ok(serde_json::from_value(first.clone())?)
}

/// The java executable for what a player picked in a file dialog: macOS shows a JDK (`x.jdk`) as one file, and its
/// folder is as good as the program in it. Everything else is taken as it is.
pub fn executable_in(picked: PathBuf) -> PathBuf {
    if !picked.is_dir() {
        return picked;
    }
    let name = if cfg!(windows) { "java.exe" } else { "java" };
    ["Contents/Home/bin", "jre.bundle/Contents/Home/bin", "Home/bin", "bin"].iter().map(|d| picked.join(d).join(name)).find(|p| p.is_file()).unwrap_or(picked)
}

/// The system the game runs as. On Apple Silicon a version without arm64 libraries (before 1.19), or a Java the player
/// chose that is an Intel one, runs as an Intel program under Rosetta 2: Java, natives and rules all follow that.
/// Everywhere else it is the system itself.
pub async fn os_for(system: &Os, version: &VersionJson, own_java: Option<&Path>) -> GResult<Os> {
    if !system.apple_silicon() {
        return Ok(system.clone());
    }
    let native = version.runs_on_apple_silicon();
    let Some(java) = own_java else {
        if native {
            return Ok(system.clone());
        }
        if !rosetta_installed().await {
            return Err(GameError::new("java.error.rosetta", &[&version.id]));
        }
        return Ok(system.as_intel());
    };
    let arm64 = parse_arm64(&show_settings(java).await?);
    match (native, arm64) {
        (false, true) => Err(GameError::new("java.error.needs_intel", &[&version.id])),
        (true, true) => Ok(system.clone()),
        (_, false) => Ok(system.as_intel()),
    }
}

/// Whether macOS can run Intel programs here (it is an optional download on Apple Silicon).
async fn rosetta_installed() -> bool {
    let mut cmd = tokio::process::Command::new("/usr/bin/arch");
    cmd.args(["-x86_64", "/usr/bin/true"]).stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).kill_on_drop(true);
    match tokio::time::timeout(Duration::from_secs(20), cmd.status()).await {
        Ok(Ok(s)) => s.success(),
        _ => false,
    }
}

/// Feature version of a java executable, asked from the executable.
pub async fn probe_major(java: &Path) -> GResult<u32> {
    parse_major(&show_settings(java).await?).ok_or_else(|| GameError::new("java.error.version", &[]))
}

/// What `-XshowSettings:properties -version` prints.
async fn show_settings(java: &Path) -> GResult<String> {
    if !java.is_file() {
        return Err(GameError::new("java.error.not_found", &[&java.display()]));
    }
    // javaw.exe prints nothing to a console; the java.exe next to it answers
    let mut exe = java.to_path_buf();
    if exe.file_name().is_some_and(|n| n.eq_ignore_ascii_case("javaw.exe")) {
        let console = exe.with_file_name("java.exe");
        if console.is_file() {
            exe = console;
        }
    }
    let mut cmd = tokio::process::Command::new(&exe);
    cmd.args(["-XshowSettings:properties", "-version"]).kill_on_drop(true);
    crate::child::clean(cmd.as_std_mut());
    #[cfg(windows)]
    cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    let out = match tokio::time::timeout(Duration::from_secs(20), cmd.output()).await {
        Ok(Ok(o)) => o,
        Ok(Err(e)) => bail!("{}: {e}", exe.display()),
        Err(_) => return Err(GameError::new("java.error.timeout", &[&exe.display()])),
    };
    Ok(format!("{}{}", String::from_utf8_lossy(&out.stdout), String::from_utf8_lossy(&out.stderr)))
}

/// Whether the Java is an arm64 one (`os.arch` is the program's architecture, not the computer's).
fn parse_arm64(settings: &str) -> bool {
    settings.lines().filter_map(|l| l.trim().strip_prefix("os.arch")).any(|v| matches!(v.trim_start_matches([' ', '=']).trim(), "aarch64" | "arm64"))
}

fn parse_major(settings: &str) -> Option<u32> {
    let re = regex::Regex::new(r"java\.specification\.version\s*=\s*(\d+)(?:\.(\d+))?").expect("valid regex");
    let c = re.captures(settings)?;
    let first: u32 = c[1].parse().ok()?;
    // Java 8 reports "1.8"
    match (first, c.get(2)) {
        (1, Some(m)) => m.as_str().parse().ok(),
        _ => Some(first),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_java_versions() {
        assert_eq!(parse_major("    java.specification.version = 1.8\n"), Some(8));
        assert_eq!(parse_major("java.specification.version = 21"), Some(21));
        assert_eq!(parse_major("nothing"), None);
        assert_eq!(component_major("java-runtime-delta"), Some(21));
        assert_eq!(component_major("?"), None);
    }

    #[test]
    fn selects_platform_component() {
        let os = Os { name: "windows", arch: "x86_64", version: "10.0".into(), arm64: false, bits64: true };
        let all = r#"{"windows-x64":{"java-runtime-delta":[{"manifest":{"sha1":"a9993e364706816aba3e25717850c26c9cd0d89d","size":1,"url":"https://piston-meta.mojang.com/m.json"}}]}}"#;
        assert!(select(all, "java-runtime-delta", &os).is_ok());
        assert!(select(all, "java-runtime-epsilon", &os).is_err());
        assert!(home(Path::new("r"), "../x", &os).is_err());
    }

    fn files(v: serde_json::Value) -> HashMap<String, FileEntry> {
        serde_json::from_value::<RuntimeManifest>(serde_json::json!({ "files": v })).unwrap().files
    }

    fn link(name: &str, target: &str) -> HashMap<String, FileEntry> {
        files(serde_json::json!({ name: { "type": "link", "target": target } }))
    }

    #[test]
    fn links_stay_inside_the_runtime() {
        let base = "jre.bundle/Contents/Home/legal/java.compiler/LICENSE";
        assert_eq!(checked_links(&link(base, "../java.base/LICENSE")).unwrap(), vec![(base, "../java.base/LICENSE")]);
        assert!(checked_links(&link("bin/ControlPanel", "jcontrol")).is_ok());
        assert!(checked_links(&link("a/b", "../c")).is_ok());
        for (name, target) in [("a/b", "../../c"), ("a", "../c"), ("a", "/etc/passwd"), ("a/b", "c/../../../d"), ("a/b", "x/../y"), ("a/b", ".."), ("a", ""), ("a", "..\\c")] {
            assert!(checked_links(&link(name, target)).is_err(), "{name} -> {target}");
        }
        assert!(checked_links(&files(serde_json::json!({"a": {"type": "link"}}))).is_err(), "no target");
        // a file below a link would be written wherever the link leads
        assert!(checked_links(&files(serde_json::json!({"a": {"type": "link", "target": "b"}, "a/x/y": {"type": "file"}}))).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn links_and_executable_bits_survive_repeated_installs() {
        use std::os::unix::fs::PermissionsExt;
        let d = tempfile::tempdir().unwrap();
        let home = d.path();
        let f = files(serde_json::json!({
            "lib": {"type": "directory"},
            "lib/jspawnhelper": {"type": "file", "executable": true},
            "bin/readme.txt": {"type": "file", "executable": false},
            "legal/java.base/LICENSE": {"type": "file"},
            "legal/java.sql/LICENSE": {"type": "link", "target": "../java.base/LICENSE"},
            "legal/old": {"type": "link", "target": "java.base"}
        }));
        for (name, content) in [("lib/jspawnhelper", "x"), ("bin/readme.txt", "r"), ("legal/java.base/LICENSE", "text"), ("legal/old/stale", "s")] {
            std::fs::create_dir_all(home.join(name).parent().unwrap()).unwrap();
            std::fs::write(home.join(name), content).unwrap();
            std::fs::set_permissions(home.join(name), std::fs::Permissions::from_mode(0o600)).unwrap();
        }
        let mode = |n: &str| std::fs::metadata(home.join(n)).unwrap().permissions().mode() & 0o777;
        let links = checked_links(&f).unwrap();
        for _ in 0..2 {
            finish_unix(home, &f, &links).unwrap();
            assert_eq!((mode("lib/jspawnhelper"), mode("bin/readme.txt")), (0o755, 0o600));
            assert_eq!(std::fs::read_to_string(home.join("legal/java.sql/LICENSE")).unwrap(), "text");
            assert_eq!(std::fs::read_link(home.join("legal/old")).unwrap(), Path::new("java.base"), "a folder of an older runtime gives way");
        }
        // a link that points elsewhere is corrected
        std::fs::remove_file(home.join("legal/java.sql/LICENSE")).unwrap();
        std::os::unix::fs::symlink("nowhere", home.join("legal/java.sql/LICENSE")).unwrap();
        finish_unix(home, &f, &links).unwrap();
        assert_eq!(std::fs::read_to_string(home.join("legal/java.sql/LICENSE")).unwrap(), "text");
        assert_eq!(std::fs::read_dir(home.join("legal/java.sql")).unwrap().count(), 1, "no temporary links left");
    }

    #[test]
    fn architecture_and_folder_of_a_java() {
        assert!(parse_arm64("Property settings:\n    os.arch = aarch64\n    os.name = Mac OS X\n"));
        assert!(!parse_arm64("    os.arch = x86_64\n    java.home = /aarch64\n"));
        let d = tempfile::tempdir().unwrap();
        let bin = d.path().join("temurin-21.jdk/Contents/Home/bin");
        std::fs::create_dir_all(&bin).unwrap();
        let exe = bin.join(if cfg!(windows) { "java.exe" } else { "java" });
        assert_eq!(executable_in(d.path().join("temurin-21.jdk")), d.path().join("temurin-21.jdk"));
        std::fs::write(&exe, "").unwrap();
        for picked in [d.path().join("temurin-21.jdk"), d.path().join("temurin-21.jdk/Contents/Home"), exe.clone()] {
            assert_eq!(executable_in(picked), exe);
        }
    }

    #[tokio::test]
    async fn apple_silicon_uses_intel_where_minecraft_has_no_arm64_natives() {
        let mac = |arch, arm64| Os { name: "osx", arch, version: String::new(), arm64, bits64: true };
        let old: VersionJson = serde_json::from_str(r#"{"id":"1.8.9","libraries":[{"name":"org.lwjgl.lwjgl:lwjgl-platform:2.9.4","natives":{"osx":"natives-osx"}}]}"#).unwrap();
        let new: VersionJson = serde_json::from_str(
            r#"{"id":"1.21.1","libraries":[{"name":"org.lwjgl:lwjgl:3.3.3:natives-macos"},{"name":"org.lwjgl:lwjgl:3.3.3:natives-macos-arm64"}]}"#,
        )
        .unwrap();
        let arm = mac("arm64", true);
        assert_eq!(os_for(&arm, &new, None).await.unwrap().java_runtime_platform(), "mac-os-arm64");
        // without Rosetta 2 (every other system, some Macs) that is a clear error instead of a crash
        match os_for(&arm, &old, None).await {
            Ok(os) => assert_eq!((os.java_runtime_platform(), os.arch, os.arm64), ("mac-os", "x86_64", false)),
            Err(e) => assert_eq!((e.key, e.args), ("java.error.rosetta", vec!["1.8.9".to_string()])),
        }
        let intel = mac("x86_64", false);
        for v in [&old, &new] {
            assert_eq!(os_for(&intel, v, None).await.unwrap().java_runtime_platform(), "mac-os");
        }
    }
}
