//! The signed description of one build, and everything that is checked before it is believed.

use std::collections::HashSet;

use base64::Engine;
use ed25519_dalek::{Signature, VerifyingKey};
use serde::{Deserialize, Serialize};

use crate::error::{Error, Result};

pub const MANIFEST_VERSION: u32 = 1;
/// The system this launcher runs on, as in [`FileEntry::platform`]. macOS: one file for Apple Silicon and Intel.
pub const PLATFORM: &str = if cfg!(windows) {
    "windows-x64"
} else if cfg!(target_os = "macos") {
    "macos"
} else {
    "linux-x64"
};
const MAX_FILES: usize = 4096;
const MAX_FILE: u64 = 512 << 20;
const MAX_TOTAL: u64 = 4 << 30;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Channel {
    Production,
    Snapshot,
}

impl Channel {
    pub const ALL: [Channel; 2] = [Channel::Production, Channel::Snapshot];

    pub fn id(self) -> &'static str {
        match self {
            Channel::Production => "production",
            Channel::Snapshot => "snapshot",
        }
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Manifest {
    pub manifest_version: u32,
    pub channel: Channel,
    pub build_id: String,
    pub build_number: u64,
    pub version: String,
    #[serde(default)]
    pub commit: String,
    pub created: String,
    pub data_schema_version: u32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub min_launcher_version: Option<String>,
    #[serde(default)]
    pub minecraft_versions: Vec<String>,
    pub files: Vec<FileEntry>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct FileEntry {
    /// Relative path of plain names, separated by `/`.
    pub path: String,
    pub sha256: String,
    pub size: u64,
    #[serde(rename = "type", default, skip_serializing_if = "String::is_empty")]
    pub kind: String,
    /// Minecraft versions that need the file; empty: all.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub minecraft: Vec<String>,
    /// Mod loader that needs the file; none: Lumora's own loader (or all, if `minecraft` is empty too).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub loader: Option<String>,
    /// The only system that needs the file ([`PLATFORM`]); none: all. Launchers before this field load it on every system.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub platform: Option<String>,
}

/// Which files of a build are wanted.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Selection {
    All,
    /// Pairs of Minecraft version and mod loader (none: Lumora's own loader).
    Only(Vec<(String, Option<String>)>),
}

impl Selection {
    pub fn version(minecraft: &str, loader: Option<&str>) -> Self {
        Selection::Only(vec![(minecraft.into(), loader.map(Into::into))])
    }

    pub fn wants(&self, f: &FileEntry) -> bool {
        if f.platform.as_deref().is_some_and(|p| p != PLATFORM) {
            return false;
        }
        match self {
            Selection::All => true,
            Selection::Only(list) => {
                (f.minecraft.is_empty() && f.loader.is_none())
                    || list.iter().any(|(mc, loader)| (f.minecraft.is_empty() || f.minecraft.contains(mc)) && f.loader == *loader)
            }
        }
    }
}

/// The public keys each channel accepts. They are separate, so the key the build server uses for snapshots can never
/// sign a production build. More than one key per channel allows changing a key.
#[derive(Clone, Default)]
pub struct Keys {
    production: Vec<VerifyingKey>,
    snapshot: Vec<VerifyingKey>,
}

impl Keys {
    /// Keys as base64 of the X.509 form (as in `update-key.pub`). A key that cannot be read is an error, not ignored.
    pub fn new(production: &[&str], snapshot: &[&str]) -> Result<Self> {
        let read = |list: &[&str]| list.iter().map(|k| public_key(k)).collect::<Result<Vec<_>>>();
        Ok(Self { production: read(production)?, snapshot: read(snapshot)? })
    }

    fn of(&self, channel: Channel) -> &[VerifyingKey] {
        match channel {
            Channel::Production => &self.production,
            Channel::Snapshot => &self.snapshot,
        }
    }
}

fn public_key(text: &str) -> Result<VerifyingKey> {
    const PREFIX: [u8; 12] = [0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00];
    let der = base64::engine::general_purpose::STANDARD.decode(text.trim()).map_err(|_| Error::Signature)?;
    let raw: [u8; 32] = der.strip_prefix(&PREFIX[..]).and_then(|r| r.try_into().ok()).ok_or(Error::Signature)?;
    VerifyingKey::from_bytes(&raw).map_err(|_| Error::Signature)
}

impl Manifest {
    /// Checks the signature over the exact bytes first and reads the document only after that. It must be the build
    /// that was asked for: a valid manifest of another build or channel is refused.
    pub fn open(bytes: &[u8], signature: &str, keys: &Keys, channel: Channel, id: &str) -> Result<Self> {
        let sig = base64::engine::general_purpose::STANDARD.decode(signature.trim()).map_err(|_| Error::Signature)?;
        let sig = Signature::from_slice(&sig).map_err(|_| Error::Signature)?;
        if !keys.of(channel).iter().any(|k| k.verify_strict(bytes, &sig).is_ok()) {
            return Err(Error::Signature);
        }
        let m: Manifest = serde_json::from_slice(bytes).map_err(|e| Error::Manifest(e.to_string()))?;
        m.check()?;
        if m.channel != channel || m.build_id != id {
            return Err(Error::Manifest(format!("is for {}/{}, not {}/{id}", m.channel.id(), m.build_id, channel.id())));
        }
        Ok(m)
    }

