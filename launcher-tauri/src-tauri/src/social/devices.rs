//! "Geräte und Schlüssel": the devices of the own account, their approval, and the safety numbers of friends. The server
//! only passes things on; what counts is signed and checked in [`crate::e2ee`]. Every change is on the disk before the
//! server hears of it, and [`start`] compares both after every sign-in, so an answer that got lost or a crash at any
//! place is made good there. The chats that use these keys are in [`super::chats`].

use std::collections::HashSet;
use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use base64::{engine::general_purpose::STANDARD as B64, Engine};
use lumora_e2ee::{
    ApprovalRequest, Contact, DeviceId, DeviceKind, DeviceList, Error, IdentityData, PcId, PendingPc, PublicKey, RecoveryKey, Verdict,
};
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
/// Characters of packages in one message.
const PART: usize = 40_000;
/// How long a confirmed change waits before it looks again whether the game has ended.
const GAME_WAIT: Duration = Duration::from_secs(20);
/// The server can ask for new packages as often as it likes; each one costs time and space on the disk.
const REFILL_GAP: Duration = Duration::from_secs(60);
/// Between two questions about friends, like in the game.
const FRIENDS_GAP: Duration = Duration::from_millis(300);
/// How often refusing a new identity is repeated when the server is too busy with this account.
const REPEATS: usize = 5;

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
        if !crate::secret::encrypts() || !cfg!(feature = "cipher") {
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

/// A new identity that waits. Another one may take its place without a word: only its key says whose it is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Reset {
    /// When it takes effect.
    due: i64,
    identity: Option<PublicKey>,
}

/// What the server said on this connection.
#[derive(Clone)]
struct Server {
    challenge: [u8; 32],
    session: String,
    identity: Option<IdentityData>,
    asking: Option<Asking>,
    reset: Option<Reset>,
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
    /// A look is about to start: it also sees what comes until then.
    queued: bool,
    /// The server has no new identity waiting any more, maybe one from this PC is left on the disk.
    untidy: bool,
    refill: Refill,
    warned: Warned,
    /// PCs in the own list that neither this PC nor its player let in.
    strangers: Vec<Stranger>,
    /// Counts up when something about the keys changed: the page then asks again.
    revision: u64,
}

/// Outlives a connection, so a server gains nothing by ending it.
#[derive(Default)]
struct Refill {
    missing: usize,
    running: bool,
    last: Option<Instant>,
}

impl Refill {
    /// None: one is under way and will see to it. Otherwise how long it has to wait.
    fn wanted(&mut self, missing: usize) -> Option<Duration> {
        self.missing = missing;
        if missing == 0 || std::mem::replace(&mut self.running, true) {
            return None;
        }
        Some(self.last.map_or(Duration::ZERO, |last| REFILL_GAP.saturating_sub(last.elapsed())))
    }

    fn begins(&mut self) -> usize {
        self.running = false;
        self.last = Some(Instant::now());
        std::mem::take(&mut self.missing)
    }
}

