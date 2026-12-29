//! The engine behind Lumora's build updates, independent of Tauri and of the launcher's pages.
//!
//! A build is described by an immutable, signed [`Manifest`]. Its files live once in a [`FileStore`] named after their
//! SHA-256 and are linked into `builds/<channel>/<id>/files`, so several builds can be installed side by side and an
//! update only loads what changed. [`BuildManager`] installs, repairs, activates and removes builds; [`channel`] and
//! [`rollback`] decide which build to use. [`player_data`] keeps the Lumora settings of a player safe when a build with another
//! data format starts. Nothing in here touches Minecraft worlds.

pub mod admin;
pub mod api;
pub mod channel;
pub mod download;
pub mod error;
pub mod layout;
pub mod manager;
pub mod manifest;
pub mod own;
pub mod player_data;
pub mod rollback;
pub mod state;
pub mod store;

pub use admin::Admin;
pub use api::{BuildInfo, ReleaseApi, Status};
pub use download::{DownloadManager, Progress, ProgressFn};
pub use error::{Error, Result};
pub use layout::Layout;
pub use manager::{BuildManager, Installed};
pub use player_data::Downgrade;
pub use manifest::{Channel, FileEntry, Keys, Manifest, Selection, PLATFORM};
pub use own::Own;
pub use state::Mode;
pub use store::FileStore;
