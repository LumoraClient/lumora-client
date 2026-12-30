//! Keys and devices of the encrypted chat. Knows no network, no Tauri and no JNI. The formats are described in
//! `docs/social-e2ee/README.md`, the server and the game check the same bytes in Java.
//!
//! Nothing here implements cryptography: Ed25519, SHA-2, HKDF, XChaCha20-Poly1305, MLS and SQLCipher come from
//! maintained libraries. Private types have neither `Debug` nor `Serialize`, errors carry no contents.

#[cfg(feature = "identity")]
mod approval;
mod check;
mod db;
mod error;
#[cfg(feature = "identity")]
mod identity;
mod list;
mod number;
mod package;
#[cfg(feature = "identity")]
mod recovery;
mod store;
#[cfg(all(test, feature = "identity"))]
mod tests;
mod trust;
mod wire;

#[cfg(feature = "identity")]
pub use approval::{ApprovalRequest, PendingPc};
pub use check::self_test;
pub use error::{Error, Result};
#[cfg(feature = "identity")]
pub use identity::Identity;
pub use list::{Device, DeviceKind, DeviceList, MAX_DEVICES, MAX_LIST, MAX_PCS};
pub use number::safety_number;
pub use package::{verify_key_package, KeyPackageInfo, MAX_KEY_PACKAGE};
#[cfg(feature = "identity")]
pub use recovery::{RecoveryKey, RECOVERY_BLOB};
pub use store::{DeviceInfo, Store, MAX_PACKAGES};
pub use trust::{Contact, IdentityData, Trust, Verdict};
pub use wire::{device_id, random, random_key, verify_signature};

pub use zeroize::Zeroizing;

/// UUID of a Minecraft account, the first byte first.
pub type Account = [u8; 16];
pub type DeviceId = [u8; 16];
pub type PcId = [u8; 16];
/// Ed25519
pub type PublicKey = [u8; 32];
/// What the server sends in `welcome` for one connection.
pub type Challenge = [u8; 32];
/// Key of a database.
pub type DbKey = Zeroizing<[u8; 32]>;
