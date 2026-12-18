//! Java for the game: Mojang's official runtimes (all.json -> component manifest (SHA-1) -> files (SHA-1 each)) in
//! `runtime/<component>/<platform>`, as the Java launcher's `JavaRuntimeInstaller`, or a java executable the player
//! chose, whose version is asked from the executable itself.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::time::Duration;

use serde::Deserialize;

use super::download::{Downloader, ProgressFn, Task, Verify};
use super::error::{bail, GResult, GameError};
use super::hashing::Expected;
use super::mojang::{inside, Os};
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
            // symbolic links only exist in the macOS and Linux runtimes; they follow with those platforms
            "link" => {}
            other => bail!("Unknown runtime entry type '{other}' for {name}"),
        }
    }
    // a runtime whose manifest changed since the last install is always fully re-verified
    let same = std::fs::read_to_string(&marker).map(|s| s.trim() == entry.manifest.sha1).unwrap_or(false);
    dl.download_all(tasks, if same { verify } else { Verify::Full }, progress).await?;
    #[cfg(unix)]
    for (name, f) in &manifest.files {
        use std::os::unix::fs::PermissionsExt;
        if f.kind == "file" && name.contains("bin/") {
            let _ = std::fs::set_permissions(home.join(name), std::fs::Permissions::from_mode(0o755));
        }
    }
    fsutil::write_atomically(&marker, entry.manifest.sha1.as_bytes())?;
    if !exe.is_file() {
        bail!("Java runtime installed but executable missing: {}", exe.display());
    }
    Ok(exe)
}

fn select(all: &str, component: &str, os: &Os) -> GResult<Entry> {
    let v: serde_json::Value = serde_json::from_str(all)?;
    let list = v.get(os.java_runtime_platform()).and_then(|p| p.get(component)).and_then(|c| c.as_array());
    let Some(first) = list.and_then(|l| l.first()) else {
        bail!("Mojang provides no Java runtime '{component}' for platform {}", os.java_runtime_platform());
    };
    Ok(serde_json::from_value(first.clone())?)
}

/// Feature version of a java executable, asked from the executable (`-XshowSettings:properties -version`).
pub async fn probe_major(java: &Path) -> GResult<u32> {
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
    #[cfg(windows)]
    cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    let out = match tokio::time::timeout(Duration::from_secs(20), cmd.output()).await {
        Ok(Ok(o)) => o,
        Ok(Err(e)) => bail!("{}: {e}", exe.display()),
        Err(_) => return Err(GameError::new("java.error.timeout", &[&exe.display()])),
    };
    let text = format!("{}{}", String::from_utf8_lossy(&out.stdout), String::from_utf8_lossy(&out.stderr));
    parse_major(&text).ok_or_else(|| GameError::new("java.error.version", &[]))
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
}
