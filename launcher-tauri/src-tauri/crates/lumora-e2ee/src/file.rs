//! Files that go with a message. Each one is encrypted with a key of its own before it leaves this computer; the key and the
//! hash of what the server gets are in the message, so only who can read that can open the file, and nobody can swap it.

use std::fs;
use std::path::Path;

use base64::prelude::{Engine, BASE64_STANDARD as B64};
use chacha20poly1305::aead::{Aead, KeyInit};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use serde::{Serialize, Serializer};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::content::line;
use crate::courier::{hex, text};
use crate::history::Hex;
use crate::picture::{self, FileKind};
use crate::wire::{random_key, Reader};
use crate::{Error, Result};

/// Files of one message.
pub const MAX_FILES: usize = 10;
/// Characters of a name.
pub const MAX_FILE_NAME: usize = 255;
/// Bytes of one file before it is encrypted.
pub const MAX_FILE: usize = 25 * 1024 * 1024;
const TAG: usize = 16;
/// A key is used for one file only, so there is nothing a nonce has to tell apart.
const NONCE: [u8; 24] = [0; 24];

/// What the player gets to see of a file. No `Debug`: it holds the key.
#[derive(Clone, PartialEq, Eq)]
pub struct FileRef {
    /// Given by the server.
    pub id: [u8; 16],
    pub key: [u8; 32],
    /// SHA-256 of the encrypted file.
    pub hash: [u8; 32],
    /// Bytes of the file itself; it was filled up, so the server does not know it exactly.
    pub size: u32,
    pub kind: FileKind,
    /// Of a picture.
    pub width: u16,
    pub height: u16,
    pub name: String,
}

impl Serialize for FileRef {
    /// Without the key: this is for showing.
    fn serialize<S: Serializer>(&self, out: S) -> std::result::Result<S::Ok, S::Error> {
        json!({
            "id": Hex(&self.id).to_string(), "name": self.name, "size": self.size, "kind": self.kind, "width": self.width, "height": self.height,
        })
        .serialize(out)
    }
}

impl FileRef {
    /// Everything, for the part of the client that loads it.
    pub fn json(&self) -> Value {
        let mut all = serde_json::to_value(self).unwrap_or_default();
        all["key"] = B64.encode(self.key).into();
        all["hash"] = B64.encode(self.hash).into();
        all
    }

    pub fn from_json(value: &Value) -> Result<Self> {
        let bytes = |key| B64.decode(text(value, key)).ok().and_then(|bytes| bytes.try_into().ok()).ok_or(Error::Invalid);
        let number = |key: &str| value.get(key).and_then(Value::as_u64).unwrap_or_default();
        let kind = value.get("kind").cloned().unwrap_or_default();
        Self {
            id: hex(text(value, "id")).ok_or(Error::Invalid)?,
            key: bytes("key")?,
            hash: bytes("hash")?,
            size: u32::try_from(number("size")).map_err(|_| Error::Invalid)?,
            kind: serde_json::from_value(kind).map_err(|_| Error::Invalid)?,
            width: u16::try_from(number("width")).map_err(|_| Error::Invalid)?,
            height: u16::try_from(number("height")).map_err(|_| Error::Invalid)?,
            name: text(value, "name").into(),
        }
        .checked()
    }

    pub(crate) fn checked(mut self) -> Result<Self> {
        self.name = file_name(&self.name);
        if self.size == 0 || self.size as usize > MAX_FILE {
            return Err(Error::Invalid);
        }
        let shown = self.width > 0 && self.height > 0;
        if self.kind != FileKind::File && !shown {
            self.kind = FileKind::File;
        }
        if self.kind == FileKind::File {
            (self.width, self.height) = (0, 0);
        }
        Ok(self)
    }

    pub(crate) fn write(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.id);
        out.extend_from_slice(&self.key);
        out.extend_from_slice(&self.hash);
        out.extend_from_slice(&self.size.to_be_bytes());
        out.push(FileKind::ALL.iter().position(|kind| *kind == self.kind).unwrap_or_default() as u8);
        out.extend_from_slice(&self.width.to_be_bytes());
        out.extend_from_slice(&self.height.to_be_bytes());
        out.extend_from_slice(&(self.name.len() as u16).to_be_bytes());
        out.extend_from_slice(self.name.as_bytes());
    }

    pub(crate) fn read(reader: &mut Reader) -> Result<Self> {
        let (id, key, hash) = (reader.take()?, reader.take()?, reader.take()?);
        let size = reader.u32()?;
        // one of a newer build can still be saved
        let kind = FileKind::ALL.get(usize::from(reader.u8()?)).copied().unwrap_or_default();
        let (width, height) = (u16::from_be_bytes(reader.take()?), u16::from_be_bytes(reader.take()?));
        let n = usize::from(u16::from_be_bytes(reader.take()?));
        Self { id, key, hash, size, kind, width, height, name: reader.text(n)? }.checked()
    }
}

