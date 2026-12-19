//! Instances from modpacks, archives and other launchers, exports and backups (stage 4c): the `pack` module's logic
//! tied to the instance list. Every new instance is removed again when its import fails or is cancelled.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};

use super::download::{Downloader, ProgressFn, Task, Verify};
use super::error::{GResult, GameError};
use super::instances::{self, Instance, InstanceInfo, Kind};
use super::Game;
use crate::content::model::ProjectVersion;
use crate::pack::{backup, export, launchers, mrpack, safezip};

fn io(e: std::io::Error) -> GameError {
    if e.kind() == std::io::ErrorKind::Interrupted {
        GameError::new("install.cancelled", &[])
    } else {
        GameError::plain(e.to_string())
    }
}

/// Where a modpack came from (Entdecken or a local file).
#[derive(Clone, Debug, Default)]
pub struct PackOrigin {
    /// "modrinth", "curseforge" or "mrpack"
    pub source: String,
    pub project: Option<String>,
    pub version: Option<String>,
    pub author: Option<String>,
}

/// An instance with the folders the tools work on.
pub struct ToolTarget {
    pub instance: Instance,
    pub game_dir: PathBuf,
    /// Built-in instance playing in the shared standard folder (no backups, no archive).
    pub standard: bool,
    /// What a backup covers: the own instance folder, or the own folder of a built-in instance.
    pub root: PathBuf,
    pub backups: PathBuf,
}

impl Game {
    pub fn tool_target(&self, key: &str) -> GResult<ToolTarget> {
        let (config, paths) = self.config();
        let i = self.own(key)?;
        let layout = self.instances(&paths).layout(&config, &i);
        let standard = i.built_in && !config.instance_choice(&i.id).own;
        let root = if i.built_in { layout.game_dir.clone() } else { i.dir.clone().ok_or_else(|| GameError::new("instances.error.builtin", &[]))? };
        Ok(ToolTarget { backups: backup::folder(paths.root(), &i.key()), game_dir: layout.game_dir, standard, root, instance: i })
    }

    /// Download cache for modpack files (`<data>/cache/mods/modpacks`).
    pub fn modpack_cache(&self) -> PathBuf {
        self.config().1.root().join("cache").join("mods").join("modpacks")
    }

    // ---- backups

    fn backup_target(&self, key: &str) -> GResult<ToolTarget> {
        let t = self.tool_target(key)?;
        if t.standard {
            return Err(GameError::new("backup.error.standard", &[]));
        }
        Ok(t)
    }

    pub fn backups(&self, key: &str) -> GResult<Vec<backup::Backup>> {
        Ok(backup::list(&self.tool_target(key)?.backups))
    }

    pub fn backup_create(&self, key: &str) -> GResult<backup::Backup> {
        let t = self.backup_target(key)?;
        backup::create(&t.root, &t.backups, &|_, _| {}).map_err(io)
    }

    pub fn backup_restore(&self, key: &str, name: &str) -> GResult<()> {
        let t = self.backup_target(key)?;
        if self.is_running(key) || instances::running(&t.game_dir) {
            return Err(GameError::new("instances.error.running", &[]));
        }
        let b = backup::find(&t.backups, name).map_err(io)?;
        backup::restore(&t.root, &t.backups, &b).map_err(io)
    }

    pub fn backup_delete(&self, key: &str, name: &str) -> GResult<()> {
        let t = self.tool_target(key)?;
        let b = backup::find(&t.backups, name).map_err(io)?;
        backup::delete(&t.backups, &b).map_err(io)
    }

    pub fn backup_folder(&self, key: &str) -> GResult<PathBuf> {
        let t = self.tool_target(key)?;
        std::fs::create_dir_all(&t.backups)?;
        Ok(t.backups)
    }

    // ---- new instances

    fn new_instance(&self, spec: &Instance) -> GResult<Instance> {
        let (_, paths) = self.config();
        self.instances(&paths).create(spec)
    }

    /// Removes a half-made instance after a failed or cancelled import.
    fn discard(&self, i: &Instance) {
        let (_, paths) = self.config();
        if let Err(e) = self.instances(&paths).delete(i) {
            log::warn!("Could not remove the incomplete instance {}: {}", i.id, e.args.join(" "));
        }
    }

    fn set_icon_if(&self, i: Instance, icon: &Path) -> Instance {
        if !icon.is_file() || std::fs::metadata(icon).map(|m| m.len()).unwrap_or(u64::MAX) > 2 * 1024 * 1024 {
            return i;
        }
        let (_, paths) = self.config();
        match self.instances(&paths).set_icon(&i, icon) {
            Ok(c) => c,
            Err(_) => i,
        }
    }

