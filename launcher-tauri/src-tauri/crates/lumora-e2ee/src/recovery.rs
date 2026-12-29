use bech32::primitives::decode::CheckedHrpstring;
use bech32::{Bech32m, Hrp};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use hkdf::Hkdf;
use sha2::Sha256;
use zeroize::Zeroizing;

use crate::wire::{random, random_key, Reader};
use crate::{Account, Error, Identity, PublicKey, Result};

const PREFIX: Hrp = Hrp::parse_unchecked("lumora");
const LABEL: &[u8] = b"Lumora 1.0 Recovery";
/// Bytes of a sealed identity: version, salt, nonce, key and tag.
pub const RECOVERY_BLOB: usize = 1 + 16 + 24 + 48;

/// 32 random bytes that only the player has. They seal the identity for the server to keep.
pub struct RecoveryKey(Zeroizing<[u8; 32]>);

impl RecoveryKey {
    pub fn create() -> Result<Self> {
        Ok(Self(random_key()?))
    }

    /// What the player typed. The checksum finds typing errors, spaces and line breaks do not matter.
    pub fn parse(text: &str) -> Result<Self> {
        if text.len() > 256 {
            return Err(Error::Invalid);
        }
        let mut plain = Zeroizing::new(String::with_capacity(text.len()));
        plain.extend(text.chars().filter(|c| !c.is_whitespace()));
        let checked = CheckedHrpstring::new::<Bech32m>(&plain).map_err(|_| Error::Invalid)?;
        if checked.hrp() != PREFIX || checked.byte_iter().len() != 32 {
            return Err(Error::Invalid);
        }
        let mut key = Zeroizing::new([0; 32]);
        for (to, from) in key.iter_mut().zip(checked.byte_iter()) {
            *to = from;
        }
        let key = Self(key);
        // also the unused bits at the end have to be right
        if key.text().eq_ignore_ascii_case(&plain) { Ok(key) } else { Err(Error::Invalid) }
    }

    pub fn text(&self) -> Zeroizing<String> {
        // prefix, separator, 52 characters and 6 of the checksum: enough room, so nothing is copied while it grows
        let mut out = Zeroizing::new(String::with_capacity(80));
        bech32::encode_to_fmt::<Bech32m, String>(&mut out, PREFIX, self.0.as_slice()).expect("32 bytes always fit");
        out
    }

    pub fn seal(&self, account: &Account, generation: u32, identity: &Identity) -> Result<Vec<u8>> {
        self.seal_with(account, generation, identity, &random()?, &random()?)
    }

    /// With fixed random values, for the shared test cases.
    pub(crate) fn seal_with(
        &self,
        account: &Account,
        generation: u32,
        identity: &Identity,
        salt: &[u8; 16],
        nonce: &[u8; 24],
    ) -> Result<Vec<u8>> {
        let seed = identity.seed();
        let aad = aad(account, generation, &identity.public());
        let sealed = self
            .cipher(salt)?
            .encrypt(&XNonce::from(*nonce), Payload { msg: seed.as_slice(), aad: &aad })
            .map_err(|_| Error::Unavailable)?;
        Ok([&[1], salt.as_slice(), nonce.as_slice(), &sealed].concat())
    }

    /// Opens the backup of exactly this account, generation and identity.
    pub fn open(&self, account: &Account, generation: u32, identity: &PublicKey, blob: &[u8]) -> Result<Identity> {
        if blob.len() != RECOVERY_BLOB {
            return Err(Error::Invalid);
        }
        let mut reader = Reader(blob);
        if reader.u8()? != 1 {
            return Err(Error::Invalid);
        }
        let salt = reader.take()?;
        let nonce: [u8; 24] = reader.take()?;
        let aad = aad(account, generation, identity);
        let plain = self.cipher(&salt)?.decrypt(&XNonce::from(nonce), Payload { msg: reader.0, aad: &aad });
        let plain = Zeroizing::new(plain.map_err(|_| Error::Invalid)?);
        let mut seed = Zeroizing::new([0; 32]);
        if plain.len() != seed.len() {
            return Err(Error::Invalid);
        }
        seed.copy_from_slice(&plain);
        let opened = Identity::from_seed(&seed);
        if opened.public() == *identity { Ok(opened) } else { Err(Error::Invalid) }
    }

    fn cipher(&self, salt: &[u8; 16]) -> Result<XChaCha20Poly1305> {
        let mut key = Zeroizing::new([0; 32]);
        Hkdf::<Sha256>::new(Some(salt), self.0.as_slice()).expand(LABEL, key.as_mut_slice()).map_err(|_| Error::Unavailable)?;
        XChaCha20Poly1305::new_from_slice(key.as_slice()).map_err(|_| Error::Unavailable)
    }
}

fn aad(account: &Account, generation: u32, identity: &PublicKey) -> Vec<u8> {
    [&[1], account.as_slice(), &generation.to_be_bytes(), identity.as_slice()].concat()
}
