//! "Geräte und Schlüssel": the devices of the own account, their approval, and the safety numbers of friends. The server
//! only passes things on; what counts is signed and checked in [`crate::e2ee`]. Every change is on the disk before the
//! server hears of it, and [`start`] compares both after every sign-in, so an answer that got lost or a crash at any
//! place is made good there. There is no encrypted chat yet: this prepares it.

use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use base64::{engine::general_purpose::STANDARD as B64, Engine};
use lumora_e2ee::{ApprovalRequest, DeviceId, DeviceKind, DeviceList, Error, IdentityData, PcId, PendingPc, PublicKey, RecoveryKey, Verdict};
use serde::Serialize;
use serde_json::{json, Value};
use zeroize::Zeroizing;

use super::client::{Client, Event};
use super::model::{flag, num, text, Failure};
use super::rules;
use crate::e2ee::files::{id, Folder, Goal};
use crate::e2ee::pc::{self, Decision, Look, Proof, Signed, Standing};
use crate::UiError;

const NAME_MAX: usize = 32;
/// Groups of the recovery key the player has to type to show that it is written down.
const ASKED: usize = 3;
const PACKAGES: usize = lumora_e2ee::MAX_PACKAGES;
/// How long a confirmed change waits before it looks again whether the game has ended.
const GAME_WAIT: Duration = Duration::from_secs(20);

type Result<T> = std::result::Result<T, Failure>;
type Playing = Arc<dyn Fn() -> bool + Send + Sync>;

/// Where the keys are, and whether a game runs that may use them.
#[derive(Clone)]
pub struct Place {
    folder: Folder,
    playing: Playing,
}

impl Place {
    /// None where keys cannot be stored safely: this client then does not offer encryption at all.
    pub fn new(data: &Path, uuid: &str, playing: Playing) -> Option<Self> {
        if !crate::secret::ENCRYPTS || !cfg!(feature = "cipher") {
            return None;
        }
        Some(Self { folder: Folder::of(data, uuid)?, playing })
    }
}

/// A new PC that asks to be let in, as the server passes it on. Only the code says whether it is the right one.
#[derive(Clone, Debug, PartialEq, Eq)]
struct Asking {
    pc: PcId,
    name: String,
    launcher: PublicKey,
    game: PublicKey,
    nonce: [u8; 32],
    expires: i64,
}

/// What the server said on this connection.
#[derive(Clone)]
struct Server {
    challenge: [u8; 32],
    session: String,
    identity: Option<IdentityData>,
    asking: Option<Asking>,
    /// When a new identity takes effect.
    reset: Option<i64>,
    /// It has a backup of the identity.
    recovery: bool,
}

#[derive(Default)]
struct State {
    /// Counts the connections: an answer to an older one says nothing any more.
    conn: u64,
    server: Option<Server>,
    look: Option<Look>,
    error: Option<Error>,
    /// What this PC asked to be let in, with its end. Not on the disk: after a new start the player asks again.
    request: Option<(ApprovalRequest, i64)>,
    /// The PC that asks, with the wrong codes for it.
    checked: Option<(Asking, PendingPc)>,
    /// Signed in as a device on this connection.
    signed_in: bool,
    /// A look follows when the game has ended.
    waiting: bool,
    /// Counts up when something about the keys changed: the page then asks again.
    revision: u64,
}

/// A new recovery key while the player writes it down. It is only used once he has shown that he has it.
struct Fresh {
    key: RecoveryKey,
    asked: Vec<usize>,
}

pub struct Devices {
    place: Option<Place>,
    state: Mutex<State>,
    /// One change after the other.
    turn: tokio::sync::Mutex<()>,
    fresh: Mutex<Option<Fresh>>,
}

/// What the page shows without asking the server.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct View {
    /// False: this system cannot keep the keys safely.
    available: bool,
    standing: &'static str,
    error: Option<UiError>,
    manages: bool,
    signed_in: bool,
    recovery: bool,
    reset: Option<i64>,
    /// The new identity that waits was made on this PC.
    reset_here: bool,
    /// The code this PC shows to be let in.
    code: Option<Code>,
    /// This PC asked to be let in, also if it has no code to show any more.
    joining: bool,
    /// A new PC that asks to be let in.
    pending: Option<NewPc>,
    waits_for_game: bool,
    /// PCs in the signed list.
    pcs: usize,
    revision: u64,
}

#[derive(Serialize)]
struct Code {
    code: String,
    expires: i64,
}

#[derive(Serialize)]
struct NewPc {
    name: String,
    expires: i64,
}

#[derive(Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Pc {
    pc: String,
    name: String,
    own: bool,
    /// Removed by the server, still in the signed list.
    blocked: bool,
    since: i64,
    /// The beginning of the day, 0 when the server does not say.
    last_active: i64,
}