    /// Imports a previewed modpack as a new instance named `name`; `skip` lists optional files left out.
    pub async fn pack_import(&self, p: &mrpack::Preview, name: &str, skip: &HashSet<String>, origin: &PackOrigin, dl: &Downloader, progress: Option<ProgressFn>) -> GResult<InstanceInfo> {
        if !p.importable() {
            return Err(GameError::plain(p.problems.iter().map(|m| crate::i18n::t(&m.key, &m.args.iter().map(String::as_str).collect::<Vec<_>>())).collect::<Vec<_>>().join("\n")));
        }
        let spec = Instance {
            name: name.trim().to_string(),
            kind: p.kind.id().to_string(),
            minecraft_version: p.minecraft_version.clone().unwrap_or_default(),
            loader_version: p.loader_version.clone(),
            loader_pinned: p.loader_version.is_some(),
            source: Some(origin.source.clone()),
            author: p.author.clone().or_else(|| origin.author.clone()),
            source_project: origin.project.clone(),
            source_version: origin.version.clone().or_else(|| p.version.clone()),
            ..Default::default()
        };
        let inst = self.new_instance(&spec)?;
        let game = inst.game_dir().expect("own instance");
        let result = async {
            let mut tasks = Vec::new();
            for f in &p.files {
                if f.optional && skip.contains(&f.path) {
                    continue;
                }
                let expected = f.expected().ok_or_else(|| GameError::plain(format!("{}: no checksum", f.path)))?;
                tasks.push(Task { url: f.url.clone(), target: crate::fsutil::resolve_relative(&game, &f.path).map_err(io)?, expected, size: f.size });
            }
            let count = tasks.len();
            dl.download_all(tasks, Verify::Full, progress).await?;
            let cancel = dl.cancel_token();
            tokio::task::block_in_place(|| -> GResult<()> {
                let mut zip = safezip::open(&p.file).map_err(io)?;
                let cancelled = || cancel.is_cancelled();
                safezip::extract(&mut zip, &format!("{}/", p.overrides), &game, &|_| true, &cancelled).map_err(io)?;
                if p.format == "mrpack" {
                    safezip::extract(&mut zip, "client-overrides/", &game, &|_| true, &cancelled).map_err(io)?;
                }
                mrpack::record_origin(&game, p, origin.project.as_deref()).map_err(io)
            })?;
            log::info!("Imported modpack {} as {} ({count} files)", p.name, inst.id);
            Ok::<(), GameError>(())
        }
        .await;
        if let Err(e) = result {
            self.discard(&inst);
            return Err(e);
        }
        let inst = self.set_icon_if(inst, &game.join("icon.png"));
        Ok(self.info_of(&inst))
    }

    /// Copies an instance of another launcher into a new, independent instance (the source is only read).
    pub fn import_found(&self, f: &launchers::Found, worlds: bool, progress: &dyn Fn(usize, usize), cancelled: &dyn Fn() -> bool) -> GResult<InstanceInfo> {
        let spec = Instance {
            name: f.name.clone(),
            kind: f.kind.id().to_string(),
            minecraft_version: f.minecraft_version.clone(),
            loader_version: f.loader_version.clone(),
            loader_pinned: f.loader_version.is_some(),
            source: Some(format!("import:{}", f.source.id())),
            ..Default::default()
        };
        let inst = self.new_instance(&spec)?;
        let game = inst.game_dir().expect("own instance");
        let skip = |rel: &str| launchers::SKIP.is_match(rel) || !worlds && (rel == "saves" || rel.starts_with("saves/"));
        if let Err(e) = launchers::copy(&f.game_dir, &game, &skip, progress, cancelled) {
            self.discard(&inst);
            return Err(io(e));
        }
        let inst = match &f.icon {
            Some(icon) => self.set_icon_if(inst, icon),
            None => inst,
        };
        log::info!("Imported {} instance {} as {}", f.source.id(), f.name, inst.id);
        Ok(self.info_of(&inst))
    }

