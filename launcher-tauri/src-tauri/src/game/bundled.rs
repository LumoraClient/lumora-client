//! The Lumora files a game starts with: those of an installed build (`crate::builds`) or the ones shipped with the
//! launcher (`bundled/`): the Lumora Client per version and the Lumora Loader.
//! `bundled-mods.json` maps each file name to its SHA-512 (written by the Gradle build), so a tampered or truncated
//! file is refused. Same format and checks as the Java launcher's `BundledMods`, `ModInstaller` and `BuiltInAddons`.

use std::collections::HashMap;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use super::catalog::Artifact;
use super::error::{bail, GResult, GameError};
use super::hashing::{self, Algo, Expected};
use crate::fsutil;

pub const INDEX: &str = "bundled-mods.json";
pub const LOADER_JAR: &str = "lumora-loader.jar";
/// The voice chat of builds from before it became an addon of the store; newer builds do not have it.
pub const VOICE: &str = "lumora-voice.jar";
/// The encryption library for the game; none for systems without one, where nothing takes its place.
pub const E2EE: Option<&str> = if cfg!(windows) {
    Some("lumora-e2ee-windows-x64.dll")
} else if cfg!(target_os = "macos") {
    Some("lumora-e2ee-macos.dylib")
} else if cfg!(all(target_os = "linux", target_arch = "x86_64")) {
    Some("lumora-e2ee-linux-x64.so")
} else {
    None
};
pub const MANAGED_LIST: &str = ".lumora-managed.json";

/// Where the Lumora files come from.
#[derive(Clone, Debug)]
pub enum Source {
    /// The launcher's `bundled` folder with its SHA-512 index.
    Shipped(PathBuf),
    /// The files of an installed build; hashes from its signed manifest.
    Build { dir: PathBuf, hashes: HashMap<String, Expected> },
}

impl Source {
    pub fn open(&self) -> GResult<Bundled> {
        match self {
            Source::Shipped(dir) => Bundled::open(dir),
            Source::Build { dir, hashes } => Ok(Bundled { dir: dir.clone(), hashes: hashes.clone() }),
        }
    }
}

pub struct Bundled {
    dir: PathBuf,
    hashes: HashMap<String, Expected>,
}

impl Bundled {
    pub fn open(dir: &Path) -> GResult<Self> {
        let index = dir.join(INDEX);
        let text = std::fs::read_to_string(&index).map_err(|_| GameError::new("play.error.bundled_missing", &[]))?;
        let index: HashMap<String, String> = serde_json::from_str(&text)?;
        let hashes = index.into_iter().map(|(n, h)| Ok((n, Expected::sha512(&h).map_err(GameError::tech)?))).collect::<GResult<_>>()?;
        Ok(Self { dir: dir.to_path_buf(), hashes })
    }

    pub fn contains(&self, name: &str) -> bool {
        self.hashes.contains_key(name)
    }

    /// The file, after its hash matched.
    pub fn verified(&self, name: &str) -> GResult<PathBuf> {
        let Some(expected) = self.hashes.get(name) else { bail!("Lumora component {name} is not part of this build") };
        let file = fsutil::resolve_inside(&self.dir, name)?;
        if !hashing::matches(&file, expected) {
            return Err(GameError::new("play.error.bundled_corrupt", &[&name]));
        }
        Ok(file)
    }

    /// The content of the file, after its hash matched. A Linux package has the library as `<name>.gz`: the tool that
    /// makes the AppImage rewrites every library it finds (scripts/setup.mjs).
    fn read(&self, name: &str) -> GResult<Vec<u8>> {
        let Some(expected) = self.hashes.get(name) else { bail!("Lumora component {name} is not part of this build") };
        let data = match std::fs::read(fsutil::resolve_inside(&self.dir, name)?) {
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => unpack(&fsutil::resolve_inside(&self.dir, &format!("{name}.gz"))?)?,
            other => other?,
        };
        if hashing::bytes(&data, expected.algo) != expected.hex {
            return Err(GameError::new("play.error.bundled_corrupt", &[&name]));
        }
        Ok(data)
    }
}

