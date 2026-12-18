//! Starting Minecraft (stage 3): install or repair, sign-in check, command line, process and its end, ported from the
//! Java launcher's `PlayService`. Independent of Tauri: the UI gets [`PlayEvent`]s through a callback.

pub mod bundled;
pub mod catalog;
pub mod config;
pub mod download;
pub mod error;
pub mod hashing;
pub mod install;
pub mod java;
pub mod launch;
pub mod mojang;
pub mod natives;
pub mod process;

use std::future::Future;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use serde::Serialize;
use tokio_util::sync::CancellationToken;

use catalog::Catalog;
use config::Config;
use download::Downloader;
use error::{GResult, GameError};
use launch::{Identity, Layout};
use mojang::Os;

use crate::i18n::t;
use crate::paths::LauncherPaths;

/// What the UI shows about a start and a running game.
#[derive(Serialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct PlayEvent {
    pub instance_id: String,
    /// preparing, signing_in, launching, running, exited, failed
    pub state: &'static str,
    pub stage: String,
    /// 0..1, or -1 while unknown
    pub fraction: f64,
    pub detail: String,
    pub pid: Option<u32>,
    pub exit_code: Option<i32>,
    pub crash_report: Option<String>,
    pub output_log: Option<String>,
    pub error: Option<(String, Vec<String>)>,
}