    /// Imports a Lumora archive as a new instance (safe paths only).
    pub fn import_archive(&self, file: &Path, name: &str) -> GResult<InstanceInfo> {
        let mut zip = safezip::open(file).map_err(|_| GameError::new("import.error.not_archive", &[]))?;
        let raw = safezip::read(&mut zip, export::ARCHIVE_MARKER, 1024 * 1024).map_err(io)?.ok_or_else(|| GameError::new("import.error.not_archive", &[]))?;
        let spec: Instance = serde_json::from_slice(&raw).map_err(|_| GameError::new("import.error.not_archive", &[]))?;
        let clean = Instance {
            name: if name.trim().is_empty() { spec.name.clone() } else { name.trim().to_string() },
            kind: spec.kind.clone(),
            minecraft_version: spec.minecraft_version.clone(),
            loader_version: spec.loader_version.clone(),
            loader_pinned: spec.loader_pinned,
            lumora_client: spec.lumora_client,
            min_memory_mb: spec.min_memory_mb,
            max_memory_mb: spec.max_memory_mb,
            window_width: spec.window_width,
            window_height: spec.window_height,
            jvm_args: spec.jvm_args.clone(),
            source: Some("archive".into()),
            ..Default::default()
        };
        let inst = self.new_instance(&clean)?;
        let game = inst.game_dir().expect("own instance");
        let result = (|| -> GResult<Option<PathBuf>> {
            safezip::extract(&mut zip, "minecraft/", &game, &|_| true, &|| false).map_err(io)?;
            let icon = spec.icon.as_deref().filter(|n| ["icon.png", "icon.jpg", "icon.jpeg"].contains(n));
            if let Some(icon) = icon {
                if let Some(data) = safezip::read(&mut zip, icon, 2 * 1024 * 1024).map_err(io)? {
                    let tmp = inst.dir.as_ref().expect("own instance").join(format!(".import-{icon}"));
                    std::fs::write(&tmp, data)?;
                    return Ok(Some(tmp));
                }
            }
            Ok(None)
        })();
        match result {
            Ok(icon) => {
                let inst = match icon {
                    Some(tmp) => {
                        let i = self.set_icon_if(inst, &tmp);
                        let _ = std::fs::remove_file(tmp);
                        i
                    }
                    None => inst,
                };
                Ok(self.info_of(&inst))
            }
            Err(e) => {
                self.discard(&inst);
                Err(e)
            }
        }
    }

    // ---- export

    /// The loader version an export names: the instance's own, else the recommended one.
    pub async fn export_loader_version(&self, i: &Instance) -> Option<String> {
        if let Some(v) = &i.loader_version {
            return Some(v.clone());
        }
        let l = i.kind().loader()?;
        let list = self.loader_versions(l.id(), &i.minecraft_version).await.ok()?;
        list.iter().find(|v| v.recommended).or_else(|| list.iter().find(|v| v.stable)).or(list.first()).map(|v| v.version.clone())
    }

    #[allow(clippy::too_many_arguments)]
    pub fn export_mrpack(&self, t: &ToolTarget, loader_version: Option<&str>, name: &str, version: &str, opt: export::MrpackOptions, items: &[(crate::content::installed::Item, String)], looked_up: &HashMap<String, ProjectVersion>, target: &Path) -> GResult<export::Exported> {
        export::mrpack(&t.instance, &t.game_dir, loader_version, name, version, opt, items, looked_up, target)
    }

    pub fn export_archive(&self, t: &ToolTarget, target: &Path) -> GResult<export::Exported> {
        if t.standard {
            return Err(GameError::new("backup.error.standard", &[]));
        }
        export::archive(&t.instance, &t.game_dir, target)
    }

    // ---- instance on instance

    /// Takes over options.txt and the mod configs of `from` into `to`; `to` is backed up first when it can be.
    pub fn merge_settings(&self, from: &str, to: &str) -> GResult<()> {
        let src = self.tool_target(from)?;
        let dst = self.tool_target(to)?;
        if self.is_running(to) || instances::running(&dst.game_dir) {
            return Err(GameError::new("instances.error.running", &[]));
        }
        if !dst.standard {
            backup::create(&dst.root, &dst.backups, &|_, _| {}).map_err(io)?;
        }
        let options = src.game_dir.join("options.txt");
        if options.is_file() {
            crate::fsutil::write_atomically(&dst.game_dir.join("options.txt"), &std::fs::read(&options)?)?;
        }
        let config = src.game_dir.join("config");
        if config.is_dir() {
            launchers::copy(&config, &dst.game_dir.join("config"), &|_| false, &|_, _| {}, &|| false).map_err(io)?;
        }
        Ok(())
    }

    /// What taking over settings would replace in `to` ("options.txt", "config/").
    pub fn merge_settings_overwrites(&self, from: &str, to: &str) -> GResult<Vec<String>> {
        let (a, b) = (self.tool_target(from)?.game_dir, self.tool_target(to)?.game_dir);
        let mut out = Vec::new();
        if a.join("options.txt").exists() && b.join("options.txt").exists() {
            out.push("options.txt".to_string());
        }
        if a.join("config").is_dir() && b.join("config").is_dir() {
            out.push("config/".to_string());
        }
        Ok(out)
    }

    /// Kind and version of an instance for copying content between instances.
    pub fn kind_of(&self, key: &str) -> GResult<(Kind, String, PathBuf)> {
        let t = self.tool_target(key)?;
        Ok((t.instance.kind(), t.instance.minecraft_version.clone(), t.game_dir))
    }
}