#[derive(Serialize)]
pub struct Recovery {
    #[serde(serialize_with = "shown")]
    groups: Vec<Zeroizing<String>>,
    /// Which of them are asked for, counted from 0.
    asked: Vec<usize>,
}

fn shown<S: serde::Serializer>(groups: &[Zeroizing<String>], s: S) -> std::result::Result<S::Ok, S::Error> {
    s.collect_seq(groups.iter().map(|g| g.as_str()))
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Safety {
    /// `none` (no identity), `same`, `changed` (not accepted yet), `rollback`, `invalid`
    state: &'static str,
    number: Option<String>,
    verified: bool,
    was_verified: bool,
    since: i64,
}

fn plain(key: &str) -> Failure {
    UiError { key: key.into(), args: Vec::new() }.into()
}

fn why(e: Error) -> UiError {
    UiError { key: format!("devices.error.{}", e.code()), args: Vec::new() }
}

impl From<Error> for Failure {
    fn from(e: Error) -> Self {
        why(e).into()
    }
}

fn now() -> i64 {
    crate::game::stats::now_millis() as i64
}

// ---- reading what the server sends

fn blob<const N: usize>(o: &Value, key: &str) -> Option<[u8; N]> {
    B64.decode(text(o, key)).ok()?.try_into().ok()
}

fn identity_data(v: Option<&Value>) -> Option<IdentityData> {
    let o = v.filter(|v| !v.is_null())?;
    let ids = o.get("blocked").and_then(Value::as_array).into_iter().flatten();
    Some(IdentityData {
        // kept although unreadable: "nothing" would mean that the account has no identity
        list: B64.decode(text(o, "list")).unwrap_or_default(),
        sig: B64.decode(text(o, "sig")).unwrap_or_default(),
        blocked: ids.filter_map(|v| id(v.as_str()?)).take(64).collect(),
    })
}

fn asking(v: Option<&Value>) -> Option<Asking> {
    let o = v?;
    let devices = o.get("devices")?.as_array()?;
    let key = |kind: &str| {
        let mut of = devices.iter().filter(|d| text(d, "kind") == kind);
        of.next().and_then(|d| blob(d, "key")).filter(|_| of.next().is_none())
    };
    Some(Asking {
        pc: id(text(o, "pc"))?,
        name: rules::clean(text(o, "name"), NAME_MAX, false),
        launcher: key("launcher")?,
        game: key("game")?,
        nonce: blob(o, "nonce")?,
        expires: num(o, "expires"),
    })
}

fn due(o: Option<&Value>) -> Option<i64> {
    o.map(|o| num(o, "due")).filter(|d| *d > 0)
}

impl Server {
    fn read(o: &Value) -> Option<Self> {
        Some(Self {
            challenge: blob(o, "challenge")?,
            session: text(o, "session").to_string(),
            identity: identity_data(o.get("identity")),
            asking: asking(o.get("pending")),
            reset: due(o.get("reset")),
            recovery: flag(o, "recovery"),
        })
    }

    fn blocked(&self) -> Vec<DeviceId> {
        self.identity.as_ref().map(|i| i.blocked.clone()).unwrap_or_default()
    }
}

fn proofs(list: &[Proof]) -> Value {
    let one = |p: &Proof| {
        let kind = if p.kind == DeviceKind::Launcher { "launcher" } else { "game" };
        json!({"key": B64.encode(p.key), "kind": kind, "sig": B64.encode(&p.sig)})
    };
    list.iter().map(one).collect()
}

fn signed(op: &str, s: &Signed) -> Value {
    json!({"op": op, "list": B64.encode(&s.list), "sig": B64.encode(&s.sig)})
}

fn pcs(list: &DeviceList) -> Vec<PcId> {
    let mut pcs: Vec<PcId> = list.devices.iter().map(|d| d.pc).collect();
    pcs.sort_unstable();
    pcs.dedup();
    pcs
}

/// The PCs of the signed list with what the server knows about them. A PC only the server talks about does not count, and
/// one it does not mention is shown all the same.
fn merged(list: &DeviceList, own: Option<PcId>, blocked: &[DeviceId], answer: &Value) -> Vec<Pc> {
    let said = answer.get("pcs").and_then(Value::as_array).map(Vec::as_slice).unwrap_or_default();
    let one = |pc: PcId| {
        let devices = || list.devices.iter().filter(|d| d.pc == pc);
        let hex = hex::encode(pc);
        let known = said.iter().find(|o| text(o, "pc") == hex);
        let active = known.and_then(|o| o.get("devices")?.as_array()).into_iter().flatten().map(|d| num(d, "lastActive")).max();
        Pc {
            name: known.map(|o| rules::clean(text(o, "name"), NAME_MAX, false)).unwrap_or_default(),
            own: own == Some(pc),
            blocked: devices().any(|d| blocked.contains(&d.id)),
            since: devices().map(|d| i64::try_from(d.since).unwrap_or(0)).min().unwrap_or(0),
            last_active: active.unwrap_or(0),
            pc: hex,
        }
    };
    let mut out: Vec<Pc> = pcs(list).into_iter().map(one).collect();
    out.sort_by_key(|p| (!p.own, p.since));
    out
}

impl State {
    /// This PC waits to be let in, as far as the disk says.
    fn joining(&self) -> bool {
        self.look.as_ref().and_then(|l| l.plan.as_ref()).is_some_and(|p| p.goal == Goal::Join)
    }
}

impl Devices {
    pub fn new(place: Option<Place>) -> Self {
        Self { place, state: Mutex::default(), turn: Default::default(), fresh: Mutex::default() }
    }

    /// Whether this client tells the server that it knows devices.
    pub fn offered(&self) -> bool {
        self.place.is_some()
    }

    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn fresh(&self) -> MutexGuard<'_, Option<Fresh>> {
        self.fresh.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// The id of this connection in the list of the open ones.
    pub fn session(&self) -> Option<String> {
        self.state().server.as_ref().map(|s| s.session.clone()).filter(|s| !s.is_empty())
    }

    /// The PC a device of the own signed list belongs to.
    pub fn pc_of(&self, device: &str) -> Option<String> {
        let s = self.state();
        Some(hex::encode(s.look.as_ref()?.list.as_ref()?.device(&id(device)?)?.pc))
    }

    pub fn view(&self) -> View {
        let s = self.state();
        let look = s.look.as_ref();
        let standing = match look.filter(|_| s.server.is_some() && s.error.is_none()).map(|l| l.standing) {
            None => "unknown",
            Some(Standing::NoIdentity) => "none",
            Some(Standing::NotHere) => "other",
            Some(Standing::Active) => "active",
            Some(Standing::Blocked) => "blocked",
            Some(Standing::Removed) => "removed",
            Some(Standing::Changed { .. }) => "changed",
            Some(Standing::Rollback) => "rollback",
            Some(Standing::Invalid) => "invalid",
        };
        let server = s.server.as_ref();
        let manages = look.is_some_and(|l| l.manages);
        let asks = server.and_then(|x| x.asking.as_ref()).filter(|p| manages && standing == "active" && p.expires > now());
        let request = s.request.as_ref().filter(|(_, expires)| s.joining() && *expires > now());
        View {
            available: self.place.is_some(),
            standing,
            error: s.error.map(why),
            manages,
            signed_in: s.signed_in,
            recovery: server.is_some_and(|x| x.recovery),
            reset: server.and_then(|x| x.reset),
            reset_here: look.and_then(|l| l.plan.as_ref()).is_some_and(|p| p.goal == Goal::Reset),
            code: request.map(|(r, expires)| Code { code: r.code(), expires: *expires }),
            joining: s.joining(),
            pending: asks.map(|p| NewPc { name: p.name.clone(), expires: p.expires }),
            waits_for_game: look.is_some_and(|l| l.waits_for_game),
            pcs: look.and_then(|l| l.list.as_ref()).map_or(0, |l| pcs(l).len()),
            revision: s.revision,
        }
    }

    /// One step on the disk, away from the threads of the connection.
    async fn work<T: Send + 'static>(&self, f: impl FnOnce(&Place) -> lumora_e2ee::Result<T> + Send + 'static) -> Result<T> {
        let place = self.place.clone().ok_or(Error::Unavailable)?;
        let done = tauri::async_runtime::spawn_blocking(move || f(&place)).await.map_err(|_| Error::Io)?;
        Ok(done?)
    }

    fn server(&self) -> Result<(u64, Server)> {
        let s = self.state();
        let server = s.server.clone().ok_or_else(|| plain("social.error.not_connected"))?;
        Ok((s.conn, server))
    }

    /// Changes what is known about the server, if it is still there.
    fn learned(&self, f: impl FnOnce(&mut Server)) {
        if let Some(s) = &mut self.state().server {
            f(s);
        }
    }

    /// The connection is gone: what was signed for it is worth nothing any more.
    pub fn disconnected(&self) {
        let mut s = self.state();
        s.conn += 1;
        s.server = None;
        s.signed_in = false;
    }

    /// `welcome` came. Returns whether there is something to compare.
    pub fn welcome(&self, o: Option<&Value>) -> bool {
        let mut s = self.state();
        s.conn += 1;
        s.signed_in = false;
        s.server = o.filter(|_| self.place.is_some()).and_then(Server::read);
        s.server.is_some()
    }

    /// A message of the server about the own devices. True: compare again.
    pub fn told(&self, op: &str, o: &Value) -> bool {
        let mut s = self.state();
        let Some(server) = &mut s.server else { return false };
        match op {
            "device.changed" => {
                server.identity = identity_data(o.get("identity"));
                true
            }
            "device.pending" => {
                server.asking = asking(o.get("pending"));
                false
            }
            "identity.reset" => {
                server.reset = due(Some(o));
                false
            }
            _ => false,
        }
    }
}