/// A list of files as in a message, for the database.
pub(crate) fn write_all(files: &[FileRef]) -> Vec<u8> {
    let mut out = vec![files.len() as u8];
    files.iter().for_each(|file| file.write(&mut out));
    out
}

pub(crate) fn read_all(reader: &mut Reader) -> Result<Vec<FileRef>> {
    let n = usize::from(reader.u8()?);
    if n > MAX_FILES {
        return Err(Error::Invalid);
    }
    (0..n).map(|_| FileRef::read(reader)).collect()
}

/// A name that is only a name on every system: no folders, nothing a system treats in its own way.
pub fn file_name(name: &str) -> String {
    let plain: String = name.chars().map(|c| if matches!(c, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|') { '_' } else { c }).collect();
    let cleaned = line(&plain.chars().take(4 * MAX_FILE_NAME).collect::<String>(), usize::MAX).unwrap_or_default();
    let cleaned = cleaned.trim_matches(['.', ' ']);
    // too long: the end says what it is
    let n = cleaned.chars().count();
    let short: String = if n <= MAX_FILE_NAME {
        cleaned.into()
    } else {
        let end: String = cleaned.rfind('.').map(|at| &cleaned[at..]).filter(|end| end.chars().count() <= 16).unwrap_or_default().into();
        cleaned.chars().take(MAX_FILE_NAME - end.chars().count()).chain(end.chars()).collect()
    };
    let stem = short.split('.').next().unwrap_or_default().trim_end().to_lowercase();
    let numbered = |device| stem.strip_prefix(device).is_some_and(|rest| rest.chars().count() == 1 && rest.chars().all(char::is_numeric));
    let device = matches!(stem.as_str(), "con" | "prn" | "aux" | "nul") || numbered("com") || numbered("lpt");
    match short.as_str() {
        "" => "file".into(),
        short if device => format!("_{short}").chars().take(MAX_FILE_NAME).collect(),
        short => short.into(),
    }
}

/// A file that is ready for the server, which gives it its ID.
pub struct SealedFile {
    pub file: FileRef,
    /// For the server.
    pub data: Vec<u8>,
}

/// Bytes the server gets for a file of this size: the first few bits of the size and nothing more ("Padmé").
pub fn sealed_size(size: usize) -> usize {
    let size = size.max(512);
    let exponent = size.ilog2();
    let hidden = exponent - (exponent.ilog2() + 1);
    size.next_multiple_of(1 << hidden) + TAG
}

/// Encrypts a file. A picture loses everything a camera or a program wrote into it; one that is damaged is refused, because then
/// nobody knows what else is in it.
pub fn seal_file(name: &str, data: Vec<u8>) -> Result<SealedFile> {
    if data.is_empty() || data.len() > MAX_FILE {
        return Err(Error::Invalid);
    }
    let kind = FileKind::of(&data);
    let (mut data, width, height) = match kind {
        FileKind::File => (data, 0, 0),
        _ => picture::clean(kind, &data).map(|clean| (clean.data, clean.width, clean.height)).ok_or(Error::Corrupt)?,
    };
    let size = data.len();
    if size > MAX_FILE {
        return Err(Error::Invalid);
    }
    data.resize(sealed_size(size) - TAG, 0);
    let key = random_key()?;
    let sealed = XChaCha20Poly1305::new((&*key).into()).encrypt(&XNonce::from(NONCE), data.as_slice()).map_err(|_| Error::Unavailable)?;
    let hash = Sha256::digest(&sealed).into();
    let file = FileRef { id: [0; 16], key: *key, hash, size: size as u32, kind, width, height, name: file_name(name) };
    Ok(SealedFile { file, data: sealed })
}

/// Decrypts what came from the server, if it is what the message says.
pub fn open_file(file: &FileRef, sealed: &[u8]) -> Result<Zeroizing<Vec<u8>>> {
    let size = file.size as usize;
    if size > MAX_FILE || sealed.len() != sealed_size(size) || Sha256::digest(sealed).as_slice() != file.hash {
        return Err(Error::Invalid);
    }
    let mut data = XChaCha20Poly1305::new((&file.key).into()).decrypt(&XNonce::from(NONCE), sealed).map_err(|_| Error::Invalid)?;
    data.truncate(size);
    Ok(Zeroizing::new(data))
}

/// The same for a picture that is to be shown: only if it is one of the formats we know, and without anything else in it.
pub fn open_picture(file: &FileRef, sealed: &[u8]) -> Result<Vec<u8>> {
    clean_picture(&open_file(file, sealed)?)
}

/// A picture without anything else in it.
pub fn clean_picture(data: &[u8]) -> Result<Vec<u8>> {
    picture::clean(FileKind::of(data), data).map(|clean| clean.data).ok_or(Error::Invalid)
}

/// Reads a file of this computer, but never more than can be sent.
pub fn read_file(path: &Path) -> Result<Vec<u8>> {
    let about = fs::metadata(path)?;
    if !about.is_file() || about.len() == 0 || about.len() > MAX_FILE as u64 {
        return Err(Error::Invalid);
    }
    Ok(fs::read(path)?)
}