/// At most as much as the game loads (`Library.java`).
fn unpack(file: &Path) -> std::io::Result<Vec<u8>> {
    use std::io::Read;
    let mut data = Vec::new();
    flate2::read::GzDecoder::new(std::fs::File::open(file)?).take(64 << 20).read_to_end(&mut data)?;
    Ok(data)
}

#[derive(Serialize, Deserialize, Default)]
struct Managed {
    #[serde(default)]
    files: Vec<String>,
}

/// Puts exactly the profile's (bundled) jars into `dir`: copies what is missing or differs, removes jars the launcher
/// placed earlier that are no longer part of the profile and leaves the player's own files alone.
pub fn install_mods(bundled: &Bundled, artifacts: &[Artifact], dir: &Path) -> GResult<Vec<PathBuf>> {
    let mut sources: Vec<(String, PathBuf)> = Vec::new();
    for a in artifacts {
        if a.source != "BUNDLED" {
            bail!("Artifact {} has source {}, which this launcher cannot install yet", a.id, a.source);
        }
        sources.push((a.file_name.clone(), bundled.verified(&a.file_name)?));
    }
    place(sources, dir)
}

/// Puts exactly these verified files (name, source) into `dir` and removes what the launcher placed there earlier.
pub fn place(sources: Vec<(String, PathBuf)>, dir: &Path) -> GResult<Vec<PathBuf>> {
    std::fs::create_dir_all(dir)?;
    let managed_file = dir.join(MANAGED_LIST);
    let previous: Managed = std::fs::read_to_string(&managed_file).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
    for old in previous.files {
        if sources.iter().any(|(n, _)| *n == old) {
            continue;
        }
        if let Ok(p) = fsutil::resolve_inside(dir, &old) {
            if std::fs::remove_file(&p).is_ok() {
                log::info!("Removed file no longer part of the profile: {old}");
            }
        }
    }
    let mut out = Vec::new();
    for (name, src) in &sources {
        let target = fsutil::resolve_inside(dir, name)?;
        let want = hashing::file(src, Algo::Sha512)?;
        if !hashing::matches(&target, &Expected { algo: Algo::Sha512, hex: want }) {
            let tmp = dir.join(format!("{name}.tmp"));
            std::fs::copy(src, &tmp)?;
            std::fs::rename(&tmp, &target)?;
        }
        out.push(target);
    }
    let now = Managed { files: sources.into_iter().map(|(n, _)| n).collect() };
    fsutil::write_atomically(&managed_file, serde_json::to_string_pretty(&now)?.as_bytes())?;
    Ok(out)
}

/// `-Dlumora.builtinAddons=<copy>` for an older build that still brings LumoraVoice, else None (also when the file is
/// broken: the game starts without it).
/// The game gets a copy named after its hash in `<lumora>/builtin/`, since a running game keeps its file locked.
pub fn builtin_addons_prop(bundled: &Bundled, lumora_dir: &Path) -> Option<String> {
    if !bundled.contains(VOICE) {
        remove_staged(&lumora_dir.join("builtin"), None);
        return None;
    }
    let staged = bundled.verified(VOICE).and_then(|src| stage(&src, &lumora_dir.join("builtin")));
    match staged {
        Ok(p) => Some(format!("-Dlumora.builtinAddons={}", p.display())),
        Err(e) => {
            log::warn!("LumoraVoice could not be prepared: {e}");
            None
        }
    }
}

/// Puts the encryption library into `<lumora>/native/` for the game and returns the system properties that name it, none
/// when the build has no library or it cannot be prepared: the game says so and starts without it. The copy is named
/// after its hash, since a running game keeps its file locked. `tidy`: no game runs that could still want an older one.
pub fn native_props(bundled: &Bundled, lumora_dir: &Path, tidy: bool) -> Vec<String> {
    let Some(name) = E2EE.filter(|n| bundled.contains(n)) else { return Vec::new() };
    match stage_native(bundled, name, &lumora_dir.join("native"), tidy) {
        Ok((file, hash)) => {
            let file = std::path::absolute(&file).unwrap_or(file);
            vec![format!("-Dlumora.e2ee.library={}", file.display()), format!("-Dlumora.e2ee.sha256={hash}")]
        }
        Err(e) => {
            log::warn!("The encryption library could not be prepared: {e}");
            Vec::new()
        }
    }
}

