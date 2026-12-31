//! Big endian, fixed lengths, and signatures that say what they are for.

use ed25519_dalek::{Signature, VerifyingKey};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::{DeviceId, Error, PublicKey, Result};

/// `opaque x<V>` of RFC 9420, section 2.1.2, with the shortest length.
fn vector(out: &mut Vec<u8>, bytes: &[u8]) {
    let n = bytes.len();
    // our contents have at most a few KB
    assert!(n < 1 << 30, "too long");
    match n {
        0..=0x3f => out.push(n as u8),
        0x40..=0x3fff => out.extend_from_slice(&(n as u16 | 0x4000).to_be_bytes()),
        _ => out.extend_from_slice(&(n as u32 | 0x8000_0000).to_be_bytes()),
    }
    out.extend_from_slice(bytes);
}

/// The form of `SignContent` in RFC 9420. The labels of MLS begin with "MLS 1.0 ", so no signature fits both.
pub(crate) fn labeled(label: &str, content: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(content.len() + label.len() + 20);
    vector(&mut out, format!("Lumora 1.0 {label}").as_bytes());
    vector(&mut out, content);
    out
}

pub(crate) fn hash(label: &str, content: &[u8]) -> [u8; 32] {
    Sha256::digest(labeled(label, content)).into()
}

/// Checks a signature with one of our labels, strictly: nobody can make a second valid one out of it, and Java accepts
/// exactly the same ones.
pub fn verify_signature(key: &PublicKey, label: &str, content: &[u8], signature: &[u8]) -> Result<()> {
    if !canonical(key) || !signature.first_chunk().is_some_and(canonical) {
        return Err(Error::Invalid);
    }
    let key = VerifyingKey::from_bytes(key).map_err(|_| Error::Invalid)?;
    let signature = Signature::from_slice(signature).map_err(|_| Error::Invalid)?;
    key.verify_strict(&labeled(label, content), &signature).map_err(|_| Error::Invalid)
}

/// The coordinate in these bytes is smaller than the prime 2^255 - 19; the top bit is a sign.
fn canonical(point: &[u8; 32]) -> bool {
    point[31] & 0x7f != 0x7f || point[1..31].iter().any(|byte| *byte != 0xff) || point[0] < 0xed
}

pub fn device_id(key: &PublicKey) -> DeviceId {
    first(&hash("DeviceId", key))
}

pub(crate) fn first<const N: usize>(bytes: &[u8]) -> [u8; N] {
    let mut out = [0; N];
    out.copy_from_slice(&bytes[..N]);
    out
}

/// Random bytes of the system.
pub fn random<const N: usize>() -> Result<[u8; N]> {
    let mut out = [0; N];
    getrandom::fill(&mut out).map_err(|_| Error::Unavailable)?;
    Ok(out)
}

/// A random secret; the same as [`random`], but wiped when it is dropped.
pub fn random_key() -> Result<Zeroizing<[u8; 32]>> {
    let mut out = Zeroizing::new([0; 32]);
    getrandom::fill(out.as_mut_slice()).map_err(|_| Error::Unavailable)?;
    Ok(out)
}

pub(crate) struct Reader<'a>(pub &'a [u8]);

impl Reader<'_> {
    pub fn take<const N: usize>(&mut self) -> Result<[u8; N]> {
        let (head, tail) = self.0.split_first_chunk::<N>().ok_or(Error::Invalid)?;
        self.0 = tail;
        Ok(*head)
    }

    pub fn u8(&mut self) -> Result<u8> {
        Ok(self.take::<1>()?[0])
    }

    /// Java has no unsigned numbers: the upper half is refused everywhere, so nobody ever sees a negative one.
    pub fn u32(&mut self) -> Result<u32> {
        let n = u32::from_be_bytes(self.take()?);
        if n > i32::MAX as u32 { Err(Error::Invalid) } else { Ok(n) }
    }

    pub fn u64(&mut self) -> Result<u64> {
        let n = u64::from_be_bytes(self.take()?);
        if n > i64::MAX as u64 { Err(Error::Invalid) } else { Ok(n) }
    }

    pub fn flag(&mut self) -> Result<bool> {
        match self.u8()? {
            0 => Ok(false),
            1 => Ok(true),
            _ => Err(Error::Invalid),
        }
    }

    pub fn text(&mut self, bytes: usize) -> Result<String> {
        let (text, rest) = self.0.split_at_checked(bytes).ok_or(Error::Invalid)?;
        self.0 = rest;
        Ok(std::str::from_utf8(text).map_err(|_| Error::Invalid)?.to_owned())
    }

    pub fn end(&self) -> Result<()> {
        if self.0.is_empty() { Ok(()) } else { Err(Error::Invalid) }
    }
}

pub(crate) fn now_ms() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64)
}
