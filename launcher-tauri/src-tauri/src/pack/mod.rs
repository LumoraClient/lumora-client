//! Modpacks, exports, backups and imports (stage 4c), ported from the Java launcher's `pack` package and
//! `BackupManager`: Modrinth (.mrpack) and CurseForge packs become new instances after a preview, instances export as
//! .mrpack or Lumora archive, whole-instance backups with restore, and instances of other launchers are copied in.
//! Every archive from outside is read with [`safezip`] (relative paths only, size limits). Independent of Tauri;
//! `game::packs` ties it to the instances and `pack_commands` exposes it to the UI.

pub mod backup;
pub mod cfpack;
pub mod export;
pub mod launchers;
pub mod mrpack;
pub mod safezip;
