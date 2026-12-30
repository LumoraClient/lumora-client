//! The Lumora builds in the launcher: which one a game starts with, updates, and the commands of the "Builds" page.
//! The work itself (manifests, downloads, installing) is done by the `lumora-builds` library. Updates of the launcher
//! itself are something else, see `updater`.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};

use lumora_builds::manager::Sources;
use lumora_builds::{
    player_data, Admin, BuildInfo, BuildManager, Channel, Downgrade, Error, Keys, Layout, Mode, Own, Progress, ReleaseApi, Selection,
    Status,
};
use serde::Serialize;
use tauri::{AppHandle, Emitter, Manager, State};
use tokio_util::sync::CancellationToken;

use crate::game::bundled::Source;
use crate::game::config::Config;
use crate::game::error::{GResult, GameError};
use crate::game::hashing::Expected;
use crate::game::install::Report;
use crate::i18n::t;
use crate::accounts::Account;
use crate::{AppState, UiError};

pub const API: &str = "https://lumora.jardateien.de/api/v1/";
/// Production builds are signed with the release key, which never leaves the developer's computer; snapshots with the
/// key of the build pipeline.
const PRODUCTION_KEY: &str = include_str!("../../resources/update-key.pub");
const SNAPSHOT_KEYS: &str = include_str!("../../resources/snapshot-keys.pub");
const SNAPSHOT_ACCESS: &str = "lumora.channel.snapshot.access";
const SOCIAL_MODERATE: &str = "lumora.social.moderate";
const SOCIAL_SETTINGS: &str = "lumora.social.settings";
/// Failed starts in a row after which the launcher offers another build.
const FAILURES: u32 = 3;
/// How many builds of a channel there are for the player, on the page and on the disk: the released version and the one
/// before it, and the one open snapshot.
const fn kept(channel: Channel) -> usize {
    match channel {
        Channel::Production => 2,
        Channel::Snapshot => 1,
    }
}

type CmdResult<T> = Result<T, UiError>;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct BuildRef {
    pub channel: Channel,
    pub id: String,
}

/// The Lumora files of one game start.
pub struct Used {
    pub source: Source,
    pub build: Option<BuildRef>,
    schema: u32,
}

struct Access {
    uuid: String,
    snapshot: bool,
    /// Moderation and limits of Lumora Social.
    moderate: bool,
    limits: bool,
}

struct Loading {
    build: BuildRef,
    cancel: CancellationToken,
}

pub struct Builds {
    manager: BuildManager,
    api: ReleaseApi,
    root: PathBuf,
    shipped: PathBuf,
    /// One sign-in at a time: a second join at Mojang would replace the first one.
    signing_in: tokio::sync::Mutex<()>,
    /// What the server allowed the signed-in account in this session.
    access: Mutex<Option<Access>>,
    /// The server's last answer per channel.
    known: Mutex<HashMap<Channel, Vec<BuildInfo>>>,
    loading: Mutex<Option<Loading>>,
    /// The player's answer when the settings are newer than the build; counts for the next start.
    downgrade: Mutex<Option<Downgrade>>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// Address, HTTP client and keys of the release server.
fn server() -> (String, reqwest::Client, Keys) {
    // a local server for tests, development builds only: "<address>|<production key>|<snapshot key>"
    #[cfg(debug_assertions)]
    if let Ok(v) = std::env::var("LUMORA_RELEASES_DEV") {
        let p: Vec<&str> = v.split('|').collect();
        if let [addr, production, snapshot] = p[..] {
            return (addr.into(), reqwest::Client::new(), Keys::new(&[production], &[snapshot]).expect("keys in LUMORA_RELEASES_DEV"));
        }
    }
    let snapshot: Vec<&str> = SNAPSHOT_KEYS.lines().map(str::trim).filter(|l| !l.is_empty() && !l.starts_with('#')).collect();
    (API.into(), crate::net::release_client(), Keys::new(&[PRODUCTION_KEY], &snapshot).expect("release keys of the launcher"))
}

fn shipped_schema() -> u32 {
    env!("LUMORA_DATA_SCHEMA").parse().unwrap_or(1)
}

fn channel_of(id: &str) -> GResult<Channel> {
    Channel::ALL.into_iter().find(|c| c.id() == id).ok_or_else(|| GameError::plain(format!("Unknown channel {id}")))
}

/// The error for the player; details that only help developers go to the log.
fn explain(e: Error) -> GameError {
    log::warn!("Lumora builds: {e}");
    match e {
        Error::Network(_) | Error::Http(_) | Error::Refused { .. } => GameError::new("builds.error.offline", &[]),
        Error::NotAllowed | Error::NotSignedIn => GameError::new("builds.error.not_allowed", &[]),
        Error::NotFound => GameError::new("builds.error.not_found", &[]),
        Error::Signature | Error::Manifest(_) | Error::Changed(_) => GameError::new("builds.error.untrusted", &[]),
        Error::LauncherTooOld(v) => GameError::new("builds.error.launcher_old", &[&v]),
        Error::Checksum(f) => GameError::new("builds.error.checksum", &[&f]),
        Error::NotInstalled(id) => GameError::new("builds.error.not_installed", &[&id]),
        Error::Blocked(id) => GameError::new("builds.error.blocked", &[&id, &String::new()]),
        Error::Kept(id) => GameError::new("builds.error.kept", &[&id]),
        Error::DataNewer { .. } => GameError::new("builds.error.data_newer", &[]),
        Error::NoBackup => GameError::new("builds.error.no_backup", &[]),
        Error::Cancelled => GameError::new("install.cancelled", &[]),
        Error::Io(e) => GameError::new("builds.error.io", &[&e]),
    }
}

impl Builds {
    pub fn open(root: &Path, shipped: &Path) -> Self {
        let (addr, http, keys) = server();
        let manager = BuildManager::open(Layout::new(root), keys, crate::VERSION);
        // launchers up to 0.4.5 let the player stay with an old snapshot
        if manager.channel(Channel::Snapshot).mode == Mode::Manual {
            if let Err(e) = manager.set_mode(Channel::Snapshot, Mode::Automatic) {
                log::warn!("State of the snapshots not saved: {e}");
            }
        }
        Self {
            manager,
            api: ReleaseApi::new(http, &addr).expect("address of the release server"),
            root: root.to_path_buf(),
            shipped: shipped.to_path_buf(),
            signing_in: tokio::sync::Mutex::default(),
            access: Mutex::default(),
            known: Mutex::default(),
            loading: Mutex::default(),
            downgrade: Mutex::default(),
        }
    }