// ---- comparing

/// Compares the disk with the server and does what follows from it. Runs after every `welcome` and whenever the server
/// says that the own devices changed.
pub fn start(client: &Arc<Client>) {
    let client = client.clone();
    tauri::async_runtime::spawn(async move {
        let _turn = client.devices.turn.lock().await;
        reconcile(&client).await;
    });
}

/// With the turn.
async fn reconcile(client: &Arc<Client>) {
    if let Err(e) = compare(client).await {
        log::warn!("Lumora Social: devices: {}", e.error.key);
    }
    client.fire(Event::State);
}

async fn compare(client: &Arc<Client>) -> Result<()> {
    let d = &client.devices;
    let (conn, server) = d.server()?;
    let place = d.place.clone().ok_or(Error::Unavailable)?;
    let data = server.identity.clone();
    let looked = tauri::async_runtime::spawn_blocking(move || pc::look(&place.folder, data.as_ref(), (place.playing)())).await;
    let look = match looked.unwrap_or(Err(Error::Io)) {
        Ok(look) => look,
        Err(e) => {
            let mut s = d.state();
            s.look = None;
            s.error = Some(e);
            return Err(e.into());
        }
    };
    let (standing, waits) = (look.standing, look.waits_for_game);
    {
        let mut s = d.state();
        if s.conn != conn {
            return Ok(()); // the next connection compares again
        }
        s.look = Some(look);
        s.error = None;
        s.revision += 1;
        if !s.joining() {
            s.request = None;
        }
    }
    if waits {
        wait_for_game(client);
    }
    if standing == Standing::Active {
        sign_in(client, conn, &server).await?;
    }
    Ok(())
}

