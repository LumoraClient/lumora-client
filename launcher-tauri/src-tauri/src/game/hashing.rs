//! File and data hashes (SHA-1 from Mojang, SHA-512 for bundled and Modrinth files, SHA-256 for names).

use std::fs::File;
use std::io::{self, Read};
use std::path::Path;

use sha1::Sha1;
use sha2::{Digest, Sha256, Sha512};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Algo {
    Sha1,
    Sha256,
    Sha512,
}

/// An expected hash (lower-case hex), checked for the right length.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Expected {
    pub algo: Algo,
    pub hex: String,
}

impl Expected {
    pub fn new(algo: Algo, hex: &str) -> Result<Self, String> {
        let len = match algo {
            Algo::Sha1 => 40,
            Algo::Sha256 => 64,
            Algo::Sha512 => 128,
        };
        let hex = hex.trim().to_ascii_lowercase();
        if hex.len() != len || !hex.chars().all(|c| c.is_ascii_hexdigit()) {
            return Err(format!("invalid {algo:?} hash: {hex}"));
        }
        Ok(Self { algo, hex })
    }

    pub fn sha1(hex: &str) -> Result<Self, String> {
        Self::new(Algo::Sha1, hex)
    }

    pub fn sha256(hex: &str) -> Result<Self, String> {
        Self::new(Algo::Sha256, hex)
    }

    pub fn sha512(hex: &str) -> Result<Self, String> {
        Self::new(Algo::Sha512, hex)
    }
}

/// Incremental hasher for one algorithm.
pub enum Hasher {
    Sha1(Sha1),
    Sha256(Sha256),
    Sha512(Sha512),
}

impl Hasher {
    pub fn new(algo: Algo) -> Self {
        match algo {
            Algo::Sha1 => Self::Sha1(Sha1::new()),
            Algo::Sha256 => Self::Sha256(Sha256::new()),
            Algo::Sha512 => Self::Sha512(Sha512::new()),
        }
    }

    pub fn update(&mut self, data: &[u8]) {
        match self {
            Self::Sha1(h) => h.update(data),
            Self::Sha256(h) => h.update(data),
            Self::Sha512(h) => h.update(data),
        }
    }

    pub fn finish(self) -> String {
        match self {
            Self::Sha1(h) => hex::encode(h.finalize()),
            Self::Sha256(h) => hex::encode(h.finalize()),
            Self::Sha512(h) => hex::encode(h.finalize()),
        }
    }
}

pub fn bytes(data: &[u8], algo: Algo) -> String {
    let mut h = Hasher::new(algo);
    h.update(data);
    h.finish()
}

pub fn file(path: &Path, algo: Algo) -> io::Result<String> {
    let mut f = File::open(path)?;
    let mut h = Hasher::new(algo);
    let mut buf = vec![0u8; 256 * 1024];
    loop {
        let n = f.read(&mut buf)?;
        if n == 0 {
            break;
        }
        h.update(&buf[..n]);
    }
    Ok(h.finish())
}

/// Whether `path` exists and has the expected hash.
pub fn matches(path: &Path, expected: &Expected) -> bool {
    path.is_file() && file(path, expected.algo).map(|h| h == expected.hex).unwrap_or(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn known_hashes() {
        assert_eq!(bytes(b"abc", Algo::Sha1), "a9993e364706816aba3e25717850c26c9cd0d89d");
        assert!(bytes(b"abc", Algo::Sha512).starts_with("ddaf35a193617aba"));
        assert!(Expected::sha1("A9993E364706816ABA3E25717850C26C9CD0D89D").is_ok());
        assert!(Expected::sha1("abc").is_err());
    }

    #[test]
    fn file_matches() {
        let d = tempfile::tempdir().unwrap();
        let f = d.path().join("x");
        std::fs::write(&f, b"abc").unwrap();
        assert!(matches(&f, &Expected::sha1("a9993e364706816aba3e25717850c26c9cd0d89d").unwrap()));
        assert!(!matches(&d.path().join("missing"), &Expected::sha1("a9993e364706816aba3e25717850c26c9cd0d89d").unwrap()));
    }
}