    /// The channel the player chose. Whether snapshots may be loaded is up to the server.
    pub fn channel(&self, config: &Config) -> Channel {
        config.string("buildChannel").and_then(|c| channel_of(&c).ok()).unwrap_or(Channel::Production)
    }

    /// The files of the current build without checking them (only to look up what it contains).
    pub fn current(&self, config: &Config) -> Source {
        let channel = self.channel(config);
        let build = self.manager.channel(channel).active.and_then(|id| self.manager.manifest(channel, &id).ok());
        build.map_or_else(|| Source::Shipped(self.shipped.clone()), |m| source(PathBuf::new(), &m))
    }

    fn sources(&self, cancel: CancellationToken) -> Sources<'_> {
        Sources { api: Some(&self.api), folders: vec![self.shipped.clone()], progress: None, cancel }
    }

    /// The checked files for a game start. `need`: Minecraft version and loader variant, none for a game without
    /// Lumora. Files the build does not have yet for this version are loaded first.
    pub async fn for_start(&self, config: &Config, need: Option<(String, Option<String>)>, report: &Report, cancel: CancellationToken) -> GResult<Used> {
        let shipped = || Used { source: Source::Shipped(self.shipped.clone()), build: None, schema: shipped_schema() };
        // 0: no Lumora, so its settings do not matter
        let Some(need) = need else { return Ok(Used { schema: 0, ..shipped() }) };
        let channel = self.channel(config);
        if channel == Channel::Snapshot && lock(&self.access).as_ref().is_some_and(|a| !a.snapshot) {
            return Err(GameError::new("builds.error.not_allowed", &[]));
        }
        let Some(id) = self.manager.channel(channel).active else {
            if channel == Channel::Snapshot {
                return Err(GameError::new("builds.error.no_snapshot", &[]));
            }
            // the shipped files may be a build that was blocked in the meantime
            if self.info(channel, crate::VERSION).is_some_and(|b| b.status == Status::Blocked) {
                return Err(self.blocked(channel, crate::VERSION));
            }
            return Ok(shipped());
        };
        let selection = Selection::Only(vec![need]);
        let (manifest, dir) = match self.manager.ready(channel, &id, &selection).await {
            Err(Error::NotInstalled(_)) => {
                report(Some(t("builds.loading", &[&id])), -1.0, String::new());
                let mut from = self.sources(cancel);
                let show = report.clone();
                from.progress = Some(Arc::new(move |p: Progress| show(None, p.done as f64 / p.total.max(1) as f64, megabytes(p))));
                let done = match self.manager.complete(channel, &id, &selection, &from).await {
                    // the folder of the build is gone or damaged: from the server again
                    Err(Error::NotInstalled(_) | Error::Signature | Error::Manifest(_)) => {
                        let info = self.info(channel, &id).unwrap_or(BuildInfo { build_id: id.clone(), ..Default::default() });
                        self.manager.install_from_server(channel, &info, &selection, &from).await
                    }
                    r => r.map(|_| ()),
                };
                done.map_err(explain)?;
                self.manager.ready(channel, &id, &selection).await
            }
            r => r,
        }
        .map_err(|e| if matches!(e, Error::Blocked(_)) { self.blocked(channel, &id) } else { explain(e) })?;
        log::info!("Lumora build {}/{id}", channel.id());
        Ok(Used { source: source(dir, &manifest), build: Some(BuildRef { channel, id }), schema: manifest.data_schema_version })
    }

