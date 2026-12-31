//! Links into a group. The server only learns a value that is derived from the code: it can neither read what the group is
//! called nor let anybody in, see `docs/social-e2ee/GROUPS.md`.

use bech32::primitives::decode::CheckedHrpstring;
use bech32::{Bech32m, Hrp};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use ed25519_dalek::{Signer, SigningKey};
use hkdf::Hkdf;
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::roster::{ChatId, Info, LinkId, LinkKey};
use crate::wire::{first, labeled, random, verify_signature, Reader};
use crate::{Account, Error, PublicKey, Result};

const PREFIX: Hrp = Hrp::parse_unchecked("lumi");
const JOIN: &str = "GroupJoin";
const CODE: usize = 16;
/// Bytes of the longest preview the server keeps.
pub const MAX_PREVIEW: usize = 2048;

/// Whoever has the code can join as long as the server and the group know the link.
pub struct Link(Zeroizing<[u8; CODE]>);

impl Link {
    pub fn create() -> Result<Self> {
        Ok(Self(Zeroizing::new(random()?)))
    }

    /// What the player typed or pasted.
    pub fn parse(text: &str) -> Result<Self> {
        let text = text.trim();
        if text.len() > 64 {
            return Err(Error::Invalid);
        }
        let checked = CheckedHrpstring::new::<Bech32m>(text).map_err(|_| Error::Invalid)?;
        let code: Vec<u8> = checked.byte_iter().collect();
        let link = Self(Zeroizing::new(code.try_into().map_err(|_| Error::Invalid)?));
        // also the unused bits at the end have to be right
        if checked.hrp() == PREFIX && link.text().eq_ignore_ascii_case(text) { Ok(link) } else { Err(Error::Invalid) }
    }

    pub fn text(&self) -> String {
        bech32::encode::<Bech32m>(PREFIX, self.0.as_slice()).expect("16 bytes always fit")
    }

    fn derive(&self, what: &str) -> Zeroizing<[u8; 32]> {
        let mut out = Zeroizing::new([0; 32]);
        let label = labeled("Link", what.as_bytes());
        Hkdf::<Sha256>::new(None, self.0.as_slice()).expand(&label, out.as_mut_slice()).expect("32 bytes always fit");
        out
    }

    /// Asks the server for the link.
    pub fn lookup(&self) -> [u8; 32] {
        *self.derive("lookup")
    }

    /// The only thing the server keeps of it.
    pub fn id(&self) -> LinkId {
        first(&Sha256::digest(self.lookup()))
    }

    fn signer(&self) -> SigningKey {
        SigningKey::from_bytes(&self.derive("key"))
    }

    /// For the roster.
    pub fn key(&self) -> LinkKey {
        LinkKey { id: self.id(), key: self.signer().verifying_key().to_bytes() }
    }

    /// Proof for the members that this player had the code.
    pub fn join(&self, chat: &ChatId, account: &Account) -> [u8; 64] {
        self.signer().sign(&labeled(JOIN, &[chat.as_slice(), account].concat())).to_bytes()
    }

    fn cipher(&self) -> Result<XChaCha20Poly1305> {
        XChaCha20Poly1305::new_from_slice(self.derive("preview").as_slice()).map_err(|_| Error::Unavailable)
    }

    /// What somebody with the code sees before joining.
    pub fn seal(&self, chat: &ChatId, info: &Info) -> Result<Vec<u8>> {
        let mut plain = vec![1];
        info.write(&mut plain);
        let nonce: [u8; 24] = random()?;
        let sealed = self
            .cipher()?
            .encrypt(&XNonce::from(nonce), Payload { msg: &plain, aad: chat })
            .map_err(|_| Error::Unavailable)?;
        Ok([nonce.as_slice(), &sealed].concat())
    }

    pub fn open(&self, chat: &ChatId, data: &[u8]) -> Result<Info> {
        if data.len() > MAX_PREVIEW {
            return Err(Error::Invalid);
        }
        let mut reader = Reader(data);
        let nonce: [u8; 24] = reader.take()?;
        let plain = self.cipher()?.decrypt(&XNonce::from(nonce), Payload { msg: reader.0, aad: chat }).map_err(|_| Error::Invalid)?;
        let mut reader = Reader(&plain);
        if reader.u8()? != 1 {
            return Err(Error::Invalid);
        }
        let info = Info::read(&mut reader)?;
        reader.end()?;
        Ok(info)
    }
}

pub(crate) fn joins(key: &PublicKey, chat: &ChatId, account: &Account, proof: &[u8; 64]) -> bool {
    verify_signature(key, JOIN, &[chat.as_slice(), account].concat(), proof).is_ok()
}
