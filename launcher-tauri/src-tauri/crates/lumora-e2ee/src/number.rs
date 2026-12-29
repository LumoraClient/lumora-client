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

#[cfg(test)]
mod tests {
    use super::*;

    /// The values published with libsignal; its keys have a byte for their kind in front, its IDs are phone numbers.
    #[test]
    fn matches_signal() {
        let alice = bytes("0506863bc66d02b40d27b8d49ca7c09e9239236f9d7d25d6fcca5ce13c7064d868");
        let bob = bytes("05f781b6fb32fed9ba1cf2de978d4d5da28dc34046ae814402b5c0dbd96fda907b");
        let (a, b) = (half(b"+14152222222", &alice, ITERATIONS), half(b"+14153333333", &bob, ITERATIONS));
        let expected = "300354477692869396892869876765458257569162576843440918079131";
        assert_eq!(combine(a.clone(), b.clone()), expected);
        assert_eq!(combine(b, a), expected);
    }

    fn bytes(hex: &str) -> Vec<u8> {
        (0..hex.len()).step_by(2).map(|i| u8::from_str_radix(&hex[i..i + 2], 16).unwrap()).collect()
    }
}