    /// The Lumora settings for this start: snapshots have their own, and another data format never damages them.
    pub fn data_dir(&self, config: &Config, used: &Used, normal: &Path) -> GResult<PathBuf> {
        if used.schema == 0 {
            return Ok(normal.to_path_buf());
        }
        let mut dir = normal.to_path_buf();
        if used.build.is_some() && self.channel(config) == Channel::Snapshot {
            dir = if normal.file_name().is_some_and(|n| n == "shared") { normal.with_file_name("snapshot") } else { normal.join("snapshot") };
            player_data::seed(normal, &dir).map_err(explain)?;
        }
        let name = dir.strip_prefix(&self.root).unwrap_or(&dir).to_string_lossy().replace(|c: char| !c.is_ascii_alphanumeric() && c != '.' && c != '-', "_");
        let backups = self.root.join("data").join("backups").join(name.trim_start_matches('.'));
        let choice = lock(&self.downgrade).take();
        player_data::prepare(&dir, &backups, used.schema, choice).map_err(explain)
    }

    /// A game ended. After several starts in a row that did not reach the menu: a build to go back to.
    pub fn ended(&self, build: &BuildRef, worked: bool) -> Option<String> {
        let (c, id) = (build.channel, build.id.as_str());
        let failures = if worked { self.manager.worked(c, id).map(|_| 0) } else { self.manager.failed(c, id) };
        match failures {
            Ok(n) if n >= FAILURES => self.manager.fallback(c, id, &[]).map(|f| f.build_id),
            Ok(_) => None,
            Err(e) => {
                log::warn!("Result of the start of build {id} not saved: {e}");
                None
            }
        }
    }

    fn info(&self, channel: Channel, id: &str) -> Option<BuildInfo> {
        if let Some(b) = lock(&self.known).get(&channel).and_then(|l| l.iter().find(|b| b.build_id == id)) {
            return Some(b.clone());
        }
        self.manager.installed(channel).into_iter().find(|b| b.manifest.build_id == id).map(|b| b.state.info)
    }

    fn blocked(&self, channel: Channel, id: &str) -> GameError {
        let bugs = self.info(channel, id).map(|b| b.known_bugs).unwrap_or_default();
        // the last argument is not shown: the build the launcher offers instead
        let instead = self.manager.fallback(channel, id, &[]).map(|f| f.build_id).unwrap_or_default();
        GameError::new("builds.error.blocked", &[&id, &bugs.iter().map(|b| format!("\n• {b}")).collect::<String>(), &instead])
    }

    /// Asks the server for the builds of a channel; snapshots only when the account may see them.
    async fn refresh(&self, channel: Channel) -> Result<(), Error> {
        // no answer of the release service at all is not a missing build
        let list = self.manager.refresh(&self.api, channel).await.map_err(|e| if matches!(e, Error::NotFound) { Error::Http(404) } else { e })?;
        lock(&self.known).insert(channel, list);
        Ok(())
    }