    fn check(&self) -> Result<()> {
        let bad = |why: String| Err(Error::Manifest(why));
        if self.manifest_version != MANIFEST_VERSION {
            return bad(format!("schema {} is not supported", self.manifest_version));
        }
        if !valid_id(&self.build_id) {
            return bad("invalid build id".into());
        }
        if self.files.is_empty() || self.files.len() > MAX_FILES {
            return bad(format!("{} files", self.files.len()));
        }
        let mut seen = HashSet::new();
        let mut total = 0u64;
        for f in &self.files {
            if !valid_path(&f.path) {
                return bad(format!("invalid path {:?}", f.path));
            }
            // Windows does not distinguish upper and lower case
            if !seen.insert(f.path.to_ascii_lowercase()) {
                return bad(format!("{} is listed twice", f.path));
            }
            if !valid_sha256(&f.sha256) {
                return bad(format!("{} has no SHA-256", f.path));
            }
            if f.size == 0 || f.size > MAX_FILE {
                return bad(format!("{} has size {}", f.path, f.size));
            }
            total += f.size;
        }
        if total > MAX_TOTAL {
            return bad(format!("{total} bytes in total"));
        }
        // "a" as a file and "a/b" in a folder of that name cannot both exist
        if seen.iter().any(|p| p.match_indices('/').any(|(i, _)| seen.contains(&p[..i]))) {
            return bad("a file is also used as a folder".into());
        }
        Ok(())
    }

    pub fn file(&self, path: &str) -> Option<&FileEntry> {
        self.files.iter().find(|f| f.path == path)
    }

    pub fn wanted<'a>(&'a self, selection: &'a Selection) -> impl Iterator<Item = &'a FileEntry> + 'a {
        self.files.iter().filter(|f| selection.wants(f))
    }
}

/// Build ids become folder names: letters, digits, `.`, `-`, `_`, starting and ending with a letter or digit.
pub fn valid_id(id: &str) -> bool {
    let edge = |c: Option<char>| c.is_some_and(|c| c.is_ascii_alphanumeric());
    id.len() <= 40 && edge(id.chars().next()) && valid_name(id) && edge(id.chars().last())
}

pub fn valid_sha256(hex: &str) -> bool {
    hex.len() == 64 && hex.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

fn valid_path(path: &str) -> bool {
    path.len() <= 200 && path.split('/').all(valid_name)
}

/// One file or folder name that means the same on every system: no separators, drives, streams, `..`, hidden names,
/// trailing dots or names Windows reserves.
fn valid_name(name: &str) -> bool {
    let plain = !name.is_empty()
        && !name.starts_with('.')
        && !name.ends_with('.')
        && name.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'_' | b'+'));
    let stem = name.split('.').next().unwrap_or("").to_ascii_uppercase();
    let device = matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL")
        || (stem.len() == 4 && (stem.starts_with("COM") || stem.starts_with("LPT")) && stem.as_bytes()[3].is_ascii_digit());
    plain && !device
}

/// Compares dotted version numbers (`0.4.0` < `0.10`); anything after `-` or `+` is ignored.
pub fn version_at_least(have: &str, need: &str) -> bool {
    let parts = |v: &str| -> Vec<u64> { v.split(['-', '+']).next().unwrap_or("").split('.').map(|p| p.parse().unwrap_or(0)).collect() };
    let (mut a, mut b) = (parts(have), parts(need));
    let n = a.len().max(b.len());
    a.resize(n, 0);
    b.resize(n, 0);
    a >= b
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_and_ids() {
        for ok in ["0.3.4", "b401os", "a82d9c", "1.0.0-rc.1"] {
            assert!(valid_id(ok), "{ok}");
        }
        for bad in ["", ".", "..", "a/b", "a\\b", ".staging", "x.", "-x", "CON", "nul.1", "a b", "ä", "c:x"] {
            assert!(!valid_id(bad), "{bad}");
        }
        for ok in ["lumora-loader.jar", "addons/voice.jar"] {
            assert!(valid_path(ok), "{ok}");
        }
        for bad in ["", "/a", "a/", "../a", "a/../b", "a//b", "C:/a", "a\\..\\b", "a:stream", "LPT1.jar", "a/con", "a./b"] {
            assert!(!valid_path(bad), "{bad}");
        }
    }

    #[test]
    fn versions() {
        assert!(version_at_least("0.4.0", "0.4") && version_at_least("0.10.0", "0.9.9") && version_at_least("1.0.0-dev", "1.0.0"));
        assert!(!version_at_least("0.3.107", "0.4.0"));
    }

    #[test]
    fn selection_takes_common_files_and_the_right_jar() {
        let f = |mc: &[&str], loader: Option<&str>| FileEntry {
            path: "x".into(),
            sha256: String::new(),
            size: 1,
            kind: String::new(),
            minecraft: mc.iter().map(|s| s.to_string()).collect(),
            loader: loader.map(Into::into),
            platform: None,
        };
        let on = |platform: &str| FileEntry { platform: Some(platform.into()), ..f(&[], None) };
        for s in [Selection::All, Selection::version("26.3", None), Selection::version("1.8.9", Some("forge"))] {
            assert!(s.wants(&on(PLATFORM)) && !s.wants(&on("plan9")), "only the files of this system");
        }
        let own = Selection::version("26.3", None);
        assert!(own.wants(&f(&[], None)) && own.wants(&f(&["26.3"], None)));
        assert!(!own.wants(&f(&["26.3"], Some("fabric"))) && !own.wants(&f(&["1.8.9"], None)));
        let fabric = Selection::version("26.3", Some("fabric"));
        assert!(fabric.wants(&f(&[], None)) && fabric.wants(&f(&["26.3"], Some("fabric"))) && !fabric.wants(&f(&["26.3"], None)));
    }
}