fn wait_for_game(client: &Arc<Client>) {
    if std::mem::replace(&mut client.devices.state().waiting, true) {
        return;
    }
    let client = Arc::downgrade(client);
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(GAME_WAIT).await;
        if let Some(client) = client.upgrade() {
            client.devices.state().waiting = false;
            start(&client);
        }
    });
}

async fn sign_in(client: &Arc<Client>, conn: u64, server: &Server) -> Result<()> {
    let d = &client.devices;
    if d.state().signed_in {
        return Ok(());
    }
    let challenge = server.challenge;
    let (device, sig) = d.work(move |p| pc::hello(&p.folder, &challenge)).await?;
    client.call(json!({"op": "device.hello", "device": hex::encode(device), "sig": B64.encode(sig)})).await?;
    {
        let mut s = d.state();
        if s.conn != conn {
            return Ok(());
        }
        s.signed_in = true;
    }
    // the emergency package changes every week; `keys.low` asks for the others
    publish(client, 0).await
}

async fn publish(client: &Client, n: usize) -> Result<()> {
    let (new, last) = client.devices.work(move |p| pc::packages(&p.folder, n)).await?;
    let new: Vec<String> = new.iter().map(|k| B64.encode(k)).collect();
    client.call(json!({"op": "keys.publish", "packages": new, "lastResort": B64.encode(last)})).await.map(|_| ())
}

/// `keys.low`: the server has only `count` packages of this device left.
pub fn refill(client: &Arc<Client>, count: i64) {
    let client = client.clone();
    tauri::async_runtime::spawn(async move {
        let _turn = client.devices.turn.lock().await;
        let missing = PACKAGES - usize::try_from(count).unwrap_or(0).min(PACKAGES);
        if missing == 0 || !client.devices.state().signed_in {
            return;
        }
        if let Err(e) = publish(&client, missing).await {
            log::warn!("Lumora Social: key packages: {}", e.error.key);
        }
    });
}

/// `identity.changed`: only whom this PC already knows is compared; for others it is enough to look at the player.
pub fn friend_changed(client: &Arc<Client>, o: &Value) {
    let Some(uuid) = rules::uuid(text(o, "uuid")).filter(|u| u != client.uuid()) else { return };
    let (Some(data), Some(account)) = (identity_data(o.get("identity")), id(&uuid)) else { return };
    let client = client.clone();
    tauri::async_runtime::spawn(async move {
        let _turn = client.devices.turn.lock().await;
        if client.devices.state().look.as_ref().is_none_or(|l| l.standing != Standing::Active) {
            return;
        }
        let compared = client.devices.work(move |p| {
            let Some(before) = pc::player(&p.folder, &account, None)?.contact else { return Ok(None) };
            let now = pc::player(&p.folder, &account, Some(&data))?;
            Ok(now.verdict.filter(|_| !before.unaccepted))
        });
        let compared = compared.await;
        client.devices.state().revision += 1;
        client.fire(Event::State);
        if let Ok(Some(Verdict::Changed { was_verified })) = compared {
            let key = if was_verified { "devices.friend.changed_verified" } else { "devices.friend.changed" };
            let args = vec![client.friend_name(&uuid).unwrap_or_else(|| uuid[..8].to_string())];
            client.fire(Event::Notice { notice: UiError { key: key.into(), args } });
        }
    });
}