    /// The builds the player sees, newest first: only the latest ones of a channel ([`kept`]), and an older released
    /// version as long as games start with it.
    fn rows(&self, channel: Channel, running: &[String]) -> Vec<BuildRow> {
        let active = self.manager.channel(channel).active;
        let known = lock(&self.known).get(&channel).cloned().unwrap_or_default();
        let newest = lumora_builds::channel::newest(&known).map(|b| b.build_id.clone());
        let row = |info: BuildInfo, listed: bool, i: Option<&lumora_builds::Installed>| BuildRow {
            // a snapshot with newer content on the server has to be loaded again
            installed: i.is_some_and(|i| channel == Channel::Production || i.manifest.build_number >= info.build_number),
            listed,
            active: active.as_ref() == Some(&info.build_id),
            running: running.contains(&info.build_id),
            newest: newest.as_ref() == Some(&info.build_id),
            failures: i.map_or(0, |i| i.state.failures),
            info,
        };
        let installed = self.manager.installed(channel);
        let mut rows: Vec<BuildRow> = known
            .iter()
            .map(|k| row(k.clone(), true, installed.iter().find(|i| i.manifest.build_id == k.build_id)))
            .filter(|r| r.installed || !matches!(r.info.status, Status::Archived | Status::Blocked | Status::Draft))
            .collect();
        for i in &installed {
            if !rows.iter().any(|r| r.info.build_id == i.manifest.build_id) {
                rows.push(row(i.state.info.clone(), false, Some(i)));
            }
        }
        rows.sort_by_key(|r| std::cmp::Reverse(r.info.build_number));
        let mut place = 0;
        rows.retain(|r| {
            place += 1;
            place <= kept(channel) || channel == Channel::Production && (r.active || r.running)
        });
        rows
    }

    fn snapshot_allowed(&self) -> bool {
        lock(&self.access).as_ref().is_some_and(|a| a.snapshot)
    }
}

/// The hashes of a build under the names the launcher's catalog uses.
fn source(dir: PathBuf, manifest: &lumora_builds::Manifest) -> Source {
    let hashes = manifest.files.iter().filter_map(|f| Some((f.path.clone(), Expected::sha256(&f.sha256).ok()?))).collect();
    Source::Build { dir, hashes }
}

fn megabytes(p: Progress) -> String {
    let mb = |b: u64| b as f64 / 1_048_576.0;
    format!("{:.1} / {:.1} MB", mb(p.done), mb(p.total))
}

