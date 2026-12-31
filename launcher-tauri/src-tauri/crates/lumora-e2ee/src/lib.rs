//! Keys, devices and messages of the encrypted chat. Knows no network, no Tauri and no JNI. The formats are described in
//! `docs/social-e2ee/README.md`, `CHAT.md` and `GROUPS.md` next to it, the server and the game check the same bytes of keys and lists in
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
mod file;
mod frank;
mod history;
#[cfg(feature = "identity")]
mod identity;
mod link;
mod list;
mod number;
mod package;
mod picture;
#[cfg(feature = "identity")]
mod recovery;
mod roster;
mod store;
#[cfg(all(test, feature = "identity"))]
mod tests;
mod trust;
mod wire;

#[cfg(feature = "identity")]
pub use approval::{ApprovalRequest, PendingPc};
pub use chat::{
    Change, Entry, EntryKind, GroupId, Lists, Queued, Received, Sealed, ServerGroup, Step, MAX_GROUP_HANDSHAKE, MAX_GROUP_MEMBERS,
    MAX_HANDSHAKE, MAX_MEMBERS, MAX_MESSAGE,
};
pub use check::self_test;
pub use commands::{run, MAX_COMMAND};
pub use content::{Content, MessageId, Page, Text, MAX_ADDRESS, MAX_DESCRIPTION, MAX_MENTIONS, MAX_TEXT, MAX_TITLE, REACTIONS};
pub use courier::{Courier, Done, Output, Problem, Refusal, Request, MAX_ADDED};
pub use error::{Error, Result};
pub use file::{clean_picture, file_name, open_file, open_picture, read_file, seal_file, sealed_size, FileRef, SealedFile, MAX_FILE, MAX_FILES, MAX_FILE_NAME};
pub use frank::{Commitment, Proof};
#[cfg(feature = "identity")]
pub use identity::Identity;
pub use history::{ChatInfo, Delivery, Event, Evidence, Kind, Message, Quote, Reaction, What, MAX_PAGE, MAX_PINS};
pub use link::{Link, MAX_PREVIEW};
pub use list::{Device, DeviceKind, DeviceList, MAX_DEVICES, MAX_LIST, MAX_PCS};
pub use number::safety_number;
pub use package::{verify_key_package, KeyPackageInfo, MAX_KEY_PACKAGE};
pub use picture::{FileKind, MAX_PIXELS, MAX_SIDE};
#[cfg(feature = "identity")]
pub use recovery::{RecoveryKey, RECOVERY_BLOB};
pub use roster::{ChatId, Edit, Info, LinkId, LinkKey, Player, Role, Roster, MAX_LINKS, MAX_PLAYERS, MAX_ROLES};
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