// ---- what the player does

/// Asks the server for the own identity again: something else may have happened meanwhile.
async fn refresh(client: &Client) -> Result<Option<IdentityData>> {
    let answer = client.call(json!({"op": "identity.get", "uuid": client.uuid()})).await?;
    let data = identity_data(answer.get("identity"));
    client.devices.learned(|s| s.identity = data.clone());
    Ok(data)
}

/// The server took this list; its own message about it may come later.
fn taken(client: &Client, list: &Signed) {
    client.devices.learned(|s| {
        let blocked = s.blocked();
        s.identity = Some(IdentityData { list: list.list.clone(), sig: list.sig.clone(), blocked });
    });
}

/// Compares after a change; after a refusal with what the server says now.
async fn settled<T>(client: &Arc<Client>, r: Result<T>) -> Result<T> {
    if r.is_err() {
        let _ = refresh(client).await;
    }
    reconcile(client).await;
    r
}

async fn send_list(client: &Client, list: Signed) -> Result<()> {
    client.call(signed("device.list", &list)).await?;
    taken(client, &list);
    Ok(())
}

fn name(raw: &str) -> Result<String> {
    let name = rules::clean(raw, NAME_MAX, false);
    if name.is_empty() {
        return Err(plain("devices.error.name"));
    }
    Ok(name)
}

/// A new identity made here waits for its time: other keys would take its place on the disk.
fn no_reset_waits(d: &Devices) -> Result<()> {
    let s = d.state();
    let here = s.look.as_ref().and_then(|l| l.plan.as_ref()).is_some_and(|p| p.goal == Goal::Reset);
    if here && s.server.as_ref().is_some_and(|x| x.reset.is_some()) {
        return Err(plain("devices.error.reset_waits"));
    }
    Ok(())
}

fn no_identity() -> Failure {
    plain("social.server.identity.missing")
}

/// The first identity of the account, with this PC as its first device.
pub async fn set_up(client: &Arc<Client>, raw: &str) -> Result<()> {
    let (d, name) = (&client.devices, name(raw)?);
    let _turn = d.turn.lock().await;
    let (_, server) = d.server()?;
    if server.identity.is_some() {
        return Err(plain("social.server.identity.exists"));
    }
    let (n, challenge) = (name.clone(), server.challenge);
    let (list, devices) = d.work(move |p| pc::prepare_identity(&p.folder, None, &n, &challenge)).await?;
    let mut body = signed("identity.create", &list);
    body["name"] = name.into();
    body["devices"] = proofs(&devices);
    let sent = client.call(body).await.map(|_| taken(client, &list));
    settled(client, sent).await
}

/// Asks to be let in; the view then has the code.
pub async fn join(client: &Arc<Client>, raw: &str) -> Result<()> {
    let name = name(raw)?;
    let _turn = client.devices.turn.lock().await;
    let sent = register(client, &name).await.map(|_| ());
    settled(client, sent).await
}

/// With the turn. The identity is fetched and settled before the random part of the code is made.
async fn register(client: &Client, name: &str) -> Result<IdentityData> {
    let d = &client.devices;
    no_reset_waits(d)?;
    let data = refresh(client).await?.ok_or_else(no_identity)?;
    let there = DeviceList::parse(&data.list)?;
    let active = pcs(&there).into_iter().filter(|p| !there.devices.iter().any(|d| d.pc == *p && data.blocked.contains(&d.id)));
    if active.count() >= lumora_e2ee::MAX_PCS {
        return Err(plain("social.server.device.too_many"));
    }
    let (_, server) = d.server()?;
    let (n, challenge, of) = (name.to_string(), server.challenge, data.clone());
    let j = d.work(move |p| pc::prepare_join(&p.folder, &of, &n, &challenge)).await?;
    let body = json!({
        "op": "device.register",
        "pc": hex::encode(j.pc),
        "name": name,
        "identity": B64.encode(j.request.identity()),
        "nonce": B64.encode(j.request.nonce()),
        "devices": proofs(&j.proofs),
    });
    let answer = client.call(body).await?;
    d.state().request = Some((j.request, num(&answer, "expires")));
    Ok(data)
}