// -------------------------------------------------------------------- the page

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BuildRow {
    #[serde(flatten)]
    info: BuildInfo,
    installed: bool,
    /// On the server's list; others exist only on this computer.
    listed: bool,
    active: bool,
    running: bool,
    /// The build the server recommends.
    newest: bool,
    failures: u32,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ChannelView {
    id: &'static str,
    automatic: bool,
    /// None: the files shipped with the launcher (production) or nothing yet (snapshot).
    active: Option<String>,
    builds: Vec<BuildRow>,
    /// The server answered in this session.
    online: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BuildsView {
    channel: &'static str,
    /// Version of the files shipped with the launcher.
    shipped: &'static str,
    channels: Vec<ChannelView>,
    loading: Option<(&'static str, String)>,
}

#[derive(Serialize, Clone)]
struct LoadProgress {
    channel: &'static str,
    id: String,
    done: u64,
    total: u64,
}

fn running(state: &AppState, channel: Channel) -> Vec<String> {
    state.game.running().into_iter().filter_map(|g| g.build).filter(|b| b.channel == channel).map(|b| b.id).collect()
}

fn view(state: &AppState) -> BuildsView {
    let b = state.game.builds();
    let (config, _) = state.game.config();
    let selected = b.channel(&config);
    let mut channels = vec![Channel::Production];
    if b.snapshot_allowed() {
        channels.push(Channel::Snapshot);
    }
    let channels = channels
        .into_iter()
        .map(|c| {
            let cs = b.manager.channel(c);
            let online = lock(&b.known).contains_key(&c);
            ChannelView { id: c.id(), automatic: c == Channel::Snapshot || cs.mode == Mode::Automatic, active: cs.active, builds: b.rows(c, &running(state, c)), online }
        })
        .collect();
    let loading = lock(&b.loading).as_ref().map(|l| (l.build.channel.id(), l.build.id.clone()));
    BuildsView { channel: selected.id(), shipped: crate::VERSION, channels, loading }
}

/// Signs the active account in at the release server, once per session and account (`again`: in any case). Without an
/// account, or when that fails, everything that needs no permission keeps working.
async fn sign_in(app: &AppHandle, again: bool) -> CmdResult<()> {
    let state = app.state::<AppState>();
    let b = state.game.builds();
    let _one = b.signing_in.lock().await;
    let list = state.accounts.list();
    let account = list.accounts.into_iter().find(|a| Some(&a.uuid) == list.active.as_ref());
    let Some(account) = account else {
        *lock(&b.access) = None;
        b.api.set_token(None);
        return Err(UiError { key: "social.no_session".into(), args: Vec::new() });
    };
    if lock(&b.access).as_ref().is_some_and(|a| a.uuid == account.uuid) {
        if !again {
            return Ok(());
        }
    } else {
        *lock(&b.access) = None;
        b.api.set_token(None);
    }
    log_in(app, account).await
}

/// A request about the social account `uuid` with the session of the release server; signs in first where necessary. Only
/// the active account can be meant: another one gets no answer.
pub(crate) async fn own_account(app: &AppHandle, uuid: &str, what: Own<'_>) -> CmdResult<Result<Option<String>, Error>> {
    let state = app.state::<AppState>();
    let b = state.game.builds();
    sign_in(app, false).await?;
    let mut r = b.api.own(uuid, what).await;
    if matches!(r, Err(Error::NotSignedIn)) {
        sign_in(app, true).await?;
        r = b.api.own(uuid, what).await;
    }
    Ok(r.map(|data| data.map(|d| String::from(Box::<str>::from(d)))))
}

/// A request of the moderation, with the same session.
pub(crate) async fn social_admin(app: &AppHandle, uuid: &str, what: &Admin) -> CmdResult<Result<Option<String>, Error>> {
    let state = app.state::<AppState>();
    let b = state.game.builds();
    sign_in(app, false).await?;
    let mut r = b.api.admin(uuid, what).await;
    if matches!(r, Err(Error::NotSignedIn)) {
        sign_in(app, true).await?;
        r = b.api.admin(uuid, what).await;
    }
    Ok(r.map(|data| data.map(|d| String::from(Box::<str>::from(d)))))
}

/// What the page may offer this account: (moderation, limits). The server checks every request again.
pub(crate) async fn social_rights(app: &AppHandle, uuid: &str) -> CmdResult<(bool, bool)> {
    let state = app.state::<AppState>();
    sign_in(app, false).await?;
    let access = lock(&state.game.builds().access);
    let mine = |a: &&Access| a.uuid.replace('-', "").eq_ignore_ascii_case(uuid);
    Ok(access.as_ref().filter(mine).map_or((false, false), |a| (a.moderate, a.limits)))
}

/// The release server ends a session after an hour and when it restarts: signs in again as soon as something needs it.
pub fn stay_signed_in(app: &AppHandle) {
    let handle = app.clone();
    app.state::<AppState>().game.builds().api.on_session_end(move || {
        let app = handle.clone();
        Box::pin(async move {
            let state = app.state::<AppState>();
            let b = state.game.builds();
            let _one = b.signing_in.lock().await;
            if b.api.signed_in() {
                return; // somebody else was faster
            }
            let list = state.accounts.list();
            if let Some(account) = list.accounts.into_iter().find(|a| Some(&a.uuid) == list.active.as_ref()) {
                log::info!("The session at the release server ended, signing in again");
                let _ = log_in(&app, account).await; // the request that needed it says why it failed
            }
        })
    });
}

async fn log_in(app: &AppHandle, account: Account) -> CmdResult<()> {
    let state = app.state::<AppState>();
    let b = state.game.builds();
    let unreachable = || UiError { key: "social.error.unreachable".into(), args: Vec::new() };
    let mut failed = unreachable();
    // a join of Lumora Social at the same moment replaces ours at Mojang: a second try is enough then
    for attempt in 1..=2 {
        let id = match b.api.challenge(&account.username).await {
            Ok(id) => id,
            Err(e) => {
                log::warn!("Release server not available: {e}");
                return Err(unreachable());
            }
        };
        let joined = async {
            crate::social::prove(app, &account.uuid, &id).await.map_err(|e| e.reason())?;
            b.api.sign_in(&id, &account.uuid).await.map_err(|e| {
                log::warn!("Release server: {e}");
                match e {
                    Error::NotAllowed => UiError { key: "social.server.account.not_verified".into(), args: vec![account.username.clone()] },
                    _ => unreachable(),
                }
            })
        };
        match joined.await {
            Ok(permissions) => {
                let may = |what: &str| permissions.iter().any(|p| p == what);
                *lock(&b.access) = Some(Access {
                    uuid: account.uuid,
                    snapshot: may(SNAPSHOT_ACCESS),
                    moderate: may(SOCIAL_MODERATE),
                    limits: may(SOCIAL_SETTINGS),
                });
                return Ok(());
            }
            Err(e) => {
                log::warn!("Sign-in at the release server failed ({attempt}/2): {}", e.key);
                failed = e;
            }
        }
        if attempt == 1 {
            tokio::time::sleep(std::time::Duration::from_secs(2)).await;
        }
    }
    Err(failed)
}

fn changed(app: &AppHandle) {
    let _ = app.emit("builds-changed", ());
}

/// Takes the only download slot; released when the guard is dropped.
struct Slot<'a>(&'a Builds, AppHandle);

impl Drop for Slot<'_> {
    fn drop(&mut self) {
        *lock(&self.0.loading) = None;
        changed(&self.1);
    }
}

fn take_slot<'a>(app: &AppHandle, b: &'a Builds, build: BuildRef) -> CmdResult<(Slot<'a>, Sources<'a>)> {
    let cancel = CancellationToken::new();
    {
        let mut l = lock(&b.loading);
        if l.is_some() {
            return Err(GameError::new("builds.error.busy", &[]).into());
        }
        *l = Some(Loading { build: build.clone(), cancel: cancel.clone() });
    }
    changed(app);
    let mut from = b.sources(cancel);
    let (to, last) = (app.clone(), Mutex::new(std::time::Instant::now()));
    from.progress = Some(Arc::new(move |p| {
        let mut last = lock(&last);
        if p.done == p.total || last.elapsed().as_millis() > 100 {
            *last = std::time::Instant::now();
            let _ = to.emit("builds-progress", LoadProgress { channel: build.channel.id(), id: build.id.clone(), done: p.done, total: p.total });
        }
    }));
    Ok((Slot(b, app.clone()), from))
}