/// Friends the player was warned about, with the text and the identity the server showed: once is enough for each.
#[derive(Default)]
struct Warned(HashSet<(String, &'static str, Option<PublicKey>)>);

impl Warned {
    /// The text, if there is something new to say. `before`: what was known until now.
    fn news(
        &mut self,
        uuid: &str,
        before: &Contact,
        shown: Option<PublicKey>,
        verdict: lumora_e2ee::Result<Option<Verdict>>,
    ) -> Option<&'static str> {
        let known = before.unaccepted && shown == Some(before.identity);
        warning(known, verdict).filter(|key| self.0.insert((uuid.to_string(), *key, shown)))
    }
}

/// A PC the player is asked about. `devices`: exactly those he answers for.
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct Stranger {
    pc: String,
    name: String,
    devices: Vec<String>,
}

fn strangers(look: &Look, before: &[Stranger]) -> Vec<Stranger> {
    let Some(list) = &look.list else { return Vec::new() };
    let of = |pc: PcId| {
        let new = list.devices.iter().filter(|d| d.pc == pc && look.strangers.contains(&d.id));
        let (devices, pc) = (new.map(|d| hex::encode(d.id)).collect::<Vec<_>>(), hex::encode(pc));
        let name = before.iter().find(|s| s.pc == pc).map(|s| s.name.clone()).unwrap_or_default();
        Stranger { pc, name, devices }
    };
    pcs(list).into_iter().map(of).filter(|s| !s.devices.is_empty()).collect()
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
    /// One was made on this PC, but another one waits now.
    reset_lost: bool,
    /// The code this PC shows to be let in.
    code: Option<Code>,
    /// This PC asked to be let in, also if it has no code to show any more.
    joining: bool,
    /// A new PC that asks to be let in.
    pending: Option<NewPc>,
    waits_for_game: bool,
    /// This PC has the private key of the identity the server shows, also when it is blocked or removed.
    own_key: bool,
    /// An old identity that is kept here is the one the server shows.
    old_key: bool,
    /// Old identities are kept here.
    old: bool,
    /// Let in with a code: the player has not said yet that he typed it.
    joined: bool,
    /// Rollback: the server shows an identity that was replaced here, not only an older list.
    replaced: bool,
    /// Back: the other identity in between was the new one made on this PC.
    own_new: bool,
    strangers: Vec<Stranger>,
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
    /// The clipboard of this system can keep it to itself.
    copy: bool,
}

fn shown<S: serde::Serializer>(groups: &[Zeroizing<String>], s: S) -> std::result::Result<S::Ok, S::Error> {
    s.collect_seq(groups.iter().map(|g| g.as_str()))
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Safety {
    /// `none` (no identity), `same`, `changed` (not accepted yet), `back` (the known one again after that), `rollback`,
    /// `invalid`, `hidden` (known, but the server shows none now)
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

pub(super) fn blob<const N: usize>(o: &Value, key: &str) -> Option<[u8; N]> {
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

fn reset(o: Option<&Value>) -> Option<Reset> {
    o.map(|o| Reset { due: num(o, "due"), identity: blob(o, "identity") }).filter(|r| r.due > 0)
}

impl Server {
    fn read(o: &Value) -> Option<Self> {
        Some(Self {
            challenge: blob(o, "challenge")?,
            session: text(o, "session").to_string(),
            identity: identity_data(o.get("identity")),
            asking: asking(o.get("pending")),
            reset: reset(o.get("reset")),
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

/// PCs with a device the server has blocked.
fn shut(list: &DeviceList, blocked: &[DeviceId]) -> Vec<PcId> {
    pcs(list).into_iter().filter(|p| list.devices.iter().any(|d| d.pc == *p && blocked.contains(&d.id))).collect()
}

impl State {
    /// The key of the new identity that was made on this PC.
    fn planned(&self) -> Option<&str> {
        self.look.as_ref()?.plan.as_ref().filter(|p| p.goal == Goal::Reset).map(|p| p.identity.as_str())
    }

    /// The new identity that waits is the one from this PC.
    fn own_reset(&self) -> bool {
        let waits = self.server.as_ref().and_then(|s| s.reset?.identity).map(hex::encode);
        waits.is_some_and(|key| self.planned() == Some(&key))
    }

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

    /// Where the chats are; None when there cannot be any.
    pub fn folder(&self) -> Option<Folder> {
        self.place.as_ref().map(|p| p.folder.clone())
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
            Some(standing) if standing != Standing::Active && s.look.as_ref().is_some_and(|l| l.waits_for_game) => "waiting",
            Some(Standing::NoIdentity) => "none",
            Some(Standing::Missing) => "missing",
            Some(Standing::Unreadable) => "unreadable",
            Some(Standing::NotHere) => "other",
            Some(Standing::Active) => "active",
            Some(Standing::Blocked) => "blocked",
            Some(Standing::Removed) => "removed",
            Some(Standing::Changed { .. }) => "changed",
            Some(Standing::Back) => "back",
            Some(Standing::Rollback) => "rollback",
            Some(Standing::Invalid) => "invalid",
        };
        let server = s.server.as_ref();
        let manages = look.is_some_and(|l| l.manages);
        // also while the server shows a wrong identity: the own key decides
        let approves = manages && matches!(standing, "active" | "changed" | "rollback");
        let asks = server.and_then(|x| x.asking.as_ref()).filter(|p| approves && p.expires > now());
        let reset = server.and_then(|x| x.reset);
        let request = s.request.as_ref().filter(|(_, expires)| s.joining() && *expires > now());
        View {
            available: self.place.is_some(),
            standing,
            error: s.error.map(why),
            manages,
            signed_in: s.signed_in,
            recovery: server.is_some_and(|x| x.recovery),
            reset: reset.map(|r| r.due),
            reset_here: s.own_reset(),
            reset_lost: reset.is_some() && s.planned().is_some() && !s.own_reset(),
            code: request.map(|(r, expires)| Code { code: r.code(), expires: *expires }),
            joining: s.joining(),
            pending: asks.map(|p| NewPc { name: p.name.clone(), expires: p.expires }),
            waits_for_game: look.is_some_and(|l| l.waits_for_game),
            own_key: look.is_some_and(|l| l.own_key),
            old_key: look.is_some_and(|l| l.old_key),
            old: look.is_some_and(|l| l.old),
            joined: look.is_some_and(|l| l.joined),
            replaced: look.is_some_and(|l| l.replaced),
            own_new: look.is_some_and(|l| l.own_new),
            strangers: if standing == "active" { s.strangers.clone() } else { Vec::new() },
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

    /// The proof for `login`. Signing in goes on without it.
    pub async fn login(&self, challenge: Option<[u8; 32]>) -> Option<String> {
        let challenge = challenge.filter(|_| self.offered())?;
        match self.work(move |p| pc::login(&p.folder, &challenge)).await {
            Ok(sig) => sig.map(|s| B64.encode(s)),
            Err(e) => {
                log::warn!("Lumora Social: devices: {}", e.error.key);
                None
            }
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
        s.untidy = true;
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
                server.reset = reset(Some(o));
                let over = server.reset.is_none();
                s.untidy |= over;
                over
            }
            _ => false,
        }
    }
}

// ---- comparing

/// Compares the disk with the server and does what follows from it. Runs after every `welcome` and whenever the server
/// says that the own devices changed.
pub fn start(client: &Arc<Client>) {
    if std::mem::replace(&mut client.devices.state().queued, true) {
        return;
    }
    let client = client.clone();
    tauri::async_runtime::spawn(async move {
        let _turn = client.devices.turn.lock().await;
        client.devices.state().queued = false;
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

/// A new identity made here that was withdrawn or refused must not count later, just because the server shows it: it would
/// be taken over as the own one. Its key stays as an old one.
async fn tidy(client: &Client) -> Result<()> {
    let d = &client.devices;
    {
        let mut s = d.state();
        if s.server.as_ref().is_none_or(|x| x.reset.is_some()) || !std::mem::take(&mut s.untidy) {
            return Ok(());
        }
    }
    let Some(planned) = d.work(|p| pc::planned_reset(&p.folder)).await? else { return Ok(()) };
    // it may have taken effect just now
    let shown = refresh(client).await.inspect_err(|_| d.state().untidy = true)?;
    let shown = shown.and_then(|data| DeviceList::parse(&data.list).ok()).map(|l| hex::encode(l.identity));
    if shown.is_some_and(|key| key != planned) {
        d.work(|p| pc::drop_plan(&p.folder)).await?;
    }
    Ok(())
}

async fn compare(client: &Arc<Client>) -> Result<()> {
    let d = &client.devices;
    if let Err(e) = tidy(client).await {
        log::warn!("Lumora Social: devices: {}", e.error.key);
    }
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
        s.strangers = strangers(&look, &s.strangers);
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
        client.chats.trusted(client.uuid()); // the own list may be another one now
        let signed_in = sign_in(client, conn, &server).await;
        name_strangers(client).await;
        signed_in?;
    }
    Ok(())
}

/// Without an answer they are shown without their names.
async fn name_strangers(client: &Client) {
    if !client.devices.state().strangers.iter().any(|s| s.name.is_empty()) {
        return;
    }
    let Ok(all) = all(client).await else { return };
    for s in &mut client.devices.state().strangers {
        if let Some(p) = all.iter().find(|p| p.pc == s.pc) {
            s.name.clone_from(&p.name);
        }
    }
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
    if client.can(rules::CHAT) {
        client.chats.connected();
    }
    check_friends(client, conn);
    // the emergency package changes every week; `keys.low` asks for the others
    publish(client, 0).await
}

async fn publish(client: &Client, n: usize) -> Result<()> {
    let (new, last) = client.devices.work(move |p| pc::packages(&p.folder, n)).await?;
    if n > 0 && new.is_empty() {
        return Ok(()); // as many as this PC keeps
    }
    let mut last = Some(B64.encode(last));
    for part in parts(&new) {
        client.call(json!({"op": "keys.publish", "packages": part, "lastResort": last.take()})).await?;
    }
    Ok(())
}

/// The server takes no message above 64 KB. At least one part, for the emergency package.
fn parts(packages: &[Vec<u8>]) -> Vec<Vec<String>> {
    let mut out = vec![Vec::new()];
    let mut size = 0;
    for p in packages.iter().map(|k| B64.encode(k)) {
        if size + p.len() > PART && size > 0 {
            out.push(Vec::new());
            size = 0;
        }
        size += p.len();
        out.last_mut().expect("never empty").push(p);
    }
    out
}

/// `keys.low`: the server has only `count` packages of this device left.
pub fn refill(client: &Arc<Client>, count: i64) {
    let missing = PACKAGES - usize::try_from(count).unwrap_or(0).min(PACKAGES);
    let Some(wait) = client.devices.state().refill.wanted(missing) else { return };
    let client = Arc::downgrade(client);
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(wait).await;
        let Some(client) = client.upgrade() else { return };
        let _turn = client.devices.turn.lock().await;
        let missing = {
            let mut s = client.devices.state();
            let missing = s.refill.begins();
            if s.signed_in { missing } else { 0 }
        };
        if missing == 0 {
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
    let data = identity_data(o.get("identity"));
    let client = client.clone();
    tauri::async_runtime::spawn(async move {
        if let Some(data) = data {
            compare_friend(&client, &uuid, data).await;
        }
        client.devices.state().revision += 1;
        client.fire(Event::State);
    });
}

/// A chat needs the newest device list of a player.
pub(super) async fn check_player(client: &Arc<Client>, uuid: &str) {
    let answer = client.call(json!({"op": "identity.get", "uuid": uuid})).await;
    let Some(data) = answer.ok().and_then(|o| identity_data(o.get("identity"))) else { return };
    let d = &client.devices;
    let Some(account) = id(uuid) else { return };
    let new = d.work(move |p| Ok(pc::player(&p.folder, &account, None)?.contact.is_none())).await;
    if !matches!(new, Ok(true)) {
        compare_friend(client, uuid, data).await;
        return;
    }
    let _turn = d.turn.lock().await;
    if d.state().look.as_ref().is_none_or(|l| l.standing != Standing::Active) {
        return;
    }
    match d.work(move |p| pc::player(&p.folder, &account, Some(&data)).map(drop)).await {
        Ok(()) => client.chats.trusted(uuid),
        Err(e) => log::warn!("Lumora Social: devices: {}", e.error.key),
    }
}

async fn compare_friend(client: &Arc<Client>, uuid: &str, data: IdentityData) {
    let d = &client.devices;
    let Some(account) = id(uuid) else { return };
    let _turn = d.turn.lock().await;
    if d.state().look.as_ref().is_none_or(|l| l.standing != Standing::Active) {
        return;
    }
    let shown = DeviceList::parse(&data.list).ok().map(|l| l.identity);
    let compared = d.work(move |p| {
        let Some(before) = pc::player(&p.folder, &account, None)?.contact else { return Ok(None) };
        Ok(Some((before, pc::player(&p.folder, &account, Some(&data)).map(|now| now.verdict))))
    });
    let Ok(Some((before, verdict))) = compared.await else { return };
    client.chats.trusted(uuid);
    let news = d.state().warned.news(uuid, &before, shown, verdict);
    if let Some(key) = news {
        let args = vec![client.friend_name(uuid).unwrap_or_else(|| uuid[..8].to_string())];
        client.fire(Event::Notice { notice: UiError { key: key.into(), args } });
    }
}

/// The text about what the server shows for a friend who is known here. `open`: this identity already waits for the
/// decision of the player.
fn warning(open: bool, verdict: lumora_e2ee::Result<Option<Verdict>>) -> Option<&'static str> {
    match verdict {
        Ok(Some(Verdict::Changed { .. })) if open => None, // he knows
        Ok(Some(Verdict::Changed { was_verified: true })) => Some("devices.friend.changed_verified"),
        Ok(Some(Verdict::Changed { .. })) => Some("devices.friend.changed"),
        Ok(Some(Verdict::Rollback)) => Some("devices.friend.rollback"),
        Err(Error::Invalid) => Some("devices.friend.invalid"),
        _ => None,
    }
}

/// After signing in: something may have changed for the friends that were compared while this PC was off.
fn check_friends(client: &Arc<Client>, conn: u64) {
    let client = client.clone();
    tauri::async_runtime::spawn(async move {
        let d = &client.devices;
        for uuid in client.friends() {
            let Some(account) = id(&uuid) else { continue };
            let known = d.work(move |p| pc::player(&p.folder, &account, None)).await.ok().and_then(|k| k.contact);
            if !known.is_some_and(|c| c.verified || c.was_verified) {
                continue;
            }
            if d.state().conn != conn {
                return;
            }
            // the server ends a connection that sends too much at once
            tokio::time::sleep(FRIENDS_GAP).await;
            let answer = client.call(json!({"op": "identity.get", "uuid": uuid})).await;
            if let Some(data) = answer.ok().and_then(|o| identity_data(o.get("identity"))) {
                compare_friend(&client, &uuid, data).await;
            }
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

/// A new identity made here waits for its time: other keys would take its place on the disk. If another one waits by now,
/// nothing is lost.
fn no_reset_waits(d: &Devices) -> Result<()> {
    if d.state().own_reset() {
        return Err(plain("devices.error.reset_waits"));
    }
    Ok(())
}

fn no_identity() -> Failure {
    plain("social.server.identity.missing")
}

/// The first identity of the account, with this PC as its first device. `replace`: the player was told that this PC already
/// knows one, which the server does not show.
pub async fn set_up(client: &Arc<Client>, raw: &str, replace: bool) -> Result<()> {
    let (d, name) = (&client.devices, name(raw)?);
    let _turn = d.turn.lock().await;
    if !replace && d.state().look.as_ref().is_some_and(|l| l.standing == Standing::Missing) {
        return Err(plain("devices.error.missing"));
    }
    let (_, server) = d.server()?;
    if server.identity.is_some() {
        return Err(plain("social.server.identity.exists"));
    }
    let (n, challenge) = (name.clone(), server.challenge);
    let (list, devices) = d.work(move |p| pc::prepare_identity(&p.folder, None, &n, &challenge, replace)).await?;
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
/// `seen`: the blocked PCs the player was shown.
pub async fn restore(client: &Arc<Client>, raw: &str, typed: Zeroizing<String>, seen: &[String]) -> Result<()> {
    let d = &client.devices;
    let key = RecoveryKey::parse(&typed).map_err(|_| plain("devices.error.recovery_typo"))?;
    drop(typed);
    let _turn = d.turn.lock().await;
    let active = d.state().look.as_ref().is_some_and(|l| l.standing == Standing::Active);
    let done = open_backup(client, raw, key, active, seen).await;
    settled(client, done).await
}

async fn open_backup(client: &Client, raw: &str, key: RecoveryKey, active: bool, seen: &[String]) -> Result<()> {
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
    admit(client, data, seen).await
}

/// This PC, registered and with the identity, signs itself into the list. `seen`: the blocked PCs the player was shown;
/// they are gone for good then.
async fn admit(client: &Client, data: IdentityData, seen: &[String]) -> Result<()> {
    let d = &client.devices;
    let of = data.clone();
    let (own, list) = d.work(move |p| pc::shown(&p.folder, &of)).await?;
    all_seen(shut(&list, &data.blocked).into_iter().filter(|p| own != Some(*p)), seen)?;
    let list = d.work(move |p| match pc::admit_itself(&p.folder, &data) {
        Err(Error::Invalid) => Ok(None),
        r => r.and_then(|l| l.ok_or(Error::NotTrusted)).map(Some),
    });
    let list = list.await?.ok_or_else(|| plain("devices.error.outdated"))?;
    send_list(client, list).await
}

fn all_seen(mut gone: impl Iterator<Item = PcId>, seen: &[String]) -> Result<()> {
    if gone.any(|p| !seen.contains(&hex::encode(p))) { Err(plain("devices.error.approve_changed")) } else { Ok(()) }
}

/// A PC that still has the identity the server shows comes back with new keys and refuses a new identity that waits: it was
/// blocked or removed ("that was not me"), its other files cannot be read, or that identity was replaced here and the
/// player wants it back. An older list of it is refused all the same.
pub async fn reclaim(client: &Arc<Client>, raw: &str, seen: &[String]) -> Result<()> {
    let name = name(raw)?;
    let _turn = client.devices.turn.lock().await;
    if !client.devices.state().look.as_ref().is_some_and(|l| l.own_key) {
        return Err(Error::NotTrusted.into());
    }
    let done = come_back(client, &name, seen).await;
    settled(client, done).await
}

async fn come_back(client: &Arc<Client>, name: &str, seen: &[String]) -> Result<()> {
    if client.devices.server()?.1.reset.is_some() {
        cancel_reset(client).await?;
        // it may have counted already, and be the one from this PC
        reconcile(client).await;
        if client.devices.state().look.as_ref().is_some_and(|l| l.standing == Standing::Active) {
            return Ok(());
        }
    }
    let data = register(client, name).await?;
    admit(client, data, seen).await
}

/// Back to an old identity that is kept here, because the server shows it and the player wants it.
pub async fn use_old(client: &Arc<Client>, raw: &str, seen: &[String]) -> Result<()> {
    let name = name(raw)?;
    let d = &client.devices;
    let _turn = d.turn.lock().await;
    if !d.state().look.as_ref().is_some_and(|l| l.old_key) {
        return Err(Error::NotTrusted.into());
    }
    let done = go_back(client, &name, seen).await;
    settled(client, done).await
}

async fn go_back(client: &Client, name: &str, seen: &[String]) -> Result<()> {
    let data = register(client, name).await?;
    let of = data.clone();
    client.devices.work(move |p| pc::use_old(&p.folder, &of)).await?;
    admit(client, data, seen).await
}

pub async fn forget_old(client: &Arc<Client>) -> Result<()> {
    let _turn = client.devices.turn.lock().await;
    client.devices.work(|p| pc::forget_old(&p.folder)).await?;
    reconcile(client).await;
    Ok(())
}

/// The player typed the code of this PC himself on the other one.
pub async fn confirm_joined(client: &Arc<Client>) -> Result<()> {
    let _turn = client.devices.turn.lock().await;
    client.devices.work(|p| pc::confirm_joined(&p.folder)).await?;
    reconcile(client).await;
    Ok(())
}

/// The player did not type the code of this PC. It stops being a device here at once and keeps every key; that the server
/// hears of it is only a courtesy, for it may be the one that let this PC in.
pub async fn not_joined(client: &Arc<Client>) -> Result<()> {
    let d = &client.devices;
    let _turn = d.turn.lock().await;
    let own = d.state().look.as_ref().filter(|l| l.joined).map(|l| l.pc).ok_or(Error::Invalid)?;
    d.work(|p| pc::not_joined(&p.folder)).await?;
    d.state().signed_in = false;
    if let Some(own) = own {
        if let Err(e) = client.call(json!({"op": "device.revoke", "pc": hex::encode(own)})).await {
            log::warn!("Lumora Social: devices: {}", e.error.key);
        }
    }
    let _ = refresh(client).await;
    reconcile(client).await;
    Ok(())
}

/// "That was me" about PCs that came into the list without this one. `devices`: those the player was shown.
pub async fn recognize(client: &Arc<Client>, devices: Vec<String>) -> Result<()> {
    let _turn = client.devices.turn.lock().await;
    client.devices.work(move |p| pc::recognize(&p.folder, &devices)).await?;
    reconcile(client).await;
    Ok(())
}

/// "That was me": the keys that manage the devices leave this PC as well.
pub async fn give_up(client: &Arc<Client>) -> Result<()> {
    let _turn = client.devices.turn.lock().await;
    if !client.devices.state().look.as_ref().is_some_and(|l| matches!(l.standing, Standing::Blocked | Standing::Removed)) {
        return Err(Error::Invalid.into());
    }
    client.devices.work(|p| pc::leave(&p.folder)).await?;
    reconcile(client).await;
    Ok(())
}

/// The blocked PCs that the next list removes for good: the player sees them before he signs that. The server says who is
/// blocked, and a sign-in to the account is enough for it. `itself`: this PC lets itself in, otherwise it approves another.
pub async fn dropped(client: &Arc<Client>, itself: bool) -> Result<Vec<Pc>> {
    let d = &client.devices;
    let _turn = d.turn.lock().await;
    if itself {
        let data = refresh(client).await?.ok_or_else(no_identity)?;
        let blocked = data.blocked.clone();
        let (own, list) = d.work(move |p| pc::shown(&p.folder, &data)).await?;
        return Ok(named(client, &list, own, &blocked).await.into_iter().filter(|p| !p.own).collect());
    }
    if d.state().look.as_ref().is_none_or(|l| l.standing != Standing::Active) {
        // maybe the server shows the right identity again
        refresh(client).await?;
        reconcile(client).await;
    }
    let (own, list) = d.work(|p| pc::present(&p.folder)).await?;
    let blocked = d.server()?.1.blocked();
    Ok(named(client, &list, Some(own), &blocked).await)
}

async fn named(client: &Client, list: &DeviceList, own: Option<PcId>, blocked: &[DeviceId]) -> Vec<Pc> {
    if shut(list, blocked).is_empty() {
        return Vec::new();
    }
    // without an answer they are shown without their names
    let answer = client.call(json!({"op": "device.all"})).await.unwrap_or_default();
    merged(list, own, blocked, &answer).into_iter().filter(|p| p.blocked).collect()
}

/// Lets the new PC in if `typed` is the code it shows. `seen`: the blocked PCs the player was shown.
pub async fn approve(client: &Arc<Client>, typed: String, seen: &[String]) -> Result<()> {
    let d = &client.devices;
    let _turn = d.turn.lock().await;
    let (_, server) = d.server()?;
    let blocked = server.blocked();
    let (own, list) = d.work(|p| pc::present(&p.folder)).await?;
    let gone = shut(&list, &blocked);
    if gone.contains(&own) {
        return Err(plain("devices.error.approve_blocked"));
    }
    all_seen(gone.into_iter(), seen)?;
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
        pc::prepare_identity(&p.folder, Some(&old), &n, &challenge, true)
    });
    let (list, devices) = prepared.await?;
    let mut body = signed("identity.reset", &list);
    body["name"] = name.into();
    body["devices"] = proofs(&devices);
    let sent = client.call(body).await.map(|answer| {
        let due = Some(num(&answer, "due")).filter(|d| *d > 0);
        if due.is_none() {
            taken(client, &list);
        }
        let identity = DeviceList::parse(&list.list).ok().map(|l| l.identity);
        d.learned(|s| {
            s.reset = due.map(|due| Reset { due, identity });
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
    // whoever only has a sign-in can keep the server busy for a moment: this must not get lost
    for left in (0..=REPEATS).rev() {
        match client.call(body.clone()).await {
            Err(e) if left > 0 && e.error.key == "social.server.rate.changes" => {
                tokio::time::sleep(Duration::from_millis(e.retry_after.clamp(250, 5000) as u64)).await;
            }
            Err(e) => return Err(e),
            Ok(_) => break,
        }
    }
    d.learned(|s| s.reset = None);
    d.state().untidy = true;
    Ok(())
}

/// Stays with the identity known here, which the server shows again after another one.
pub async fn keep_identity(client: &Arc<Client>) -> Result<()> {
    let d = &client.devices;
    let _turn = d.turn.lock().await;
    let data = refresh(client).await?.ok_or_else(no_identity)?;
    let kept = d.work(move |p| pc::keep(&p.folder, &data)).await;
    reconcile(client).await;
    kept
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
    Ok(Recovery { groups, asked, copy: crate::clipboard::KEEPS_SECRETS })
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

/// `typed`: the groups that were asked for. Only now the backup on the server is replaced. `old`: the page said that the
/// identities from before are deleted with it; otherwise they stay.
pub async fn confirm_recovery(client: &Client, typed: Vec<Zeroizing<String>>, old: bool) -> Result<()> {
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
    // the present identity is safe now: nobody needs what was before any more
    if let Err(e) = d.work(move |p| if old { pc::forget_old(&p.folder) } else { pc::forget_unreadable(&p.folder) }).await {
        log::warn!("Lumora Social: devices: {}", e.error.key);
    } else if let Some(look) = d.state().look.as_mut().filter(|_| old) {
        (look.old, look.old_key) = (false, false);
    }
    client.fire(Event::State);
    Ok(())
}

// ---- other players

/// `shown`: the server shows an identity of the player now.
fn known(k: pc::Known, shown: bool) -> Safety {
    let state = match (&k.verdict, &k.contact) {
        (_, None) => "none",
        (_, Some(_)) if !shown => "hidden",
        (Some(Verdict::Rollback), _) => "rollback",
        (Some(Verdict::Back), _) => "back",
        (_, Some(c)) if c.unaccepted => "changed",
        (_, Some(_)) => "same",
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
    let shown = data.is_some();
    let _turn = d.turn.lock().await;
    let looked = d.work(move |p| match pc::player(&p.folder, &account, data.as_ref()) {
        Err(Error::Invalid) => Ok(None),
        r => r.map(Some),
    });
    client.chats.trusted(uuid);
    let invalid = Safety { state: "invalid", number: None, verified: false, was_verified: false, since: 0 };
    Ok(looked.await?.map_or(invalid, |k| known(k, shown)))
}

pub async fn decide(client: &Client, uuid: &str, number: String, decision: Decision) -> Result<Safety> {
    let d = &client.devices;
    let account = id(uuid).ok_or(Error::Invalid)?;
    let _turn = d.turn.lock().await;
    let done = d.work(move |p| match pc::decide(&p.folder, &account, &number, decision) {
        Err(Error::NotTrusted) => Ok(None),
        r => r.and_then(|()| pc::player(&p.folder, &account, None)).map(Some),
    });
    let done = done.await;
    client.chats.trusted(uuid);
    done?.map(|k| known(k, true)).ok_or_else(|| plain("devices.error.number_changed"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::e2ee::files::Plan;

    const CASES: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/../../docs/social-e2ee/cases.json");

    /// The shared case with two PCs: its list, and the ids of both.
    fn two_pcs() -> (Value, DeviceList) {
        let cases: Value = serde_json::from_str(&std::fs::read_to_string(CASES).unwrap()).unwrap();
        let case = cases["lists"]["valid"][1].clone();
        let list = DeviceList::parse(&B64.decode(text(&case, "bytes")).unwrap()).unwrap();
        (case, list)
    }

    #[test]
    fn only_the_signed_list_says_which_pcs_there_are() {
        let (_, list) = two_pcs();
        let ids = pcs(&list);
        assert_eq!(ids.len(), 2);
        let (own, other) = (hex::encode(ids[0]), hex::encode(ids[1]));
        let answer = json!({"pcs": [
            {"pc": own, "name": "PC\u{202e} 1", "state": "active", "devices": [{"id": "x", "lastActive": 5}, {"id": "y", "lastActive": 9}]},
            {"pc": "ff".repeat(16), "name": "nobody signed this", "state": "active", "devices": []},
        ]});
        let blocked: Vec<DeviceId> = list.devices.iter().filter(|d| d.pc == ids[1]).map(|d| d.id).take(1).collect();
        let shown = merged(&list, Some(ids[0]), &blocked, &answer);
        assert_eq!(shown.iter().map(|p| (p.pc.as_str(), p.own, p.blocked, p.last_active)).collect::<Vec<_>>(), [
            (own.as_str(), true, false, 9),
            (other.as_str(), false, true, 0),
        ]);
        assert!(!shown[0].name.contains('\u{202e}') && shown[1].name.is_empty() && shown.iter().all(|p| p.since > 0));
        assert_eq!(merged(&list, None, &[], &Value::Null).len(), 2, "an answer nobody can read hides nothing");
    }

    #[test]
    fn what_the_server_sends_is_read_strictly() {
        let key = B64.encode([1u8; 32]);
        let device = |kind: &str| json!({"key": key, "kind": kind});
        let ask = |devices: Value| {
            json!({"pc": "ab".repeat(16), "name": "PC 2", "identity": key, "nonce": key, "expires": 7, "devices": devices})
        };
        let good = asking(Some(&ask(json!([device("launcher"), device("game")])))).unwrap();
        assert_eq!((good.pc, good.name.as_str(), good.expires), ([0xab; 16], "PC 2", 7));
        for bad in [json!([device("launcher")]), json!([device("launcher"), device("game"), device("game")]), json!([]), json!("x")] {
            assert!(asking(Some(&ask(bad.clone()))).is_none(), "{bad}");
        }
        assert!(asking(Some(&Value::Null)).is_none() && asking(None).is_none());
        assert!(identity_data(Some(&Value::Null)).is_none() && identity_data(None).is_none());
        let broken = identity_data(Some(&json!({"list": "%", "blocked": ["zz", "cd".repeat(16)]}))).unwrap();
        assert!(broken.list.is_empty() && broken.blocked == [[0xcd; 16]], "unreadable is not the same as none");
        assert!(Server::read(&json!({"challenge": "AAAA"})).is_none());
        let s = Server::read(&json!({"challenge": key, "session": "s1", "reset": {"due": 5}, "recovery": true})).unwrap();
        let nameless = Some(Reset { due: 5, identity: None });
        assert_eq!((s.session.as_str(), s.reset, s.recovery, s.identity.is_none()), ("s1", nameless, true, true));
        assert_eq!(reset(Some(&json!({"due": 5, "identity": key}))), Some(Reset { due: 5, identity: Some([1; 32]) }));
        assert_eq!((reset(Some(&json!({}))), reset(Some(&Value::Null))), (None, None));
    }

    #[test]
    fn a_new_identity_that_waits_is_only_the_own_one_with_the_own_key() {
        let state = |goal, identity: Option<PublicKey>| {
            let plan = Plan { goal, identity: hex::encode([1u8; 32]), name: "PC 1".into() };
            let look = Look::new(Standing::NotHere, Some(plan));
            let mut server = Server::read(&json!({"challenge": B64.encode([1u8; 32])})).unwrap();
            server.reset = Some(Reset { due: 5, identity });
            State { look: Some(look), server: Some(server), ..Default::default() }
        };
        assert!(state(Goal::Reset, Some([1; 32])).own_reset());
        for other in [state(Goal::Reset, Some([2; 32])), state(Goal::Reset, None), state(Goal::Join, Some([1; 32]))] {
            assert!(!other.own_reset());
        }
        let d = Devices::new(None);
        *d.state() = state(Goal::Reset, Some([2; 32]));
        let v = serde_json::to_value(d.view()).unwrap();
        assert_eq!((&v["reset"], &v["resetHere"], &v["resetLost"]), (&json!(5), &json!(false), &json!(true)));
        assert!(no_reset_waits(&d).is_ok(), "it can be asked for again");
        *d.state() = state(Goal::Reset, Some([1; 32]));
        assert!(no_reset_waits(&d).is_err());
    }

    #[test]
    fn packages_are_not_made_as_often_as_the_server_likes() {
        let mut r = Refill::default();
        assert_eq!(r.wanted(0), None);
        assert_eq!(r.wanted(50), Some(Duration::ZERO), "the first time at once");
        assert_eq!(r.wanted(20), None, "one is enough");
        assert_eq!(r.begins(), 20);
        let wait = r.wanted(50).unwrap();
        assert!(wait > REFILL_GAP / 2 && wait <= REFILL_GAP, "{wait:?}");
        assert_eq!((r.wanted(50), r.begins(), r.begins()), (None, 50, 0));
    }

    #[test]
    fn a_warning_about_a_friend_says_what_happened() {
        assert_eq!(warning(false, Ok(Some(Verdict::Changed { was_verified: true }))), Some("devices.friend.changed_verified"));
        assert_eq!(warning(true, Ok(Some(Verdict::Changed { was_verified: true }))), None);
        assert_eq!(warning(false, Ok(Some(Verdict::Rollback))), Some("devices.friend.rollback"));
        assert_eq!(warning(false, Err(Error::Invalid)), Some("devices.friend.invalid"));
        for quiet in [Ok(None), Ok(Some(Verdict::Same)), Ok(Some(Verdict::Back)), Err(Error::Io)] {
            assert_eq!(warning(false, quiet), None);
        }
    }

    fn friend(identity: PublicKey, unaccepted: bool) -> Contact {
        Contact { identity, generation: 1, number: 1, verified: !unaccepted, unaccepted, was_verified: unaccepted, since: 5 }
    }

    #[test]
    fn a_second_change_of_a_friend_is_told_too() {
        let mut warned = Warned::default();
        let changed = || Ok(Some(Verdict::Changed { was_verified: false }));
        let mut news = |before: &Contact, shown: u8| warned.news("steve", before, Some([shown; 32]), changed());
        assert_eq!(news(&friend([1; 32], false), 2), Some("devices.friend.changed"));
        assert_eq!(news(&friend([2; 32], true), 2), None, "he knows");
        assert_eq!(news(&friend([1; 32], false), 2), None, "told already");
        // he accepted that one, and the same day another one comes
        assert_eq!(news(&friend([2; 32], false), 3), Some("devices.friend.changed"));
        // and one more while he has not decided yet
        assert_eq!(news(&friend([3; 32], true), 4), Some("devices.friend.changed"));
    }

    #[test]
    fn a_friend_whose_keys_are_hidden_is_not_shown_as_compared() {
        let contact = friend([1; 32], false);
        let of = |verdict, shown| known(pc::Known { contact: Some(contact.clone()), verdict, number: None }, shown).state;
        assert_eq!((of(None, false), of(Some(Verdict::Same), true), of(Some(Verdict::Rollback), true)), ("hidden", "same", "rollback"));
        assert_eq!(known(pc::Known { contact: None, verdict: None, number: None }, false).state, "none");
    }

    #[test]
    fn only_the_pcs_the_player_saw_are_dropped() {
        let (_, list) = two_pcs();
        let all: Vec<DeviceId> = list.devices.iter().map(|d| d.id).collect();
        let ids = shut(&list, &all);
        assert_eq!(ids.len(), 2, "a server that calls every PC blocked");
        let seen = [hex::encode(ids[0])];
        assert_eq!(all_seen(ids.clone().into_iter(), &seen).unwrap_err().error.key, "devices.error.approve_changed");
        assert!(all_seen(ids.into_iter().take(1), &seen).is_ok());
    }

    #[test]
    fn a_pc_counts_as_blocked_with_one_device() {
        let (_, list) = two_pcs();
        let ids = pcs(&list);
        let one: Vec<DeviceId> = list.devices.iter().filter(|d| d.pc == ids[1]).map(|d| d.id).take(1).collect();
        assert_eq!(shut(&list, &one), [ids[1]]);
        assert!(shut(&list, &[[0xee; 16]]).is_empty() && shut(&list, &[]).is_empty());
    }

    #[test]
    fn without_a_place_for_keys_nothing_is_offered() {
        let d = Devices::new(None);
        assert!(!d.offered() && !d.welcome(Some(&json!({"challenge": B64.encode([1u8; 32])}))));
        assert!(!d.told("device.changed", &json!({"identity": null})));
        let v = serde_json::to_value(d.view()).unwrap();
        let expected = (&json!(false), &json!("unknown"), &Value::Null, &json!(false));
        assert_eq!((&v["available"], &v["standing"], &v["code"], &v["manages"]), expected);
    }

    #[test]
    fn large_uploads_are_split() {
        let one = |n: usize| vec![vec![0u8; n]; 5];
        assert_eq!(parts(&one(100)).iter().map(Vec::len).collect::<Vec<_>>(), [5]);
        assert_eq!(parts(&one(4096 * 3)).iter().map(Vec::len).collect::<Vec<_>>(), [2, 2, 1]);
        assert_eq!(parts(&[]).len(), 1, "the emergency package goes alone");
    }

    #[test]
    fn sessions_name_the_pc_only_when_it_is_known() {
        use crate::social::device_commands::sessions;
        let data = r#"{"sessions":[{"id":"a","kind":"launcher","since":5,"device":"00"},
            {"id":"b","kind":"game","since":6,"device":null},{"id":""}]}"#;
        let all = serde_json::to_value(sessions(Some(data), Some("b"), &Devices::new(None)).unwrap()).unwrap();
        assert_eq!(all, json!([
            {"id": "a", "kind": "launcher", "since": 5, "pc": null, "own": false},
            {"id": "b", "kind": "game", "since": 6, "pc": null, "own": true},
        ]));
        assert!(sessions(Some("{}"), None, &Devices::new(None)).is_none() && sessions(None, None, &Devices::new(None)).is_none());
    }
}
