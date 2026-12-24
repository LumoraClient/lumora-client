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
