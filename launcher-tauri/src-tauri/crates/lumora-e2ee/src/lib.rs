//! Keys, devices and messages of the encrypted chat. Knows no network, no Tauri and no JNI. The formats are described in
//! `docs/social-e2ee/README.md` and `CHAT.md` next to it, the server and the game check the same bytes of keys and lists in
//! Java.
//!
//! Nothing here implements cryptography: Ed25519, SHA-2, HKDF, XChaCha20-Poly1305, MLS and SQLCipher come from
//! maintained libraries. Private types have neither `Debug` nor `Serialize`, errors carry no contents.

#[cfg(feature = "identity")]
mod approval;
mod chat;
mod check;
mod commands;
mod content;
mod courier;
mod db;
mod error;
mod history;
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
pub use chat::{
    Change, Entry, EntryKind, GroupId, Lists, Queued, Received, Sealed, ServerGroup, Step, MAX_HANDSHAKE, MAX_MEMBERS, MAX_MESSAGE,
};
pub use check::self_test;
pub use commands::{run, MAX_COMMAND};
pub use content::{Content, MessageId, MAX_TEXT, REACTIONS};
pub use courier::{Courier, Output, Problem, Refusal, Request};
pub use error::{Error, Result};
#[cfg(feature = "identity")]
pub use identity::Identity;
pub use history::{ChatInfo, Delivery, Kind, Message, Quote, MAX_PAGE, MAX_PINS};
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