pub type Emit = Arc<dyn Fn(PlayEvent) + Send + Sync>;

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct RunningGame {
    pub instance_id: String,
    pub pid: u32,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct ProfileInfo {
    pub id: String,
    pub display_name: String,
    pub minecraft_version: String,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Selection {
    pub profiles: Vec<ProfileInfo>,
    pub selected: String,
    pub flavor: String,
}

pub struct Game {
    bootstrap: LauncherPaths,
    http: reqwest::Client,
    catalog: Catalog,
    bundled_dir: PathBuf,
    os: Os,
    preparing: Mutex<Option<CancellationToken>>,
    running: Arc<Mutex<Vec<RunningGame>>>,
    /// Games the player ended with "Beenden": their exit code (the forced end) is no crash.
    stopped: Arc<Mutex<std::collections::HashSet<u32>>>,
}

pub fn instance_id(profile: &str, lumora: bool) -> String {
    if lumora {
        profile.to_string()
    } else {
        format!("{profile}-vanilla")
    }
}

impl Game {
    pub fn new(bootstrap: LauncherPaths, http: reqwest::Client, bundled_dir: PathBuf) -> Self {
        Self {
            bootstrap,
            http,
            catalog: Catalog::load(),
            bundled_dir,
            os: Os::current(),
            preparing: Mutex::new(None),
            running: Arc::new(Mutex::new(Vec::new())),
            stopped: Arc::new(Mutex::new(Default::default())),
        }
    }

    fn config(&self) -> (Config, LauncherPaths) {
        let mut config = Config::load(&self.bootstrap.config_file());
        let data = config::data_paths(&self.bootstrap, &mut config);
        (config, data)
    }

    /// The versions shown (installer / settings choice; empty = all) and the selected one.
    pub fn selection(&self) -> Selection {
        let (config, _) = self.config();
        let visible = config.visible_profiles();
        let profiles: Vec<ProfileInfo> = self
            .catalog
            .profiles
            .iter()
            .filter(|p| visible.is_empty() || visible.contains(&p.id))
            .map(|p| ProfileInfo { id: p.id.clone(), display_name: p.display_name.clone(), minecraft_version: p.minecraft_version.clone() })
            .collect();
        let selected = config
            .selected_profile()
            .filter(|s| profiles.iter().any(|p| p.id == *s))
            .or_else(|| profiles.iter().find(|p| p.id == self.catalog.default_profile).map(|p| p.id.clone()))
            .or_else(|| profiles.first().map(|p| p.id.clone()))
            .unwrap_or_default();
        Selection { profiles, selected, flavor: config.selected_flavor() }
    }

    pub fn select(&self, profile: &str, flavor: &str) -> GResult<()> {
        if self.catalog.profile(profile).is_none() || !matches!(flavor, "lumora" | "vanilla") {
            error::bail!("Unknown profile {profile} / {flavor}");
        }
        let mut config = Config::load(&self.bootstrap.config_file());
        config.set("selectedProfile", profile);
        config.set("selectedFlavor", flavor);
        config.save()?;
        Ok(())
    }

    pub fn running(&self) -> Vec<RunningGame> {
        self.running.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn cancel(&self) {
        if let Some(c) = self.preparing.lock().unwrap_or_else(|e| e.into_inner()).as_ref() {
            c.cancel();
        }
    }

    pub fn stop(&self, pid: u32) {
        if self.running().iter().any(|g| g.pid == pid) {
            log::info!("Stopping the game (PID {pid}) on request");
            self.stopped.lock().unwrap_or_else(|e| e.into_inner()).insert(pid);
            process::stop(pid);
        }
    }

    /// Prepares and starts the game; resolves once the process runs (its end arrives as an `exited` event).
    /// `session` gives the player's identity with a fresh token; it is asked after the installation, as in Java.
    pub async fn play<F, Fut>(&self, profile_id: &str, lumora: bool, repair: bool, emit: Emit, session: F) -> GResult<u32>
    where
        F: FnOnce() -> Fut,
        Fut: Future<Output = GResult<Identity>>,
    {
        let cancel = CancellationToken::new();
        {
            let mut slot = self.preparing.lock().unwrap_or_else(|e| e.into_inner());
            if slot.is_some() {
                return Err(GameError::new("play.preparing", &[]));
            }
            *slot = Some(cancel.clone());
        }
        let id = instance_id(profile_id, lumora);
        let result = self.play_inner(profile_id, &id, lumora, repair, emit.clone(), session, cancel).await;
        *self.preparing.lock().unwrap_or_else(|e| e.into_inner()) = None;
        if let Err(e) = &result {
            log::warn!("Start of {id} failed: {e}");
            emit(PlayEvent { instance_id: id, state: "failed", error: Some((e.key.to_string(), e.args.clone())), ..Default::default() });
        }
        result
    }

    #[allow(clippy::too_many_arguments)]
    async fn play_inner<F, Fut>(&self, profile_id: &str, id: &str, lumora: bool, repair: bool, emit: Emit, session: F, cancel: CancellationToken) -> GResult<u32>
    where
        F: FnOnce() -> Fut,
        Fut: Future<Output = GResult<Identity>>,
    {
        let (config, paths) = self.config();
        let Some(profile) = self.catalog.profile(profile_id) else { error::bail!("Unknown profile {profile_id}") };
        if !self.running().is_empty() && !config.multiple_instances() {
            return Err(GameError::new("play.error.already_running", &[&id]));
        }
        let event = |state: &'static str, stage: String| PlayEvent { instance_id: id.to_string(), state, stage, fraction: -1.0, ..Default::default() };
        emit(event("preparing", t("play.status.checking", &[])));
        let report: install::Report = {
            let (emit, id) = (emit.clone(), id.to_string());
            let stage = Arc::new(Mutex::new(String::new()));
            Arc::new(move |s: Option<String>, fraction: f64, detail: String| {
                let mut cur = stage.lock().unwrap_or_else(|e| e.into_inner());
                if let Some(s) = s {
                    *cur = s;
                }
                emit(PlayEvent { instance_id: id.clone(), state: "preparing", stage: cur.clone(), fraction, detail, ..Default::default() });
            })
        };
        let dl = Downloader::new(self.http.clone(), config.parallel_downloads(), cancel);
        let installer = install::Install { paths: &paths, dl: &dl, catalog: &self.catalog, bundled_dir: &self.bundled_dir, os: &self.os, report };
        let layout = Layout::of(&paths, &config, id);
        let prepared = installer.prepare(profile, lumora, layout, &config, repair).await?;

        let slot = process::lock(&prepared.layout.game_dir, id, config.multiple_instances())?;
        if let Err(e) = launch::apply_graphics_backend(&prepared.layout.game_dir, &prepared.minecraft_version, &config.graphics_backend()) {
            log::warn!("Could not set the graphics backend: {e}");
        }
        if lumora {
            launch::seed_theme(&prepared.layout.lumora_dir, &config);
        }

        emit(event("signing_in", t("play.status.signing_in", &[])));
        let identity = session().await?;

        emit(event("launching", t("play.status.launching", &[])));
        let layout = &prepared.layout;
        let diagnostics = paths.root().join("diagnostics");
        let abs = |p: &std::path::Path| std::path::absolute(p).unwrap_or_else(|_| p.to_path_buf()).display().to_string();
        let mut props = vec![
            format!("-Dlumora.launcher.version={}", env!("CARGO_PKG_VERSION")),
            format!("-Dlumora.profile={id}"),
            format!("-Dlumora.dir={}", abs(&layout.lumora_dir)),
            format!("-Dlumora.instanceDir={}", abs(&layout.version_dir)),
        ];
        if config.hang_dump() {
            props.push("-Dlumora.hangDump=true".into());
        }
        props.push(format!("-Dlumora.diagnosticsDir={}", abs(&diagnostics)));
        // the game reports menu / singleplayer / server there; a stale file of the last run goes first
        let status_file = layout.status_file(&slot.suffix());
        let _ = std::fs::remove_file(&status_file);
        props.push(format!("-Dlumora.statusFile={}", abs(&status_file)));
        props.push(format!("-Dlumora.social.shareServer={}", config.social_share_server()));
        if lumora {
            if let Some(p) = bundled::Bundled::open(&self.bundled_dir).ok().and_then(|b| bundled::builtin_addons_prop(&b, &layout.lumora_dir)) {
                props.push(p);
            }
        }
        let mut jvm = config.extra_jvm_args();
        jvm.extend(launch::option_jvm_args(&config, &diagnostics));
        let mut cmd = launch::build(
            &launch::Request {
                version: &prepared.version,
                java: &prepared.java,
                libraries: &paths.libraries(),
                client_jar: &prepared.client_jar,
                assets: &paths.assets(),
                game_dir: &layout.game_dir,
                natives: &layout.natives_dir(),
                logging_config: prepared.logging_config.as_deref(),
                identity: &identity,
                min_memory_mb: config.min_memory_mb(),
                max_memory_mb: config.max_memory_mb(),
                extra_jvm_args: jvm,
                window: config.window_size(),
                system_properties: props,
                loader: prepared.loader.as_ref(),
            },
            &self.os,
        );
        if config.force_fullscreen() {
            cmd.push("--fullscreen".into());
        }
        log::info!(
            "Launching{}: {}",
            if slot.number > 1 { format!(" (run {})", slot.number) } else { String::new() },
            launch::redact_command(&cmd, &identity.access_token)
        );
        let redactor = Arc::new(process::Redactor::new(vec![identity.access_token.clone()]));
        let started = process::start(&cmd, &layout.game_dir, &slot, &config.environment(), redactor, Arc::new(|_line| {}))?;
        drop(cmd);
        let pid = started.pid;
        log::info!("Minecraft started (PID {pid})");
        self.running.lock().unwrap_or_else(|e| e.into_inner()).push(RunningGame { instance_id: id.to_string(), pid });
        emit(PlayEvent {
            instance_id: id.to_string(),
            state: "running",
            stage: t("play.status.running", &[&pid.to_string()]),
            pid: Some(pid),
            output_log: Some(started.output_log.display().to_string()),
            ..Default::default()
        });
        let (running, stopped, game_dir, id) = (self.running.clone(), self.stopped.clone(), layout.game_dir.clone(), id.to_string());
        tokio::spawn(async move {
            let exit = process::wait(started, slot, game_dir).await;
            running.lock().unwrap_or_else(|e| e.into_inner()).retain(|g| g.pid != pid);
            let by_player = stopped.lock().unwrap_or_else(|e| e.into_inner()).remove(&pid);
            let ok = exit.code == 0 || by_player;
            emit(PlayEvent {
                instance_id: id,
                state: "exited",
                stage: if ok { t("play.status.exited", &[]) } else { t("play.status.exit_code", &[&exit.code.to_string()]) },
                pid: Some(pid),
                exit_code: Some(if ok { 0 } else { exit.code }),
                crash_report: exit.crash_report.filter(|_| !ok).map(|p| p.display().to_string()),
                output_log: Some(exit.output_log.display().to_string()),
                ..Default::default()
            });
        });
        Ok(pid)
    }
}