pub async fn cancel_join(client: &Arc<Client>) -> Result<()> {
    let d = &client.devices;
    let _turn = d.turn.lock().await;
    if let Some(mine) = d.work(|p| pc::waiting(&p.folder)).await? {
        // may be over already; what counts is that nothing waits here any more
        let _ = client.call(json!({"op": "device.reject", "pc": hex::encode(mine)})).await;
        d.work(|p| pc::drop_plan(&p.folder)).await?;
    }
    d.state().request = None;
    reconcile(client).await;
    Ok(())
}

/// The recovery key makes this PC manage the devices; one that is none of them yet lets itself in with it.
pub async fn restore(client: &Arc<Client>, raw: &str, typed: Zeroizing<String>) -> Result<()> {
    let d = &client.devices;
    let key = RecoveryKey::parse(&typed).map_err(|_| plain("devices.error.recovery_typo"))?;
    drop(typed);
    let _turn = d.turn.lock().await;
    let active = d.state().look.as_ref().is_some_and(|l| l.standing == Standing::Active);
    let done = open_backup(client, raw, key, active).await;
    settled(client, done).await
}

async fn open_backup(client: &Client, raw: &str, key: RecoveryKey, active: bool) -> Result<()> {
    let d = &client.devices;
    let data = if active { refresh(client).await?.ok_or_else(no_identity)? } else { register(client, &name(raw)?).await? };
    let answer = client.call(json!({"op": "recovery.get"})).await?;
    let backup = Some(text(&answer, "data")).filter(|b| !b.is_empty()).and_then(|b| B64.decode(b).ok());
    let backup = backup.ok_or_else(|| plain("devices.error.no_backup"))?;
    let of = data.clone();
    let opened = d.work(move |p| match pc::restore(&p.folder, &key, &backup, &of) {
        Err(Error::Invalid) => Ok(false),
        r => r.map(|()| true),
    });
    if !opened.await? {
        return Err(plain("devices.error.recovery_wrong"));
    }
    if active {
        return Ok(());
    }
    let list = d.work(move |p| pc::admit_itself(&p.folder, &data)).await?.ok_or(Error::NotTrusted)?;
    send_list(client, list).await
}

/// "That was not me": a blocked PC that still has the identity refuses the new one that waits, and comes back with new
/// keys, since the old ones stay blocked for good.
pub async fn reclaim(client: &Arc<Client>, raw: &str) -> Result<()> {
    let name = name(raw)?;
    let _turn = client.devices.turn.lock().await;
    let done = come_back(client, &name).await;
    settled(client, done).await
}

async fn come_back(client: &Client, name: &str) -> Result<()> {
    if client.devices.server()?.1.reset.is_some() {
        cancel_reset(client).await?;
    }
    let data = register(client, name).await?;
    let list = client.devices.work(move |p| pc::admit_itself(&p.folder, &data)).await?.ok_or(Error::NotTrusted)?;
    send_list(client, list).await
}

/// "That was me": the keys that manage the devices leave this PC as well.
pub async fn give_up(client: &Arc<Client>) -> Result<()> {
    let _turn = client.devices.turn.lock().await;
    if !client.devices.state().look.as_ref().is_some_and(|l| l.standing == Standing::Blocked) {
        return Err(Error::Invalid.into());
    }
    client.devices.work(|p| pc::leave(&p.folder)).await?;
    reconcile(client).await;
    Ok(())
}

/// Lets the new PC in if `typed` is the code it shows.
pub async fn approve(client: &Arc<Client>, typed: String) -> Result<()> {
    let d = &client.devices;
    let _turn = d.turn.lock().await;
    let (_, server) = d.server()?;
    let blocked = server.blocked();
    let new = server.asking.filter(|p| p.expires > now()).ok_or_else(|| plain("social.server.device.pending_expired"))?;
    let before = d.state().checked.take().filter(|(of, _)| *of == new);
    let mut waiting = before.map_or_else(|| PendingPc::new(&new.pc, &new.launcher, &new.game, &new.nonce), |(_, w)| w);
    let (waiting, next) = d.work(move |p| {
        let next = pc::approve(&p.folder, &mut waiting, &typed, &blocked);
        Ok((waiting, next))
    }).await?;
    let left = waiting.attempts_left();
    let pc = new.pc;
    d.state().checked = Some((new, waiting));
    let Some(next) = next? else {
        if left == 0 {
            refuse(client, pc).await?;
            return Err(plain("devices.error.code_refused"));
        }
        return Err(UiError { key: "devices.error.code_wrong".into(), args: vec![left.to_string()] }.into());
    };
    let sent = send_list(client, next).await;
    if sent.is_ok() {
        d.learned(|s| s.asking = None);
    }
    settled(client, sent).await
}

async fn refuse(client: &Client, pc: PcId) -> Result<()> {
    client.call(json!({"op": "device.reject", "pc": hex::encode(pc)})).await?;
    client.devices.learned(|s| s.asking = None);
    client.fire(Event::State);
    Ok(())
}