const NATIVE: &str = "lumora-e2ee-";

fn stage_native(bundled: &Bundled, name: &str, dir: &Path, tidy: bool) -> GResult<(PathBuf, String)> {
    // read once: what was checked is what gets written
    let data = bundled.read(name)?;
    let hash = hashing::bytes(&data, Algo::Sha256);
    let extension = Path::new(name).extension().and_then(|e| e.to_str()).unwrap_or("bin");
    let target = dir.join(format!("{NATIVE}{}.{extension}", &hash[..16]));
    if !hashing::matches(&target, &Expected { algo: Algo::Sha256, hex: hash.clone() }) {
        std::fs::create_dir_all(dir)?;
        fsutil::write_atomically(&target, &data)?;
    }
    if tidy {
        for e in std::fs::read_dir(dir).into_iter().flatten().flatten() {
            if e.file_name().to_string_lossy().starts_with(NATIVE) && e.path() != target {
                let _ = std::fs::remove_file(e.path()); // Windows refuses while a game has it loaded
            }
        }
    }
    Ok((target, hash))
}

fn stage(src: &Path, dir: &Path) -> GResult<PathBuf> {
    std::fs::create_dir_all(dir)?;
    let hash = hashing::file(src, Algo::Sha256)?;
    let target = dir.join(format!("lumora-voice-{}.jar", &hash[..16]));
    let same = std::fs::metadata(&target).ok().zip(std::fs::metadata(src).ok()).is_some_and(|(a, b)| a.is_file() && a.len() == b.len());
    if !same {
        let tmp = dir.join(format!("{}.tmp", target.file_name().and_then(|n| n.to_str()).unwrap_or("voice")));
        std::fs::copy(src, &tmp)?;
        std::fs::rename(&tmp, &target)?;
    }
    remove_staged(dir, Some(&target));
    Ok(target)
}

