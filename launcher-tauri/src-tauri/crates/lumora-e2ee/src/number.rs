//! The safety number of Signal, "numeric fingerprint" version 0 (libsignal, `fingerprint.rs`).

use sha2::{Digest, Sha512};

use crate::{Account, PublicKey};

const ITERATIONS: u32 = 5200;

/// 60 digits that both players see, whoever computes them.
pub fn safety_number(own: &Account, own_identity: &PublicKey, other: &Account, other_identity: &PublicKey) -> String {
    combine(half(own, own_identity, ITERATIONS), half(other, other_identity, ITERATIONS))
}

pub(crate) fn combine(own: String, other: String) -> String {
    if own < other { own + &other } else { other + &own }
}

/// 30 digits for one side.
pub(crate) fn half(id: &[u8], key: &[u8], iterations: u32) -> String {
    let mut hash = Sha512::new().chain_update([0, 0]).chain_update(key).chain_update(id).chain_update(key).finalize();
    for _ in 1..iterations {
        hash = Sha512::new().chain_update(hash).chain_update(key).finalize();
    }
    hash[..30]
        .chunks_exact(5)
        .map(|group| format!("{:05}", group.iter().fold(0u64, |n, byte| n << 8 | u64::from(*byte)) % 100_000))
        .collect()
}