/// Installs the newest build of a channel in automatic mode and removes the ones that are no longer offered.
async fn update(app: &AppHandle, channel: Channel) -> CmdResult<()> {
    let state = app.state::<AppState>();
    let b = state.game.builds();
    let newest = lock(&b.known).get(&channel).and_then(|l| lumora_builds::channel::newest(l)).cloned();
    let automatic = b.manager.channel(channel).mode == Mode::Automatic;
    let Some(newest) = newest.filter(|n| automatic && !b.manager.in_use(channel, n)) else {
        clean_up(&state, channel).await;
        return Ok(());
    };
    if waits(&state, channel, &newest) {
        log::info!("{}/{} has newer content, but a game uses it", channel.id(), newest.build_id);
        return Ok(());
    }
    let newest = newest.build_id;
    let (slot, from) = take_slot(app, b, BuildRef { channel, id: newest })?;
    let selection = Selection::Only(state.game.lumora_needs());
    let updated = b.manager.update(channel, &selection, &from).await.map_err(explain)?;
    drop(slot);
    if let Some(id) = updated {
        log::info!("Lumora updated to {}/{id}", channel.id());
        clean_up(&state, channel).await;
        changed(app);
    }
    Ok(())
}

/// Newer content of an installed snapshot has to wait: the files of a running game cannot be replaced.
fn waits(state: &AppState, channel: Channel, offered: &BuildInfo) -> bool {
    state.game.builds().manager.replaced(channel, offered) && (state.game.is_preparing() || running(state, channel).contains(&offered.build_id))
}

async fn clean_up(state: &AppState, channel: Channel) {
    let b = state.game.builds();
    // without the server's list nobody knows which ones are the latest; a start in progress may be about to use a build
    if lock(&b.known).contains_key(&channel) && !state.game.is_preparing() {
        let running = running(state, channel);
        let stay: Vec<String> = b.rows(channel, &running).into_iter().map(|r| r.info.build_id).collect();
        let gone = b.manager.clean_up(channel, &stay, &running).await;
        if !gone.is_empty() {
            log::info!("Old builds removed: {}", gone.join(", "));
        }
    }
}

#[tauri::command]
pub fn builds_state(state: State<'_, AppState>) -> BuildsView {
    view(&state)
}

/// Loads the lists from the server. Snapshots appear only if the server says so.
#[tauri::command]
pub async fn builds_refresh(app: AppHandle, state: State<'_, AppState>) -> CmdResult<BuildsView> {
    let b = state.game.builds();
    let _ = sign_in(&app, false).await; // what everyone may see needs no account
    b.refresh(Channel::Production).await.map_err(explain)?;
    if b.snapshot_allowed() {
        b.refresh(Channel::Snapshot).await.map_err(explain)?;
        clean_up(&state, Channel::Snapshot).await;
    }
    clean_up(&state, Channel::Production).await;
    Ok(view(&state))
}

/// The check at the launcher's start: updates the chosen channel in automatic mode.
#[tauri::command]
pub async fn builds_auto(app: AppHandle, state: State<'_, AppState>) -> CmdResult<()> {
    let b = state.game.builds();
    let channel = b.channel(&state.game.config().0);
    if channel == Channel::Snapshot {
        let _ = sign_in(&app, false).await;
        if !b.snapshot_allowed() {
            return Ok(());
        }
    }
    b.refresh(channel).await.map_err(explain)?;
    changed(&app);
    update(&app, channel).await
}