pub async fn reject(client: &Client) -> Result<()> {
    let _turn = client.devices.turn.lock().await;
    let (_, server) = client.devices.server()?;
    match server.asking {
        Some(p) => refuse(client, p.pc).await,
        None => Ok(()),
    }
}

/// Removes a PC: the server shuts it out at once, then the signed list says so to everybody. If only the first happens,
/// the PC stays in the list as blocked, and removing it again does the rest. That is never done by itself: a PC may also
/// be blocked by somebody who only took over the Minecraft session.
pub async fn remove(client: &Arc<Client>, pc: &str) -> Result<()> {
    let d = &client.devices;
    let gone = id(pc).ok_or(Error::Invalid)?;
    let _turn = d.turn.lock().await;
    let (manages, own, last) = {
        let s = d.state();
        let look = s.look.as_ref().ok_or_else(|| plain("social.error.not_connected"))?;
        let left = look.list.as_ref().map_or(0, |l| pcs(l).iter().filter(|p| **p != gone).count());
        (look.manages, look.pc == Some(gone), left == 0)
    };
    if last {
        return Err(plain("devices.error.last_pc"));
    }
    if own {
        if manages {
            // signed while this PC still can; the list alone also ends its devices
            let next = d.work(move |p| pc::shorter_list(&p.folder, &gone)).await?;
            send_list(client, next).await?;
        } else {
            client.call(json!({"op": "device.revoke", "pc": pc})).await?;
        }
        d.work(|p| pc::leave(&p.folder)).await?;
        reconcile(client).await;
        return Ok(());
    }
    let removed = shut_out(client, gone, manages).await;
    let _ = refresh(client).await;
    reconcile(client).await;
    removed
}

async fn shut_out(client: &Client, gone: PcId, manages: bool) -> Result<()> {
    client.call(json!({"op": "device.revoke", "pc": hex::encode(gone)})).await?;
    if manages {
        let next = client.devices.work(move |p| pc::shorter_list(&p.folder, &gone)).await?;
        send_list(client, next).await?;
    }
    Ok(())
}

pub async fn rename(client: &Client, pc: &str, raw: &str) -> Result<()> {
    let pc = id(pc).ok_or(Error::Invalid)?;
    client.call(json!({"op": "device.rename", "pc": hex::encode(pc), "name": name(raw)?})).await.map(|_| ())
}

pub async fn all(client: &Client) -> Result<Vec<Pc>> {
    let answer = client.call(json!({"op": "device.all"})).await?;
    let s = client.devices.state();
    let Some(look) = &s.look else { return Ok(Vec::new()) };
    let blocked = s.server.as_ref().map(Server::blocked).unwrap_or_default();
    Ok(look.list.as_ref().map(|l| merged(l, look.pc, &blocked, &answer)).unwrap_or_default())
}

/// A new identity instead of the old one, with only this PC. Returns when it takes effect, None: now.
pub async fn new_identity(client: &Arc<Client>, raw: &str) -> Result<Option<i64>> {
    let (d, name) = (&client.devices, name(raw)?);
    let _turn = d.turn.lock().await;
    no_reset_waits(d)?;
    let old = refresh(client).await?.ok_or_else(no_identity)?;
    let (_, server) = d.server()?;
    let (n, challenge) = (name.clone(), server.challenge);
    let prepared = d.work(move |p| {
        let old = DeviceList::parse(&old.list)?;
        pc::prepare_identity(&p.folder, Some(&old), &n, &challenge)
    });
    let (list, devices) = prepared.await?;
    let mut body = signed("identity.reset", &list);
    body["name"] = name.into();
    body["devices"] = proofs(&devices);
    let sent = client.call(body).await.map(|answer| {
        let due = due(Some(&answer));
        if due.is_none() {
            taken(client, &list);
        }
        d.learned(|s| {
            s.reset = due;
            s.recovery &= due.is_some(); // the backup was one of the old identity
        });
        due
    });
    settled(client, sent).await
}

/// Refuses the new identity that waits: the old one stays.
pub async fn refuse_identity(client: &Arc<Client>) -> Result<()> {
    let _turn = client.devices.turn.lock().await;
    let refused = cancel_reset(client).await;
    settled(client, refused).await
}

/// Any device may do that, and whoever has the present identity.
async fn cancel_reset(client: &Client) -> Result<()> {
    let d = &client.devices;
    let mut body = json!({"op": "identity.reset.cancel"});
    if !d.state().signed_in {
        let challenge = d.server()?.1.challenge;
        body["sig"] = B64.encode(d.work(move |p| pc::refuse_reset(&p.folder, &challenge)).await?).into();
    }
    client.call(body).await?;
    d.learned(|s| s.reset = None);
    Ok(())
}

