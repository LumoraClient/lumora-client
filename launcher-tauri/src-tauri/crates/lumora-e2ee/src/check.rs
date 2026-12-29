use openmls::prelude::{AeadType, HashType, OpenMlsCrypto};
use openmls_rust_crypto::RustCrypto;

use crate::package::SUITE;
use crate::{db, wire};

// RFC 8032, section 7.1, test 1
const ED25519_KEY: [u8; 32] = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
const ED25519_SEED: [u8; 32] = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");
const ED25519_SIGNATURE: [u8; 64] = hex(
    "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
);
// RFC 9180, appendix A.1.1: HKDF-SHA256 and X25519
const X25519_IKM: [u8; 32] = hex("7268600d403fce431561aef583ee1613527cff655c1343f29812e66706df3234");
const X25519_PUBLIC: [u8; 32] = hex("37fda3567bdbd628e88668c3c8d7e97d1d1253b6d4ea6d44c150f741f1bf4431");
// GCM specification, test case 2
const GCM_SEALED: [u8; 32] = hex("0388dace60b6a392f328c2b971b2fe78ab6e47d42cec13bdf53a67b21257bddf");
// FIPS 180-2, "abc"
const SHA256_ABC: [u8; 32] = hex("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");

/// Known answers for everything MLS and our signatures use, and whether SQLCipher is there. `false`: do not use this
/// library on this computer.
pub fn self_test() -> bool {
    db::check_cipher().is_ok() && known_answers()
}

pub(crate) fn known_answers() -> bool {
    let crypto = RustCrypto::default();
    let scheme = SUITE.signature_algorithm();
    let mut wrong = ED25519_SIGNATURE;
    wrong[0] ^= 1;
    crypto.supports(SUITE).is_ok()
        && crypto.hash(HashType::Sha2_256, b"abc").is_ok_and(|hash| hash == SHA256_ABC)
        && crypto.sign(scheme, &[], &ED25519_SEED).is_ok_and(|signature| signature == ED25519_SIGNATURE)
        && crypto.verify_signature(scheme, &[], &ED25519_KEY, &ED25519_SIGNATURE).is_ok()
        && crypto.verify_signature(scheme, &[], &ED25519_KEY, &wrong).is_err()
        && crypto.derive_hpke_keypair(SUITE.hpke_config(), &X25519_IKM).is_ok_and(|pair| pair.public == X25519_PUBLIC)
        && crypto.aead_encrypt(AeadType::Aes128Gcm, &[0; 16], &[0; 16], &[0; 12], &[]).is_ok_and(|sealed| sealed == GCM_SEALED)
        && crypto.aead_decrypt(AeadType::Aes128Gcm, &[0; 16], &GCM_SEALED, &[0; 12], &[]).is_ok_and(|plain| plain == [0; 16])
        && wire::random::<32>().is_ok_and(|bytes| bytes != [0; 32])
}

/// At compile time: a wrong length or character does not compile.
const fn hex<const N: usize>(text: &str) -> [u8; N] {
    const fn digit(c: u8) -> u8 {
        match c {
            b'0'..=b'9' => c - b'0',
            b'a'..=b'f' => c - b'a' + 10,
            _ => panic!("not hex"),
        }
    }
    let text = text.as_bytes();
    assert!(text.len() == 2 * N);
    let mut out = [0; N];
    let mut i = 0;
    while i < N {
        out[i] = digit(text[2 * i]) << 4 | digit(text[2 * i + 1]);
        i += 1;
    }
    out
}