#[tauri::command]
pub async fn builds_install(app: AppHandle, state: State<'_, AppState>, channel: String, id: String) -> CmdResult<()> {
    let (b, channel) = (state.game.builds(), channel_of(&channel)?);
    let Some(info) = b.info(channel, &id) else { return Err(explain(Error::NotFound).into()) };
    if waits(&state, channel, &info) {
        return Err(GameError::new("builds.error.running", &[]).into());
    }
    if info.status == Status::Blocked {
        return Err(b.blocked(channel, &id).into());
    }
    if channel == Channel::Snapshot {
        return update(&app, channel).await; // there is only one, and it is always the one in use
    }
    let (_slot, from) = take_slot(&app, b, BuildRef { channel, id })?;
    let selection = Selection::Only(state.game.lumora_needs());
    Ok(b.manager.install_from_server(channel, &info, &selection, &from).await.map_err(explain)?)
}

#[tauri::command]
pub fn builds_cancel(state: State<'_, AppState>) {
    if let Some(l) = lock(&state.game.builds().loading).as_ref() {
        l.cancel.cancel();
    }
}

/// Makes an installed build the default and keeps it until the player changes that. Files other instances need are
/// loaded when they start. Not `pin`: in place of a blocked build, automatic updates go on.
#[tauri::command]
pub async fn builds_use(app: AppHandle, state: State<'_, AppState>, channel: String, id: String, pin: bool) -> CmdResult<()> {
    let (b, channel) = (state.game.builds(), channel_of(&channel)?);
    let nothing = Selection::Only(Vec::new());
    let used = if pin && channel == Channel::Production { b.manager.choose(channel, &id, &nothing).await } else { b.manager.activate(channel, &id, &nothing).await };
    match used {
        Err(Error::Blocked(_)) => return Err(b.blocked(channel, &id).into()),
        r => r.map_err(explain)?,
    }
    set_channel(&state, channel)?;
    changed(&app);
    Ok(())
}

#[tauri::command]
pub fn builds_use_shipped(app: AppHandle, state: State<'_, AppState>) -> CmdResult<()> {
    state.game.builds().manager.use_shipped(Channel::Production).map_err(explain)?;
    set_channel(&state, Channel::Production)?;
    changed(&app);
    Ok(())
}

/// Always the newest build from now on (and right away), or stay with the current one.
#[tauri::command]
pub async fn builds_automatic(app: AppHandle, state: State<'_, AppState>, channel: String, on: bool) -> CmdResult<()> {
    let channel = channel_of(&channel)?;
    let mode = if on || channel == Channel::Snapshot { Mode::Automatic } else { Mode::Manual };
    state.game.builds().manager.set_mode(channel, mode).map_err(explain)?;
    changed(&app);
    update(&app, channel).await
}

#[tauri::command]
pub async fn builds_remove(app: AppHandle, state: State<'_, AppState>, channel: String, id: String) -> CmdResult<()> {
    let channel = channel_of(&channel)?;
    if state.game.is_preparing() {
        return Err(GameError::new("play.preparing", &[]).into());
    }
    state.game.builds().manager.remove(channel, &id, &running(&state, channel)).await.map_err(explain)?;
    changed(&app);
    Ok(())
}

fn set_channel(state: &AppState, channel: Channel) -> CmdResult<()> {
    let (mut config, _) = state.game.config();
    if config.string("buildChannel").as_deref().unwrap_or("production") != channel.id() {
        config.set("buildChannel", channel.id());
        config.save().map_err(GameError::from)?;
    }
    Ok(())
}

/// The channel games start with.
#[tauri::command]
pub async fn builds_set_channel(app: AppHandle, state: State<'_, AppState>, channel: String) -> CmdResult<()> {
    let (b, channel) = (state.game.builds(), channel_of(&channel)?);
    if channel == Channel::Snapshot && !b.snapshot_allowed() {
        return Err(GameError::new("builds.error.not_allowed", &[]).into());
    }
    set_channel(&state, channel)?;
    changed(&app);
    update(&app, channel).await
}

/// The answer to "your settings come from a newer build": the backup or separate settings, for the next start.
#[tauri::command]
pub fn builds_data_choice(state: State<'_, AppState>, backup: bool) {
    *lock(&state.game.builds().downgrade) = Some(if backup { Downgrade::Backup } else { Downgrade::Separate });
}

#[cfg(test)]
mod tests {
    use super::*;

