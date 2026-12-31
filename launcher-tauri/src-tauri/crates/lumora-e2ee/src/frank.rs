//! Message franking: a message a player reports can be proven, without the server knowing any other one.
//!
//! The sender fixes the content with an HMAC under a key that is in the message itself. The server sees only this value,
//! confirms it together with sender, chat and time, and hands both to the receivers. Whoever cannot check the value does
//! not show the message, so nobody can send something that cannot be reported. In a report the content and its key go to
//! the server, which can then see that it confirmed exactly this. See `docs/social-e2ee/CHAT.md`.

use hmac::{Hmac, KeyInit, Mac};
use sha2::Sha256;

use crate::wire::labeled;
use crate::{Error, Result};

/// Where the key is in a content.
const KEY: std::ops::Range<usize> = 18..50;

pub type Commitment = [u8; 32];
/// The commitment and what the server made of it.
pub type Proof = [u8; 64];

pub(crate) fn commitment(content: &[u8]) -> Result<Commitment> {
    Ok(mac(content)?.finalize().into_bytes().into())
}

fn mac(content: &[u8]) -> Result<Hmac<Sha256>> {
    let key = content.get(KEY).ok_or(Error::Invalid)?;
    let mut mac = Hmac::<Sha256>::new_from_slice(key).map_err(|_| Error::Invalid)?;
    mac.update(&labeled("Frank", &[&content[..KEY.start], &content[KEY.end..]].concat()));
    Ok(mac)
}

/// What the server confirmed, if it belongs to this content.
pub(crate) fn confirmed(content: &[u8], proof: Option<&Proof>) -> Result<[u8; 32]> {
    let (commitment, stamp) = proof.ok_or(Error::Invalid)?.split_at(32);
    mac(content)?.verify_slice(commitment).map_err(|_| Error::Invalid)?;
    stamp.try_into().map_err(|_| Error::Invalid)
}