/// Removes the copies of the voice chat in `dir` except `keep`.
fn remove_staged(dir: &Path, keep: Option<&Path>) {
    for e in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        let name = e.file_name().to_string_lossy().to_string();
        if name.starts_with("lumora-voice-") && name.ends_with(".jar") && Some(e.path().as_path()) != keep {
            // still used by a running game: removed next time
            let _ = std::fs::remove_file(e.path());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn bundle(dir: &Path, files: &[(&str, &[u8])]) -> Bundled {
        let mut idx = HashMap::new();
        for (n, data) in files {
            std::fs::write(dir.join(n), data).unwrap();
            idx.insert(n.to_string(), hashing::bytes(data, Algo::Sha512));
        }
        std::fs::write(dir.join(INDEX), serde_json::to_string(&idx).unwrap()).unwrap();
        Bundled::open(dir).unwrap()
    }

    fn art(name: &str) -> Artifact {
        Artifact { id: name.into(), source: "BUNDLED".into(), file_name: name.into(), ..Default::default() }
    }

    #[test]
    fn refuses_tampered_files() {
        let d = tempfile::tempdir().unwrap();
        let b = bundle(d.path(), &[("a.jar", b"one")]);
        assert!(b.verified("a.jar").is_ok());
        std::fs::write(d.path().join("a.jar"), b"two").unwrap();
        assert_eq!(b.verified("a.jar").unwrap_err().key, "play.error.bundled_corrupt");
        assert!(b.verified("missing.jar").is_err());
    }

    #[test]
    fn installs_and_cleans_managed_jars_only() {
        let src = tempfile::tempdir().unwrap();
        let b = bundle(src.path(), &[("a.jar", b"one"), ("b.jar", b"two")]);
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(dir.path().join("mine.jar"), b"player").unwrap();
        install_mods(&b, &[art("a.jar"), art("b.jar")], dir.path()).unwrap();
        assert!(dir.path().join("b.jar").is_file());
        install_mods(&b, &[art("a.jar")], dir.path()).unwrap();
        assert!(!dir.path().join("b.jar").exists(), "no longer part of the profile");
        assert!(dir.path().join("mine.jar").exists(), "player's own file stays");
    }

    #[test]
    fn stages_voice_by_hash() {
        let src = tempfile::tempdir().unwrap();
        let b = bundle(src.path(), &[(VOICE, b"voice")]);
        let lumora = tempfile::tempdir().unwrap();
        std::fs::create_dir_all(lumora.path().join("builtin")).unwrap();
        std::fs::write(lumora.path().join("builtin").join("lumora-voice-old.jar"), b"x").unwrap();
        let prop = builtin_addons_prop(&b, lumora.path()).unwrap();
        assert!(prop.starts_with("-Dlumora.builtinAddons="));
        let files: Vec<_> = std::fs::read_dir(lumora.path().join("builtin")).unwrap().flatten().collect();
        assert_eq!(files.len(), 1);
    }

    #[test]
    fn the_encryption_library_is_checked_and_older_ones_go_only_when_no_game_runs() {
        let Some(name) = E2EE else { return };
        let (src, lumora) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let native = || files(&lumora.path().join("native"));
        let b = bundle(src.path(), &[(name, b"one")]);
        let first = native_props(&b, lumora.path(), true);
        let hash = hashing::bytes(b"one", Algo::Sha256);
        assert_eq!(first[1], format!("-Dlumora.e2ee.sha256={hash}"));
        let file = PathBuf::from(first[0].strip_prefix("-Dlumora.e2ee.library=").unwrap());
        assert!(file.is_absolute() && file.starts_with(lumora.path()) && std::fs::read(&file).unwrap() == b"one");
        std::fs::write(&file, b"two").unwrap();
        assert_eq!(native_props(&b, lumora.path(), true), first);
        assert_eq!(std::fs::read(&file).unwrap(), b"one", "a changed copy is replaced");
        std::fs::write(lumora.path().join("native/mine.txt"), b"x").unwrap();
        let newer = bundle(src.path(), &[(name, b"three")]);
        native_props(&newer, lumora.path(), false);
        assert_eq!(native().len(), 3, "a running game may load the older one any moment");
        native_props(&newer, lumora.path(), true);
        assert_eq!(native().len(), 2);
        // packed, as in the packages for Linux
        let pack = |data: &[u8]| {
            use std::io::Write;
            let mut w = flate2::write::GzEncoder::new(std::fs::File::create(src.path().join(format!("{name}.gz"))).unwrap(), flate2::Compression::best());
            w.write_all(data).unwrap();
            w.finish().unwrap();
        };
        let before = native_props(&newer, lumora.path(), true);
        pack(b"three");
        std::fs::remove_file(src.path().join(name)).unwrap();
        assert_eq!(native_props(&newer, lumora.path(), true), before);
        pack(b"other");
        assert!(native_props(&newer, lumora.path(), true).is_empty(), "the hash is the one of the library");
        std::fs::write(src.path().join(name), b"bad").unwrap();
        assert!(native_props(&newer, lumora.path(), true).is_empty());
        assert!(native_props(&bundle(src.path(), &[("a.jar", b"x")]), lumora.path(), true).is_empty(), "an older build");
    }

    fn files(dir: &Path) -> Vec<PathBuf> {
        std::fs::read_dir(dir).unwrap().map(|e| e.unwrap().path()).collect()
    }

    #[test]
    fn a_build_without_voice_leaves_no_copy_behind() {
        let src = tempfile::tempdir().unwrap();
        let lumora = tempfile::tempdir().unwrap();
        let dir = lumora.path().join("builtin");
        let b = bundle(src.path(), &[("a.jar", b"one")]);
        assert!(builtin_addons_prop(&b, lumora.path()).is_none(), "no folder yet");
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("lumora-voice-old.jar"), b"x").unwrap();
        std::fs::write(dir.join("other.jar"), b"x").unwrap();
        assert!(builtin_addons_prop(&b, lumora.path()).is_none());
        assert!(!dir.join("lumora-voice-old.jar").exists());
        assert!(dir.join("other.jar").exists(), "only the voice chat's own copies");
    }
}