    fn config(dir: &Path, text: &str) -> Config {
        std::fs::write(dir.join("launcher.json"), text).unwrap();
        Config::load(&dir.join("launcher.json"))
    }

    fn silent() -> Report {
        Arc::new(|_, _, _| {})
    }

    #[tokio::test]
    async fn without_an_installed_build_the_shipped_files_are_used() {
        let d = tempfile::tempdir().unwrap();
        let b = Builds::open(d.path(), &d.path().join("bundled"));
        let need = Some(("26.3".to_string(), None));
        let c = config(d.path(), "{}");
        let used = b.for_start(&c, need.clone(), &silent(), CancellationToken::new()).await.unwrap();
        assert!(used.build.is_none() && matches!(&used.source, Source::Shipped(p) if p.ends_with("bundled")));
        let shared = d.path().join("data").join("shared");
        assert_eq!(b.data_dir(&c, &used, &shared).unwrap(), shared);

        // a snapshot channel in the settings file gives no access and no files
        let c = config(d.path(), r#"{"buildChannel":"snapshot"}"#);
        let e = b.for_start(&c, need.clone(), &silent(), CancellationToken::new()).await.err().unwrap();
        assert_eq!(e.key, "builds.error.no_snapshot");
        *lock(&b.access) = Some(Access { uuid: "x".into(), snapshot: false, moderate: false, limits: false });
        let e = b.for_start(&c, need, &silent(), CancellationToken::new()).await.err().unwrap();
        assert_eq!(e.key, "builds.error.not_allowed");
        assert!(b.for_start(&c, None, &silent(), CancellationToken::new()).await.is_ok(), "Vanilla needs no build");
    }

    #[tokio::test]
    async fn a_blocked_shipped_version_does_not_start() {
        let d = tempfile::tempdir().unwrap();
        let b = Builds::open(d.path(), d.path());
        let info = BuildInfo { build_id: crate::VERSION.into(), status: Status::Blocked, known_bugs: vec!["Welten".into()], ..Default::default() };
        lock(&b.known).insert(Channel::Production, vec![info]);
        let e = b.for_start(&config(d.path(), "{}"), Some(("26.3".into(), None)), &silent(), CancellationToken::new()).await.err().unwrap();
        assert_eq!((e.key, e.args[1].as_str()), ("builds.error.blocked", "\n• Welten"));
    }

    #[test]
    fn only_the_latest_builds_are_shown() {
        let d = tempfile::tempdir().unwrap();
        let b = Builds::open(d.path(), d.path());
        let info = |id: &str, n: u64, status| BuildInfo { build_id: id.into(), build_number: n, status, ..Default::default() };
        let list = || vec![info("0.4.3", 3, Status::Active), info("0.4.6", 6, Status::Active), info("0.4.7", 7, Status::Blocked), info("0.4.4", 4, Status::Active), info("0.4.5", 5, Status::Active)];
        lock(&b.known).insert(Channel::Production, list());
        lock(&b.known).insert(Channel::Snapshot, list());
        let ids = |c, running: &[String]| b.rows(c, running).into_iter().map(|r| r.info.build_id).collect::<Vec<_>>();
        assert_eq!(ids(Channel::Production, &[]), ["0.4.6", "0.4.5"]);
        assert_eq!(ids(Channel::Production, &["0.4.3".into()]), ["0.4.6", "0.4.5", "0.4.3"], "a game still runs with it");
        assert_eq!(ids(Channel::Snapshot, &["0.4.3".into()]), ["0.4.6"]);
        assert!(b.rows(Channel::Production, &[])[0].newest);
    }

    #[test]
    fn snapshots_get_their_own_settings() {
        let d = tempfile::tempdir().unwrap();
        let b = Builds::open(d.path(), d.path());
        let c = config(d.path(), r#"{"buildChannel":"snapshot"}"#);
        let used = Used { source: Source::Shipped(d.path().into()), build: Some(BuildRef { channel: Channel::Snapshot, id: "abc12".into() }), schema: 1 };
        let shared = d.path().join("data").join("shared");
        std::fs::create_dir_all(shared.join("config")).unwrap();
        std::fs::write(shared.join("config").join("a.json"), "1").unwrap();
        let snap = b.data_dir(&c, &used, &shared).unwrap();
        assert_eq!(snap, d.path().join("data").join("snapshot"));
        assert!(snap.join("config").join("a.json").is_file());
        let own = d.path().join("instances").join("26.3");
        assert_eq!(b.data_dir(&c, &used, &own).unwrap(), own.join("snapshot"));
    }
}
