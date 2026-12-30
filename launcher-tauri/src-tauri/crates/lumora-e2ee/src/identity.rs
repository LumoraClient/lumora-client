use ed25519_dalek::{Signer, SigningKey};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::wire::{labeled, random_key};
use crate::{list, Account, Challenge, DeviceList, Error, PublicKey, Result};

/// The private identity key of an account. Only the launcher has it, sealed on the disk.
pub struct Identity(SigningKey);

impl Identity {
    pub fn create() -> Result<Self> {
        Ok(Self::from_seed(&random_key()?))
    }

    pub fn from_seed(seed: &Zeroizing<[u8; 32]>) -> Self {
        Self(SigningKey::from_bytes(seed))
    }

    pub fn public(&self) -> PublicKey {
        self.0.verifying_key().to_bytes()
    }

    pub fn seed(&self) -> Zeroizing<[u8; 32]> {
        Zeroizing::new(*self.0.as_bytes())
    }

    /// Refuses a list of another identity or one that nobody would accept.
    pub fn sign_list(&self, list: &DeviceList) -> Result<Vec<u8>> {
        let bytes = list.bytes();
        if list.identity != self.public() || DeviceList::parse(&bytes)? != *list {
            return Err(Error::Invalid);
        }
        Ok(self.sign(list::LABEL, &bytes))
    }

    /// Proof for `recovery.put` on the connection of this challenge.
    pub fn sign_recovery(&self, account: &Account, generation: u32, blob: &[u8], challenge: &Challenge) -> Vec<u8> {
        let mut content = Vec::with_capacity(16 + 4 + 32 + 32);
        content.extend_from_slice(account);
        content.extend_from_slice(&generation.to_be_bytes());
        content.extend_from_slice(&Sha256::digest(blob));
        content.extend_from_slice(challenge);
        self.sign("Recovery", &content)
    }

    /// Proof for `identity.reset.cancel`: whoever has the identity can refuse a new one, also from a removed PC.
    pub fn sign_reset_cancel(&self, account: &Account, challenge: &Challenge) -> Vec<u8> {
        self.sign("ResetCancel", &[account.as_slice(), &self.public(), challenge].concat())
    }

    /// Proof for `login`: whoever has the identity gets a place, also when all connections of the account are taken.
    pub fn sign_login(&self, account: &Account, challenge: &Challenge) -> Vec<u8> {
        self.sign("Login", &[account.as_slice(), &self.public(), challenge].concat())
    }

    fn sign(&self, label: &str, content: &[u8]) -> Vec<u8> {
        self.0.sign(&labeled(label, content)).to_bytes().to_vec()
    }
}