// ---- the recovery key

/// A new recovery key, given to the page this one time. Nothing changes before [`confirm_recovery`].
pub fn new_recovery(client: &Client) -> Result<Recovery> {
    let d = &client.devices;
    if !d.state().look.as_ref().is_some_and(|l| l.manages) {
        return Err(Error::NotTrusted.into());
    }
    let key = RecoveryKey::create()?;
    let groups = pc::groups(&key);
    let mut asked: Vec<usize> = Vec::new();
    while asked.len() < ASKED {
        // not the first one: it is the same in every key
        let n = rand::random_range(1..groups.len());
        if !asked.contains(&n) {
            asked.push(n);
        }
    }
    asked.sort_unstable();
    *d.fresh() = Some(Fresh { key, asked: asked.clone() });
    Ok(Recovery { groups, asked })
}

/// Only while the page still shows it.
pub fn copy_recovery(client: &Client) -> Result<()> {
    let text = client.devices.fresh().as_ref().map(|f| f.key.text()).ok_or_else(|| plain("devices.error.recovery_gone"))?;
    crate::clipboard::copy_secret(text).map_err(|e| {
        log::warn!("The clipboard cannot be used: {e}");
        plain("devices.error.copy")
    })
}

pub fn drop_recovery(client: &Client) {
    *client.devices.fresh() = None;
}

/// `typed`: the groups that were asked for. Only now the backup on the server is replaced.
pub async fn confirm_recovery(client: &Client, typed: Vec<Zeroizing<String>>) -> Result<()> {
    let d = &client.devices;
    let _turn = d.turn.lock().await;
    let (_, server) = d.server()?;
    let fresh = d.fresh().take().ok_or_else(|| plain("devices.error.recovery_gone"))?;
    let groups = pc::groups(&fresh.key);
    let same = |(n, t): (&usize, &Zeroizing<String>)| groups[*n].eq_ignore_ascii_case(t.trim());
    if typed.len() != fresh.asked.len() || !fresh.asked.iter().zip(&typed).all(same) {
        *d.fresh() = Some(fresh);
        return Err(plain("devices.error.recovery_groups"));
    }
    let (fresh, sealed) = d.work(move |p| {
        let sealed = pc::seal(&p.folder, &fresh.key, &server.challenge);
        Ok((fresh, sealed))
    }).await?;
    let sent = match sealed {
        Ok((data, sig)) => client.call(json!({"op": "recovery.put", "data": B64.encode(data), "sig": B64.encode(sig)})).await.map(|_| ()),
        Err(e) => Err(e.into()),
    };
    if sent.is_err() {
        *d.fresh() = Some(fresh); // the player has written it down: it can be sent again
        return sent;
    }
    d.learned(|s| s.recovery = true);
    client.fire(Event::State);
    Ok(())
}

// ---- other players

fn known(k: pc::Known) -> Safety {
    let state = match (&k.verdict, &k.contact) {
        (Some(Verdict::Rollback), _) => "rollback",
        (_, Some(c)) if c.unaccepted => "changed",
        (_, Some(_)) => "same",
        (_, None) => "none",
    };
    let c = k.contact.as_ref();
    Safety {
        state,
        number: k.number,
        verified: c.is_some_and(|c| c.verified),
        was_verified: c.is_some_and(|c| c.was_verified),
        since: c.and_then(|c| i64::try_from(c.since).ok()).unwrap_or(0),
    }
}

/// The safety number of another player, for the identity the server shows now.
pub async fn safety(client: &Client, uuid: &str) -> Result<Safety> {
    let d = &client.devices;
    let account = id(uuid).ok_or(Error::Invalid)?;
    let answer = client.call(json!({"op": "identity.get", "uuid": uuid})).await?;
    let data = identity_data(answer.get("identity"));
    let _turn = d.turn.lock().await;
    let looked = d.work(move |p| match pc::player(&p.folder, &account, data.as_ref()) {
        Err(Error::Invalid) => Ok(None),
        r => r.map(Some),
    });
    let invalid = Safety { state: "invalid", number: None, verified: false, was_verified: false, since: 0 };
    Ok(looked.await?.map_or(invalid, known))
}

pub async fn decide(client: &Client, uuid: &str, number: String, decision: Decision) -> Result<Safety> {
    let d = &client.devices;
    let account = id(uuid).ok_or(Error::Invalid)?;
    let _turn = d.turn.lock().await;
    let done = d.work(move |p| match pc::decide(&p.folder, &account, &number, decision) {
        Err(Error::NotTrusted) => Ok(None),
        r => r.and_then(|()| pc::player(&p.folder, &account, None)).map(Some),
    });
    done.await?.map(known).ok_or_else(|| plain("devices.error.number_changed"))
}
