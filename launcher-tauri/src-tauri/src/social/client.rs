//! Connection to a Lumora Social server (friends, groups, chat), ported from `dev.lumora.social.SocialClient`:
//! WebSocket → `hello` with the profile → the server hands out a random server id → [`Join`] proves the account to
//! Mojang (official session join) → `login` → `welcome` with friends, requests, groups and conversations. No token or
//! password ever reaches the Lumora server. A lost connection is re-established with backoff (2 s … 60 s), also when
//! Mojang could not be asked; a rejected login waits for [`Client::reconnect`]. What is written goes through [`chats`],
//! encrypted; messages from before encryption can only be read.

use std::collections::{BTreeSet, HashMap, HashSet};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use futures_util::future::BoxFuture;
use futures_util::stream::FuturesUnordered;
use futures_util::{SinkExt, StreamExt};
use serde::Serialize;
use serde_json::{json, Value};
use tokio::sync::{mpsc, oneshot, Notify};
use tokio_tungstenite::tungstenite::protocol::WebSocketConfig;
use tokio_tungstenite::tungstenite::{Error as WsError, Message};
use tokio_util::sync::CancellationToken;

use super::model::{
    flag, list, num, text, Account, Card, ChatMessage, Circle, Conversation, Deed, Deletion, Discover, Failure, Folder, Friend, FriendMeta, FriendRequest, FriendWorld, Group,
    GroupInvite, Limits, Notice, Privacy, Profile, ProfileInfo, StatusText, Suggestion,
};
use super::alerts::{Alert, Entry, Log, Watch};
use super::chats::{self, Chats};
use super::devices::{self, Devices};
use super::files::Files;
use super::sort::{self, MetaPatch, Place, Placing};
use super::{rules, Said};
use crate::UiError;

const WATCHDOG: Duration = Duration::from_secs(75);
/// The server passes on that somebody is typing at most this often.
const TYPING_EVERY: Duration = Duration::from_secs(3);
/// Short in the tests, which wait for it.
const CALL_TIMEOUT: Duration = Duration::from_secs(if cfg!(test) { 2 } else { 15 });
const MAX_MESSAGE: usize = 4_000_000;

/// Official Mojang session join for the server id of this login.
pub type Join = Box<dyn Fn(String) -> BoxFuture<'static, Result<(), End>> + Send + Sync>;
type Listener = Box<dyn Fn(&Client, &Event) + Send + Sync>;
type Answer = oneshot::Sender<Result<Value, Failure>>;

#[derive(Clone, Copy, Debug, PartialEq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Status {
    Connecting,
    Online,
    Offline,
    Rejected,
}

/// A change of the client state, for the web view and the notifications.
#[derive(Clone, Debug, Serialize)]
#[serde(tag = "kind", rename_all = "lowercase")]
pub enum Event {
    /// Connection, friends, requests, groups or settings changed.
    State,
    /// Messages or the read position of a conversation changed.
    Conversation { conv: String },
    /// Something in the encrypted chats changed.
    Direct,
    /// A friend is writing to this player, or a member in a group.
    Typing { uuid: String, group: Option<String> },
    /// A new message from someone else (for notifications).
    #[serde(skip)]
    Message(ChatMessage),
    /// New encrypted messages of a friend or in a group (for notifications).
    #[serde(skip)]
    Letter { uuid: String, mentioned: bool },
    /// A friend did something, or there is a new request or invitation (for notifications).
    #[serde(skip)]
    Alert(Alert),
    /// What the server said about the deletion of the own account.
    #[serde(skip)]
    Account(Said),
    /// How much of the files of a message is at the server.
    Sending { percent: u64 },
    Notice { notice: UiError },
    Error { error: Failure },
}

struct State {
    status: Status,
    status_text: Option<UiError>,
    me: Profile,
    account: Account,
    limits: Limits,
    /// Those of [`rules::CAPS`] the server has, too.
    caps: Vec<&'static str>,
    friends: HashMap<String, Friend>,
    metas: HashMap<String, FriendMeta>,
    /// By position.
    folders: Vec<Folder>,
    /// None until the server tells it.
    privacy: Option<Privacy>,
    own_status: Option<StatusText>,
    /// What the player wrote for the profile; None until the server tells it.
    profile: Option<ProfileInfo>,
    /// What the player shares and who follows whom; None until the server tells it.
    discover: Option<Discover>,
    /// The history the server keeps, newest first; None until it tells it.
    notices: Option<Vec<Notice>>,
    log: Log,
    watch: Watch,
    /// The conversation the player looks at, old or encrypted.
    looking: Option<String>,
    requests: Vec<FriendRequest>,
    request_policy: &'static str,
    presence_mode: &'static str,
    blocked: Vec<Profile>,
    groups: HashMap<String, Group>,
    circles: HashMap<String, Circle>,
    /// The oldest first.
    invites: Vec<GroupInvite>,
    /// The worlds of friends this player can join, by friend.
    worlds: HashMap<String, FriendWorld>,
    convs: HashMap<String, Conversation>,
    messages: HashMap<String, Vec<ChatMessage>>,
    complete: HashSet<String>,
    /// The request a conversation waits for.
    loading: HashMap<String, i64>,
    /// Why the first page of a conversation is missing.
    failed: HashMap<String, Failure>,
    focused: Option<String>,
    /// Conversations the player put away.
    archived: BTreeSet<String>,
    /// Whom the server was last told about typing, and when.
    typing: Option<(String, Instant)>,
}

#[derive(Serialize)]
pub struct FriendRow {
    #[serde(flatten)]
    friend: Friend,
    meta: FriendMeta,
    /// The world of the friend, if it is open for this player.
    world: Option<FriendWorld>,
}

/// Everything the Social page shows except the messages.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Snapshot {
    status: Status,
    status_text: Option<UiError>,
    server: String,
    me: Profile,
    account: Account,
    limits: Limits,
    caps: Vec<&'static str>,
    /// Online first (in game before launcher), then by name.
    friends: Vec<FriendRow>,
    folders: Vec<Folder>,
    privacy: Option<Privacy>,
    /// What the player wrote about himself; `status_text` belongs to the connection.
    own_status: Option<StatusText>,
    profile: Option<ProfileInfo>,
    discover: Option<Discover>,
    /// What happened, newest first.
    history: Vec<Entry>,
    requests: Vec<FriendRequest>,
    /// Those from before encryption, most recent activity first.
    groups: Vec<Group>,
    /// The encrypted ones as far as the server knows them; the rest is in `chats`.
    circles: HashMap<String, Circle>,
    group_invites: Vec<GroupInvite>,
    conversations: HashMap<String, Conversation>,
    /// The encrypted chats on this computer, each with its newest message.
    chats: Vec<Value>,
    archived: BTreeSet<String>,
    request_policy: &'static str,
    presence_mode: &'static str,
    blocked: Vec<Profile>,
    devices: devices::View,
}

#[derive(Serialize)]
pub struct Chat {
    messages: Vec<ChatMessage>,
    /// The first message ever is loaded.
    complete: bool,
    loaded: bool,
    /// The server refused the first page.
    error: Option<Failure>,
}

/// Why a connection ended or could not be proven.
#[derive(Clone, Debug, PartialEq)]
pub enum End {
    /// Tried again after a while.
    Lost(UiError),
    /// Only the player can change that (session, account, version).
    Rejected(UiError),
}

impl End {
    pub fn reason(self) -> UiError {
        match self {
            End::Lost(e) | End::Rejected(e) => e,
        }
    }
}

/// What the connection has to do after a message.
enum Next {
    Nothing,
    Join { server_id: String, dev: bool, challenge: Option<[u8; 32]> },
    End(End),
    Online,
}

fn error(key: &str) -> UiError {
    UiError { key: key.into(), args: Vec::new() }
}

/// The launcher's own text for a code of the server.
pub fn code_text<'a>(code: &str, args: impl IntoIterator<Item = &'a str>) -> Option<UiError> {
    let key = format!("social.server.{code}");
    crate::i18n::known(&key).then(|| UiError { key, args: args.into_iter().map(|a| rules::clean(a, 200, false)).collect() })
}

/// What the server says to the player: the launcher's own text for its code, else (older server, or a code of a newer
/// one) the plain text in `key`.
fn server_text(o: &Value, key: &str) -> Option<UiError> {
    let args = o.get("args").and_then(Value::as_array).into_iter().flatten().map(|a| a.as_str().unwrap_or(""));
    if let Some(known) = code_text(text(o, "code"), args) {
        return Some(known);
    }
    let s = rules::clean(text(o, key), 200, false);
    (!s.is_empty()).then(|| UiError { key: "error.plain".into(), args: vec![s] })
}

fn describe(e: WsError) -> UiError {
    match e {
        WsError::Tls(e) => UiError { key: "social.error.tls".into(), args: vec![e.to_string()] },
        WsError::Http(_) | WsError::Protocol(_) => error("social.error.no_server"),
        WsError::Io(e) if e.kind() == std::io::ErrorKind::ConnectionReset => error("social.error.closed"),
        WsError::Io(_) => error("social.error.unreachable"),
        WsError::Capacity(_) => error("social.error.too_large"),
        _ => error("social.error.closed"),
    }
}

pub struct Client {
    url: String,
    server: String,
    profile: Profile,
    join: Join,
    listener: Listener,
    pub(super) devices: Devices,
    pub(super) chats: Chats,
    pub(super) files: Files,
    state: Mutex<State>,
    out: Mutex<Option<mpsc::UnboundedSender<String>>>,
    calls: Mutex<HashMap<i64, Answer>>,
    rids: AtomicI64,
    retry: Notify,
    closed: CancellationToken,
}

impl Client {
    /// `keys`: where the keys of this account are; None when this computer cannot keep any.
    pub fn new(url: &str, profile: Profile, join: Join, listener: Listener, keys: Option<devices::Place>) -> Arc<Self> {
        let server = url::Url::parse(url).map_or_else(
            |_| String::new(),
            |u| {
                let host = u.host_str().unwrap_or("");
                u.port().map_or_else(|| host.to_string(), |p| format!("{host}:{p}"))
            },
        );
        let devices = Devices::new(keys);
        Arc::new(Self {
            url: url.to_string(),
            server,
            join,
            listener,
            files: Files::new(url, devices.folder()),
            devices,
            chats: Chats::default(),
            state: Mutex::new(State {
                status: Status::Offline,
                status_text: None,
                me: profile.clone(),
                account: Account::default(),
                limits: Limits::default(),
                caps: Vec::new(),
                friends: HashMap::new(),
                metas: HashMap::new(),
                folders: Vec::new(),
                privacy: None,
                own_status: None,
                profile: None,
                discover: None,
                notices: None,
                log: Log::default(),
                watch: Watch::default(),
                looking: None,
                requests: Vec::new(),
                request_policy: "everyone",
                presence_mode: "online",
                blocked: Vec::new(),
                groups: HashMap::new(),
                circles: HashMap::new(),
                invites: Vec::new(),
                worlds: HashMap::new(),
                convs: HashMap::new(),
                messages: HashMap::new(),
                complete: HashSet::new(),
                loading: HashMap::new(),
                failed: HashMap::new(),
                focused: None,
                archived: BTreeSet::new(),
                typing: None,
            }),
            profile,
            out: Mutex::new(None),
            calls: Mutex::new(HashMap::new()),
            rids: AtomicI64::new(1),
            retry: Notify::new(),
            closed: CancellationToken::new(),
        })
    }

    /// Bytes of the longest file this server and this client take.
    pub(super) fn file_max(&self) -> usize {
        self.state().limits.file_size << 20
    }

    pub fn is_for(&self, url: &str, uuid: &str) -> bool {
        self.url == url && self.profile.uuid == uuid
    }

    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub(super) fn fire(&self, e: Event) {
        // a replaced client (other account) must not talk to the page any more
        if !self.closed.is_cancelled() {
            let kept = self.remember(&e);
            (self.listener)(self, &e);
            if kept {
                (self.listener)(self, &Event::State);
            }
        }
    }

    /// Puts what happened into the history, unless the player is looking at it. True if there is a new entry.
    fn remember(&self, e: &Event) -> bool {
        let now = crate::game::stats::now_millis() as i64;
        let (alert, conv, name, notice) = match e {
            Event::Alert(a) => (a.clone(), None, None, None),
            Event::Message(m) => {
                let Some((who, group)) = self.sender(m) else { return false };
                let player = group.is_none().then(|| Profile::new(m.sender.clone(), who));
                (Alert { kind: "message", player }, Some(m.conv.clone()), group, None)
            }
            Event::Letter { uuid, mentioned } => {
                let Some(name) = self.writer(uuid, *mentioned) else { return false };
                let group = self.chats.group_name(uuid).is_some();
                let kind = if *mentioned { "mention" } else { "message" };
                let conv = if group { format!("g:{uuid}") } else { rules::dm(self.uuid(), uuid) };
                let player = (!group).then(|| Profile::new(uuid.clone(), name.clone()));
                (Alert { kind, player }, Some(conv), group.then_some(name), None)
            }
            Event::Notice { notice } if about_group(notice) => (Alert { kind: "group", player: None }, None, None, Some(notice.clone())),
            _ => return false,
        };
        let mut s = self.state();
        // the server has these in its part of the history
        let kept = s.notices.as_ref().is_some_and(|l| l.iter().any(|n| n.kind == alert.kind));
        if kept || conv.is_some() && conv == s.looking {
            return false;
        }
        s.log.add(&alert, conv, name, notice, now);
        true
    }

    /// The conversation on the screen while the window is in front, None for none.
    pub fn look_at(&self, conv: Option<String>) {
        let changed = {
            let mut s = self.state();
            s.looking = conv;
            let State { looking, log, .. } = &mut *s;
            looking.as_deref().is_some_and(|c| log.seen(c))
        };
        if changed {
            self.fire(Event::State);
        }
    }

    /// Marks entries of the history as read or deletes them; `ids` None: all.
    pub async fn mark(&self, ids: Option<Vec<i64>>, delete: bool) -> Result<(), Failure> {
        let theirs: Vec<i64> = {
            let mut s = self.state();
            if delete {
                s.log.delete(ids.as_deref());
            } else {
                s.log.read(ids.as_deref());
            }
            let all = s.notices.iter().flatten().filter(|n| delete || !n.read);
            all.map(|n| n.id).filter(|id| ids.as_ref().is_none_or(|l| l.contains(id))).take(rules::NOTICES_MAX).collect()
        };
        self.fire(Event::State);
        if theirs.is_empty() {
            return Ok(());
        }
        let op = if delete { "notify.delete" } else { "notify.read" };
        let body = if ids.is_none() { json!({"op": op, "all": true}) } else { json!({"op": op, "ids": theirs}) };
        self.call(body).await.map(drop)
    }

    fn conversation_changed(&self, conv: &str) {
        self.fire(Event::Conversation { conv: conv.to_string() });
    }

    // ---- connection

    /// Connects now: after a rejected login (e.g. signed in again) or to skip the waiting time.
    pub fn reconnect(&self) {
        self.retry.notify_waiters();
    }

    pub fn close(&self) {
        self.closed.cancel();
    }

    pub fn status(&self) -> Status {
        self.state().status
    }

    fn set_status(&self, status: Status, reason: Option<UiError>) {
        {
            let mut s = self.state();
            if s.status == status && s.status_text == reason {
                return;
            }
            s.status = status;
            s.status_text = reason;
        }
        self.fire(Event::State);
    }

    /// Keeps the connection until [`Client::close`].
    pub async fn run(self: Arc<Self>) {
        chats::start(&self);
        tokio::select! {
            _ = self.closed.cancelled() => {}
            _ = self.keep_connected() => {}
        }
        *self.out.lock().unwrap_or_else(|e| e.into_inner()) = None;
        self.devices.disconnected();
        self.chats.close();
        self.fail_calls();
    }

    async fn keep_connected(self: &Arc<Self>) {
        let mut backoff = 2000;
        loop {
            self.set_status(Status::Connecting, None);
            let end = tokio::select! {
                _ = self.retry.notified() => None,
                e = self.connection() => Some(e),
            };
            *self.out.lock().unwrap_or_else(|e| e.into_inner()) = None;
            self.devices.disconnected();
            self.chats.disconnected();
            self.fail_calls();
            match end {
                None => continue,
                Some(End::Rejected(reason)) => {
                    log::warn!("Lumora Social: sign-in rejected ({})", reason.key);
                    // registered before the status is visible, so a quick "Neu verbinden" is not lost
                    let retry = self.retry.notified();
                    tokio::pin!(retry);
                    retry.as_mut().enable();
                    self.set_status(Status::Rejected, Some(reason));
                    retry.await;
                    backoff = 2000;
                }
                Some(End::Lost(reason)) => {
                    if self.status() == Status::Online {
                        backoff = 2000;
                    }
                    let retry = self.retry.notified();
                    tokio::pin!(retry);
                    retry.as_mut().enable();
                    self.set_status(Status::Offline, Some(reason));
                    let wait = Duration::from_millis(backoff + rand::random_range(0..1000));
                    tokio::select! {
                        _ = retry => backoff = 2000,
                        _ = tokio::time::sleep(wait) => backoff = (backoff * 2).min(60_000),
                    }
                }
            }
        }
    }

    /// One connection from the handshake until it ends.
    async fn connection(self: &Arc<Self>) -> End {
        let config = WebSocketConfig::default().max_message_size(Some(MAX_MESSAGE)).max_frame_size(Some(MAX_MESSAGE));
        let connect = tokio_tungstenite::connect_async_with_config(self.url.as_str(), Some(config), true);
        let ws = match tokio::time::timeout(Duration::from_secs(20), connect).await {
            Ok(Ok((ws, _))) => ws,
            Ok(Err(e)) => {
                log::info!("Lumora Social: connection failed: {e}");
                return End::Lost(describe(e));
            }
            Err(_) => return End::Lost(error("social.error.unreachable")),
        };
        let (mut sink, mut stream) = ws.split();
        let (tx, mut rx) = mpsc::unbounded_channel::<String>();
        *self.out.lock().unwrap_or_else(|e| e.into_inner()) = Some(tx);
        self.send(json!({"op": "hello", "v": rules::PROTOCOL, "profile": self.profile, "client": "launcher", "version": crate::VERSION, "caps": self.caps()}));
        let mut joins = FuturesUnordered::new();
        let mut seen = Instant::now();
        let mut tick = tokio::time::interval(Duration::from_secs(5));
        loop {
            tokio::select! {
                Some(out) = rx.recv() => {
                    if let Err(e) = sink.send(Message::text(out)).await {
                        return End::Lost(describe(e));
                    }
                }
                Some(joined) = joins.next(), if !joins.is_empty() => match joined {
                    Ok(proof) => {
                        let mut login = json!({"op": "login"});
                        if let Some(proof) = proof {
                            login["e2eeSig"] = Value::String(proof);
                        }
                        self.send(login);
                    }
                    Err(end) => return end,
                },
                message = stream.next() => {
                    seen = Instant::now();
                    match message {
                        Some(Ok(Message::Text(t))) => match self.handle(t.as_str()) {
                            Next::Nothing => {}
                            Next::Join { server_id, dev, challenge } => {
                                let join = (!dev).then(|| (self.join)(server_id));
                                joins.push(async move {
                                    if let Some(join) = join {
                                        join.await?;
                                    }
                                    Ok::<Option<String>, End>(self.devices.login(challenge).await)
                                });
                            }
                            Next::End(end) => return end,
                            Next::Online => log::info!("Lumora Social: online"),
                        },
                        Some(Ok(Message::Close(f))) => {
                            let reason = f.map(|f| rules::clean(f.reason.as_str(), 200, false)).filter(|r| !r.is_empty());
                            return End::Lost(reason.map_or_else(|| error("social.error.closed"), |r| UiError { key: "error.plain".into(), args: vec![r] }));
                        }
                        Some(Ok(_)) => {}
                        Some(Err(e)) => return End::Lost(describe(e)),
                        None => return End::Lost(error("social.error.closed")),
                    }
                }
                _ = tick.tick() => {
                    if seen.elapsed() > WATCHDOG {
                        return End::Lost(error("social.error.no_answer"));
                    }
                }
            }
        }
    }

    /// What this client says it understands.
    fn caps(&self) -> Vec<&'static str> {
        rules::CAPS.iter().filter(|c| !matches!(**c, rules::KEYS | rules::CHAT | rules::GROUPS | rules::FILES) || self.devices.offered()).copied().collect()
    }

    /// False without a connection.
    pub(super) fn send(&self, body: Value) -> bool {
        self.out.lock().unwrap_or_else(|e| e.into_inner()).as_ref().is_some_and(|tx| tx.send(body.to_string()).is_ok())
    }

    fn calls(&self) -> MutexGuard<'_, HashMap<i64, Answer>> {
        self.calls.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Whoever waits for an answer learns that the connection is gone.
    fn fail_calls(&self) {
        self.calls().clear();
    }

    pub(super) fn next_rid(&self) -> i64 {
        self.rids.fetch_add(1, Ordering::Relaxed)
    }

    /// Sends a request right away; the answer comes through [`Client::answer`].
    pub(super) fn request(&self, rid: i64, mut body: Value) -> oneshot::Receiver<Result<Value, Failure>> {
        body["rid"] = rid.into();
        let (tx, rx) = oneshot::channel();
        self.calls().insert(rid, tx);
        if !self.send(body) {
            self.calls().remove(&rid);
        }
        rx
    }

    pub(super) async fn answer(&self, rid: i64, rx: oneshot::Receiver<Result<Value, Failure>>) -> Result<Value, Failure> {
        match tokio::time::timeout(CALL_TIMEOUT, rx).await {
            Ok(Ok(r)) => r,
            Ok(Err(_)) => Err(error("social.error.disconnected").into()),
            Err(_) => {
                self.calls().remove(&rid);
                Err(error("social.error.no_answer").into())
            }
        }
    }

    /// Sends a request and waits for the server's answer.
    pub async fn call(&self, body: Value) -> Result<Value, Failure> {
        if self.status() != Status::Online {
            return Err(error("social.error.not_connected").into());
        }
        let rid = self.next_rid();
        let rx = self.request(rid, body);
        self.answer(rid, rx).await
    }

    // ---- incoming

    fn handle(self: &Arc<Self>, raw: &str) -> Next {
        let Ok(o) = serde_json::from_str::<Value>(raw) else { return Next::Nothing };
        match text(&o, "op") {
            "challenge" => {
                let id = text(&o, "serverId");
                if !rules::server_id(id) {
                    log::warn!("Lumora Social: the server asked for an unsafe sign-in");
                    return Next::End(End::Lost(error("social.error.bad_challenge")));
                }
                return Next::Join { server_id: id.to_string(), dev: flag(&o, "dev"), challenge: devices::blob(&o, "e2ee") };
            }
            "welcome" => {
                self.welcome(&o);
                return Next::Online;
            }
            "rejected" => {
                if text(&o, "code") == "account.deleted" {
                    self.fire(Event::Account(Said::Deleted));
                }
                let e = server_text(&o, "reason").unwrap_or_else(|| error("social.error.rejected"));
                return Next::End(if flag(&o, "retry") { End::Lost(e) } else { End::Rejected(e) });
            }
            // the own rank changed
            "self" => {
                if let Some(me) = o.get("self").and_then(Profile::read) {
                    self.state().me = me;
                    self.fire(Event::State);
                }
            }
            // a deletion that was asked for, a mute; comes after `welcome` and with every change
            "account" => {
                let account = Account::read(&o);
                self.state().account = account;
                self.fire(Event::Account(account.deletion.map_or(Said::Stays, Said::Due)));
                self.fire(Event::State);
            }
            "friend.meta" => {
                self.state().sorted(&o);
                self.fire(Event::State);
            }
            "privacy" => {
                self.state().privacy = Some(Privacy::read(&o));
                self.fire(Event::State);
            }
            "profile" => {
                self.state().profile = o.get("profile").map(ProfileInfo::read);
                self.fire(Event::State);
            }
            "discover" => {
                self.state().discover = Some(Discover::read(&o));
                self.fire(Event::State);
            }
            "notices" => {
                let list = list(&o, "list", Notice::read);
                let before = self.state().notices.replace(list.clone());
                self.fire(Event::State);
                // the first list after the login is only what there is
                if let Some(newest) = before.map(|l| l.first().map_or(0, |n| n.id)) {
                    for n in list.into_iter().take_while(|n| n.id > newest).filter(|n| !n.read) {
                        self.fire(Event::Alert(Alert { kind: n.kind, player: Some(n.player) }));
                    }
                }
            }
            "friends" => {
                let alerts = {
                    let mut s = self.state();
                    s.friends = by_uuid(list(&o, "friends", Friend::read));
                    s.watched(true)
                };
                self.fire(Event::State);
                alerts.into_iter().for_each(|a| self.fire(Event::Alert(a)));
            }
            "requests" => {
                self.state().requests = list(&o, "requests", FriendRequest::read);
                self.fire(Event::State);
            }
            "presence" => {
                let alerts = rules::uuid(text(&o, "uuid")).and_then(|u| {
                    let mut s = self.state();
                    let State { friends, watch, .. } = &mut *s;
                    let f = friends.get_mut(&u)?;
                    f.update(&o);
                    Some(watch.one(f, true, crate::game::stats::now_millis() as i64))
                });
                if let Some(alerts) = alerts {
                    self.fire(Event::State);
                    alerts.into_iter().for_each(|a| self.fire(Event::Alert(a)));
                }
            }
            "worlds" => {
                let world = |w: &Value| Some((rules::uuid(text(w, "uuid"))?, FriendWorld::read(w.get("world")?)?));
                self.state().worlds = list(&o, "worlds", world).into_iter().collect();
                self.fire(Event::State);
            }
            "world" => {
                if let Some(uuid) = rules::uuid(text(&o, "uuid")) {
                    let mut s = self.state();
                    match o.get("world").and_then(FriendWorld::read) {
                        Some(w) => s.worlds.insert(uuid, w),
                        None => s.worlds.remove(&uuid),
                    };
                    drop(s);
                    self.fire(Event::State);
                }
            }
            "world.invited" => {
                let host = rules::uuid(text(&o, "uuid")).and_then(|u| self.state().friends.get(&u).map(|f| f.profile.clone()));
                if let Some(host) = host {
                    self.fire(Event::Alert(Alert { kind: "world_invite", player: Some(host) }));
                }
            }
            "group" if o["group"]["encrypted"] == true => {
                if let Some(c) = o.get("group").and_then(Circle::read) {
                    self.state().circles.insert(c.id.clone(), c);
                    self.fire(Event::State);
                    self.chats.pushed(o);
                }
            }
            "group" => {
                if let Some(g) = o.get("group").and_then(Group::read) {
                    self.state().groups.insert(g.id.clone(), g);
                    self.fire(Event::State);
                }
            }
            "group.invite" => {
                if let Some(invite) = o.get("invite").and_then(GroupInvite::read) {
                    let mut s = self.state();
                    s.invites.retain(|i| i.id != invite.id);
                    s.invites.push(invite);
                    drop(s);
                    self.fire(Event::State);
                }
            }
            "group.invite.gone" => {
                self.state().invites.retain(|i| i.id != text(&o, "id"));
                self.fire(Event::State);
            }
            "group.removed" => {
                let id = text(&o, "id");
                let circle = self.state().circles.remove(id);
                if let Some(circle) = circle {
                    let own = circle.owner.as_deref() == Some(self.uuid());
                    let notice = match text(&o, "why") {
                        "kicked" => Some("chat.group.kicked"),
                        "deleted" if !own => Some("chat.group.deleted"),
                        _ => None,
                    };
                    if let Some((key, name)) = notice.zip(self.chats.group_name(id)) {
                        self.fire(Event::Notice { notice: UiError { key: key.into(), args: vec![name] } });
                    }
                    self.fire(Event::State);
                    self.chats.pushed(o);
                    return Next::Nothing;
                }
                let conv = format!("g:{id}");
                {
                    let mut s = self.state();
                    s.groups.remove(id);
                    s.convs.remove(&conv);
                    s.messages.remove(&conv);
                    s.complete.remove(&conv);
                    s.failed.remove(&conv);
                }
                self.fire(Event::State);
            }
            "conv" => {
                if let Some(c) = o.get("info").and_then(Conversation::read) {
                    let conv = c.conv.clone();
                    self.state().convs.insert(conv.clone(), c);
                    self.conversation_changed(&conv);
                }
            }
            "settings" => {
                self.state().apply_settings(&o);
                self.fire(Event::State);
            }
            "msg" => self.message(&o),
            "msg.update" => {
                if let Some(m) = o.get("message").and_then(ChatMessage::read) {
                    let conv = m.conv.clone();
                    if let Some(old) = self.state().messages.get_mut(&conv).and_then(|l| l.iter_mut().find(|x| x.id == m.id)) {
                        *old = m;
                    }
                    self.conversation_changed(&conv);
                }
            }
            "history" => self.history(&o),
            "notice" => {
                if let Some(notice) = server_text(&o, "text") {
                    self.fire(Event::Notice { notice });
                }
            }
            op @ ("ok" | "error") => {
                let call = self.calls().remove(&num(&o, "rid"));
                let failed = (op == "error").then(|| {
                    Failure::new(server_text(&o, "message").unwrap_or_else(|| error("common.failed")), num(&o, "retryAfter"))
                        .coded(text(&o, "code"))
                });
                match (call, failed) {
                    (Some(tx), Some(e)) => drop(tx.send(Err(e))),
                    (Some(tx), None) => drop(tx.send(Ok(o))),
                    (None, Some(error)) => self.fire(Event::Error { error }),
                    (None, None) => {}
                }
            }
            op @ ("device.changed" | "device.pending" | "identity.reset") => {
                if self.devices.told(op, &o) {
                    devices::start(self);
                } else {
                    self.fire(Event::State);
                }
            }
            "mls.entry" | "mls.changed" | "mls.tidy" => self.chats.pushed(o),
            "typing" => {
                let Some(uuid) = rules::uuid(text(&o, "uuid")) else { return Next::Nothing };
                let group = rules::uuid(text(&o, "chat"));
                let known = {
                    let s = self.state();
                    match &group {
                        Some(id) => s.circles.get(id).is_some_and(|c| c.members.iter().any(|m| m.profile.uuid == uuid)),
                        None => s.friends.contains_key(&uuid),
                    }
                };
                if known {
                    self.fire(Event::Typing { uuid, group });
                }
            }
            "conv.archived" => {
                let conv = text(&o, "conv").to_string();
                {
                    let mut s = self.state();
                    if flag(&o, "on") {
                        s.archived.insert(conv);
                    } else {
                        s.archived.remove(&conv);
                    }
                }
                self.fire(Event::State);
            }
            "keys.low" => devices::refill(self, num(&o, "count")),
            "identity.changed" => devices::friend_changed(self, &o),
            // cosmetics, emotes and parties belong to the game; unknown messages come from a newer server
            _ => {}
        }
        Next::Nothing
    }

    fn welcome(self: &Arc<Self>, o: &Value) {
        let focus = {
            let mut s = self.state();
            if let Some(me) = o.get("self").and_then(Profile::read) {
                s.me = me;
            }
            let theirs = o.get("caps").and_then(Value::as_array);
            s.caps = self.caps().into_iter().filter(|c| theirs.is_some_and(|t| t.iter().any(|x| x == *c))).collect();
            // these follow with their own messages, until then the last word counts; an older server says nothing about them
            if !s.can("account") {
                s.account = Account::default();
            }
            if !s.can(rules::FRIEND_META) {
                s.metas.clear();
                s.folders.clear();
            }
            if !s.can(rules::PRIVACY) {
                s.privacy = None;
            }
            s.worlds.clear();
            s.own_status = None;
            s.profile = None;
            s.discover = None;
            s.notices = None;
            s.limits = Limits::read(o.get("limits"));
            s.friends = by_uuid(list(o, "friends", Friend::read));
            s.watched(false);
            s.requests = list(o, "requests", FriendRequest::read);
            s.apply_settings(o);
            s.groups = list(o, "groups", Group::read).into_iter().map(|g| (g.id.clone(), g)).collect();
            s.circles = list(o, "encryptedGroups", Circle::read).into_iter().map(|c| (c.id.clone(), c)).collect();
            s.invites = list(o, "groupInvites", GroupInvite::read);
            s.convs = list(o, "conversations", Conversation::read).into_iter().map(|c| (c.conv.clone(), c)).collect();
            s.archived = list(o, "archived", |c| c.as_str().map(str::to_string)).into_iter().collect();
            s.typing = None;
            // history may have changed while offline: reloaded when a conversation is shown
            s.messages.clear();
            s.complete.clear();
            s.loading.clear();
            s.failed.clear();
            s.status = Status::Online;
            s.status_text = None;
            s.focused.clone()
        };
        self.send(json!({"op": "presence", "presence": {"state": "LAUNCHER", "detail": "", "version": ""}}));
        if self.devices.welcome(o.get("e2ee")) {
            devices::start(self);
        }
        self.fire(Event::State);
        if let Some(conv) = focus {
            self.load_history(&conv);
        }
    }

    fn message(&self, o: &Value) {
        let Some(m) = o.get("message").and_then(ChatMessage::read) else { return };
        let (own, focused) = {
            let mut s = self.state();
            if let Some(l) = s.messages.get_mut(&m.conv) {
                insert(l, m.clone());
            }
            (m.sender == s.me.uuid, s.focused.as_deref() == Some(m.conv.as_str()))
        };
        self.conversation_changed(&m.conv);
        if !own {
            if focused {
                self.mark_read(&m.conv);
            }
            self.fire(Event::Message(m));
        }
    }

    fn history(&self, o: &Value) {
        let conv = text(o, "conv").to_string();
        let (rid, focused) = {
            let mut s = self.state();
            let rid = s.loading.remove(&conv);
            s.failed.remove(&conv);
            let l = s.messages.entry(conv.clone()).or_default();
            for m in list(o, "messages", ChatMessage::read) {
                if m.conv == conv {
                    insert(l, m);
                }
            }
            if flag(o, "complete") {
                s.complete.insert(conv.clone());
            }
            (rid, s.focused.as_deref() == Some(conv.as_str()))
        };
        // an older server sends no `ok` after it: nobody waits any longer
        if let Some(rid) = rid {
            self.calls().remove(&rid);
        }
        self.conversation_changed(&conv);
        if focused {
            self.mark_read(&conv);
        }
    }

    // ---- outgoing

    /// Asks for the page before the oldest loaded message (the newest page when nothing is loaded).
    pub fn load_history(self: &Arc<Self>, conv: &str) {
        let rid = self.next_rid();
        let before = {
            let mut s = self.state();
            if s.status != Status::Online || s.complete.contains(conv) || s.loading.contains_key(conv) {
                return;
            }
            s.loading.insert(conv.to_string(), rid);
            s.failed.remove(conv);
            s.messages.get(conv).and_then(|l| l.first()).map_or(0, |m| m.id)
        };
        let rx = self.request(rid, json!({"op": "msg.history", "conv": conv, "before": before, "limit": rules::HISTORY_PAGE}));
        let (client, conv) = (self.clone(), conv.to_string());
        tauri::async_runtime::spawn(async move {
            // no answer or no connection any more only ends the waiting; what the server says is shown
            let refused = match tokio::time::timeout(CALL_TIMEOUT, rx).await {
                Ok(Ok(Err(e))) => Some(e),
                _ => None,
            };
            client.calls().remove(&rid);
            client.history_ended(&conv, rid, refused);
        });
    }

    /// The request for a page is over; one that was answered with the page is no longer known here.
    fn history_ended(&self, conv: &str, rid: i64, refused: Option<Failure>) {
        let error = {
            let mut s = self.state();
            if s.loading.get(conv) != Some(&rid) {
                return;
            }
            s.loading.remove(conv);
            let Some(e) = refused else { return };
            if s.messages.contains_key(conv) {
                Some(e)
            } else {
                s.failed.insert(conv.to_string(), e);
                None
            }
        };
        match error {
            // the chat is there, only older messages are missing
            Some(error) => self.fire(Event::Error { error }),
            None => self.conversation_changed(conv),
        }
    }

    /// The conversation on screen; its new messages are marked read right away. None when none is shown.
    pub fn focus(self: &Arc<Self>, conv: Option<String>) {
        let load = {
            let mut s = self.state();
            s.focused = conv.clone();
            conv.as_ref().is_some_and(|c| !s.messages.contains_key(c))
        };
        if let Some(conv) = conv {
            if load {
                self.load_history(&conv);
            }
            self.mark_read(&conv);
        }
    }

    fn mark_read(&self, conv: &str) {
        {
            let mut guard = self.state();
            let s = &mut *guard;
            let online = s.status == Status::Online;
            let Some(c) = s.convs.get_mut(conv) else { return };
            let newest = s.messages.get(conv).and_then(|l| l.last()).or(c.last.as_ref()).map_or(0, |m| m.id);
            if !online || (newest <= c.last_read && c.unread == 0) {
                return;
            }
            c.unread = 0;
            c.last_read = c.last_read.max(newest);
            drop(guard);
            self.send(json!({"op": "msg.read", "conv": conv, "id": newest}));
        }
        self.conversation_changed(conv);
    }

    /// Whether a friend may see that this player is there; as long as the server has not told the settings, it is a no. Then
    /// nobody learns either what he read or that he is typing.
    pub fn shows_online(&self, uuid: &str) -> bool {
        self.state().shows_online(uuid)
    }

    /// The player changed the text for `uuid`, a friend or a group; may be called with every key.
    pub fn typing(&self, uuid: &str) {
        let key = {
            let mut s = self.state();
            let told = s.typing.as_ref().is_some_and(|(who, at)| who == uuid && at.elapsed() < TYPING_EVERY);
            let group = s.circles.contains_key(uuid);
            // to a group the server passes it on only if the player is not invisible
            if s.status != Status::Online || !s.can(rules::CHAT) || told || !(group || s.shows_online(uuid)) {
                return;
            }
            s.typing = Some((uuid.to_string(), Instant::now()));
            if group { "chat" } else { "uuid" }
        };
        self.send(json!({"op": "typing", key: uuid}));
    }

    /// The encrypted groups the player is in; None if the server knows none.
    pub fn circles(&self) -> Option<Vec<String>> {
        let s = self.state();
        s.can(rules::GROUPS).then(|| s.circles.keys().cloned().collect())
    }

    /// The server can do this, too.
    pub fn can(&self, cap: &str) -> bool {
        self.state().can(cap)
    }

    // ---- order of the friends

    /// Changes how a friend is sorted: visible at once, taken back when the server refuses.
    pub async fn sort_friend(&self, uuid: &str, mut patch: MetaPatch, to: Option<Place>) -> Result<(), Failure> {
        patch.color = patch.color.map(|c| rules::mark_color(c.into()));
        let renumber = {
            let s = self.state();
            if !s.friends.contains_key(uuid) {
                return Err(error("social.sort.gone").into());
            }
            if let Some(f) = &mut patch.folders {
                f.retain(|id| s.folders.iter().any(|x| x.id == *id));
            }
            let position = |u: &str| s.metas.get(u).map_or(0, |m| m.position);
            match to.and_then(|to| sort::place(&sort::order(&s.friends, &s.metas), position, uuid, &to)) {
                Some(Placing::Position(p)) => {
                    patch.position = Some(p);
                    None
                }
                Some(Placing::Renumber(order)) => Some(order),
                None => None,
            }
        };
        if let Some(order) = renumber {
            let positions = order.iter().zip(1..).map(|(u, n)| (u.clone(), json!({"position": n * rules::POSITION_STEP}))).collect();
            self.set_metas(json!({"op": "friend.order", "uuids": order}), positions).await?;
        }
        if patch != MetaPatch::default() {
            let change = serde_json::to_value(&patch).map_err(|_| error("common.failed"))?;
            let mut body = change.clone();
            body["op"] = "friend.meta".into();
            body["uuid"] = uuid.into();
            self.set_metas(body, vec![(uuid.to_string(), change)]).await?;
        }
        Ok(())
    }

    async fn set_metas(&self, body: Value, changes: Vec<(String, Value)>) -> Result<(), Failure> {
        let undo: Vec<(String, Option<FriendMeta>, FriendMeta)> = {
            let mut s = self.state();
            let undo = changes.into_iter().map(|(uuid, change)| {
                let old = s.metas.get(&uuid).cloned();
                let new = old.clone().unwrap_or_default().with(&change);
                s.metas.insert(uuid.clone(), new.clone());
                (uuid, old, new)
            });
            undo.collect()
        };
        self.fire(Event::State);
        let answer = self.call(body).await;
        if answer.is_err() {
            let mut s = self.state();
            for (uuid, old, new) in undo {
                // unless the server said something else about this friend meanwhile
                if s.metas.get(&uuid) == Some(&new) {
                    match old {
                        Some(m) => s.metas.insert(uuid, m),
                        None => s.metas.remove(&uuid),
                    };
                }
            }
            drop(s);
            self.fire(Event::State);
        }
        answer.map(|_| ())
    }

    /// Creates a folder (at the end) or changes how it looks. Returns its id.
    pub async fn save_folder(&self, id: Option<u32>, icon: &str, color: u32) -> Result<u32, Failure> {
        let position = {
            let s = self.state();
            match id {
                Some(id) => s.folders.iter().find(|f| f.id == id).ok_or_else(|| error("social.folder.gone"))?.position,
                None => s.folders.last().map_or(0, |f| f.position + rules::POSITION_STEP),
            }
        };
        let (color, icon) = (rules::mark_color(color.into()), rules::icon(icon));
        let mut body = json!({"op": "friend.folder.save", "position": position, "color": color, "icon": icon});
        if let Some(id) = id {
            body["id"] = id.into();
        }
        let answer = self.call(body).await?;
        let id = id.or_else(|| rules::folder_id(num(&answer, "id"))).ok_or_else(|| error("common.failed"))?;
        // a friend can go into it at once, whenever the server's own word about it arrives
        self.state().put_folder(Folder { id, position: rules::position(position), color, icon });
        self.fire(Event::State);
        Ok(id)
    }

    pub async fn delete_folder(&self, id: u32) -> Result<(), Failure> {
        self.call(json!({"op": "friend.folder.delete", "id": id})).await.map(|_| ())
    }

    pub async fn move_folder(&self, id: u32, up: bool) -> Result<(), Failure> {
        let (old, changed) = {
            let mut s = self.state();
            let old = s.folders.clone();
            let changed = sort::move_folder(&old, id, up);
            for c in &changed {
                s.put_folder(c.clone());
            }
            (old, changed)
        };
        self.fire(Event::State);
        for f in &changed {
            let body = json!({"op": "friend.folder.save", "id": f.id, "position": f.position, "color": f.color, "icon": f.icon});
            if let Err(e) = self.call(body).await {
                {
                    let mut s = self.state();
                    for was in changed.iter().skip_while(|c| c.id != f.id) {
                        let mine = s.folders.contains(was);
                        if let Some(o) = old.iter().find(|o| o.id == was.id).filter(|_| mine) {
                            s.put_folder(o.clone());
                        }
                    }
                }
                self.fire(Event::State);
                return Err(e);
            }
        }
        Ok(())
    }

    /// What the server tells this player about another one.
    pub async fn card(&self, uuid: &str) -> Result<Card, Failure> {
        let answer = self.call(json!({"op": "player.card", "uuid": uuid})).await?;
        Ok(Card::read(uuid.to_string(), &answer["card"]))
    }

    /// The player with this full name, UUID or link to a profile, None also if the player does not want to be found.
    pub async fn find(&self, asked: &str) -> Result<Option<Profile>, Failure> {
        let answer = self.call(json!({"op": "player.find", "q": asked})).await?;
        Ok(answer.get("player").and_then(Profile::read))
    }

    /// Players who want to be discovered.
    pub async fn suggestions(&self) -> Result<Vec<Suggestion>, Failure> {
        let mut players = list(&self.call(json!({"op": "discover.list"})).await?, "players", Suggestion::read);
        players.truncate(rules::SUGGESTIONS_MAX);
        Ok(players)
    }

    /// Activities of friends, followed players and the own account, newest first, and whether there are older ones.
    pub async fn activities(&self, before: i64) -> Result<(Vec<Deed>, bool), Failure> {
        let answer = self.call(json!({"op": "feed.list", "before": before.max(0)})).await?;
        let mut deeds = list(&answer, "list", Deed::read);
        deeds.truncate(rules::ACTIVITY_PAGE);
        Ok((deeds, flag(&answer, "more")))
    }

    // ---- state

    pub fn uuid(&self) -> &str {
        &self.profile.uuid
    }

    pub fn friend_name(&self, uuid: &str) -> Option<String> {
        self.state().friends.get(uuid).map(|f| f.profile.name.clone())
    }

    pub fn friends(&self) -> Vec<String> {
        self.state().friends.keys().cloned().collect()
    }

    /// The own name as the page shows it.
    pub fn name(&self) -> String {
        self.state().me.name.clone()
    }

    /// The Lumora rank of the own account, "" for a normal user.
    pub fn rank(&self) -> &'static str {
        self.state().me.rank
    }

    /// What the REST API said about a deletion: a banned account has no connection that would tell.
    pub fn set_deletion(&self, deletion: Option<Deletion>) {
        {
            let mut s = self.state();
            if s.account.deletion == deletion {
                return;
            }
            s.account.deletion = deletion;
        }
        self.fire(Event::State);
    }

    pub fn snapshot(&self) -> Snapshot {
        let s = self.state();
        let row = |f: &Friend| FriendRow { friend: f.clone(), meta: s.metas.get(&f.profile.uuid).cloned().unwrap_or_default(), world: s.worlds.get(&f.profile.uuid).cloned() };
        let mut friends: Vec<FriendRow> = s.friends.values().map(row).collect();
        friends.sort_by_cached_key(|f| (std::cmp::Reverse(f.friend.presence.state), f.friend.profile.name.to_lowercase()));
        let mut groups: Vec<Group> = s.groups.values().cloned().collect();
        groups.sort_by_cached_key(|g| {
            let last = s.convs.get(&g.conv).and_then(|c| c.last.as_ref()).map_or(g.created, |m| m.at);
            (std::cmp::Reverse(last), g.name.to_lowercase())
        });
        Snapshot {
            status: s.status,
            status_text: s.status_text.clone(),
            server: self.server.clone(),
            me: s.me.clone(),
            account: s.account,
            limits: s.limits,
            caps: s.caps.clone(),
            friends,
            folders: s.folders.clone(),
            privacy: s.privacy.clone(),
            own_status: s.own_status.clone(),
            profile: s.profile.clone(),
            discover: s.discover.clone(),
            history: s.log.all(s.notices.as_deref().unwrap_or_default()),
            requests: s.requests.clone(),
            groups,
            circles: s.circles.clone(),
            group_invites: s.invites.clone(),
            conversations: s.convs.clone(),
            chats: self.chats.all(),
            archived: s.archived.clone(),
            request_policy: s.request_policy,
            presence_mode: s.presence_mode,
            blocked: s.blocked.clone(),
            devices: self.devices.view(),
        }
    }

    pub fn chat(&self, conv: &str) -> Chat {
        let s = self.state();
        let messages = s.messages.get(conv);
        Chat {
            messages: messages.cloned().unwrap_or_default(),
            complete: s.complete.contains(conv),
            loaded: messages.is_some(),
            error: s.failed.get(conv).cloned(),
        }
    }

    /// The player does not want to be disturbed.
    pub fn busy(&self) -> bool {
        self.state().presence_mode == "busy"
    }

    /// The friend who wrote or the group, for a notification; None when it is muted. A mention is told all the same.
    pub fn writer(&self, uuid: &str, mentioned: bool) -> Option<String> {
        if let Some(name) = self.chats.group_name(uuid) {
            let muted = self.state().convs.get(&format!("g:{uuid}")).is_some_and(|c| c.muted);
            return (mentioned || !muted).then_some(name);
        }
        let conv = rules::dm(self.uuid(), uuid);
        let s = self.state();
        let muted = s.convs.get(&conv).is_some_and(|c| c.muted);
        s.friends.get(uuid).filter(|_| !muted).map(|f| f.profile.name.clone())
    }

    /// Who wrote and where, for a notification: ("Alex", group name); None when the conversation is muted.
    pub fn sender(&self, m: &ChatMessage) -> Option<(String, Option<String>)> {
        let s = self.state();
        if s.convs.get(&m.conv).is_some_and(|c| c.muted) {
            return None;
        }
        let group = rules::group_id(&m.conv).and_then(|id| s.groups.get(id));
        let friend = s.friends.get(&m.sender).map(|f| &f.profile);
        let member = || s.groups.values().flat_map(|g| &g.members).find(|x| x.profile.uuid == m.sender).map(|x| &x.profile);
        let name = friend.or_else(member).map_or_else(|| m.sender[..8].to_string(), |p| p.name.clone());
        Some((name, group.map(|g| g.name.clone())))
    }
}

impl State {
    fn can(&self, cap: &str) -> bool {
        self.caps.contains(&cap)
    }

    fn shows_online(&self, uuid: &str) -> bool {
        let Some(privacy) = self.privacy.as_ref().filter(|_| self.presence_mode != "invisible" && self.friends.contains_key(uuid)) else {
            return false;
        };
        let rule = privacy.exceptions.iter().find(|e| e.key == "online" && e.profile.uuid == uuid);
        let level = || privacy.settings.iter().any(|s| s.key == "online" && s.level != rules::NOBODY);
        rule.map_or_else(level, |e| e.allow)
    }

    /// The push `friend.meta`: with `full` it replaces what was known, a friend that is null has nothing set any more,
    /// and `folders` are all of them if there are any changes.
    fn sorted(&mut self, o: &Value) {
        let full = flag(o, "full");
        if full {
            self.metas.clear();
        }
        for (uuid, meta) in o.get("friends").and_then(Value::as_object).into_iter().flatten() {
            let Some(uuid) = rules::uuid(uuid) else { continue };
            if meta.is_null() {
                self.metas.remove(&uuid);
            } else if meta.is_object() {
                let old = self.metas.remove(&uuid).unwrap_or_default();
                self.metas.insert(uuid, old.with(meta));
            }
        }
        if full || o.get("folders").is_some_and(Value::is_array) {
            self.folders = list(o, "folders", Folder::read);
            self.folders.sort_by_key(|f| (f.position, f.id));
        }
    }

    fn put_folder(&mut self, folder: Folder) {
        self.folders.retain(|f| f.id != folder.id);
        self.folders.push(folder);
        self.folders.sort_by_key(|f| (f.position, f.id));
    }

    fn apply_settings(&mut self, o: &Value) {
        if let Some(st) = o.get("settings") {
            self.own_status = StatusText::read(st.get("statusText"));
            self.request_policy = match text(st, "requestPolicy") {
                "friends_of_friends" => "friends_of_friends",
                "nobody" => "nobody",
                _ => "everyone",
            };
            self.presence_mode = match text(st, "presenceMode") {
                "busy" => "busy",
                "away" => "away",
                "invisible" => "invisible",
                _ => "online",
            };
        }
        self.blocked = list(o, "blocked", Profile::read);
        self.log.forget(&self.blocked);
    }

    fn watched(&mut self, tell: bool) -> Vec<Alert> {
        self.watch.all(&self.friends, tell, crate::game::stats::now_millis() as i64)
    }
}

/// The player came into a group, had to leave it or got it: "group" in the settings for notifications.
pub fn about_group(notice: &UiError) -> bool {
    notice.key.starts_with("social.server.group.") || notice.key.starts_with("chat.group.")
}

fn by_uuid(friends: Vec<Friend>) -> HashMap<String, Friend> {
    friends.into_iter().map(|f| (f.profile.uuid.clone(), f)).collect()
}

/// Puts a message at its place (ordered by id); one that is already there stays.
fn insert(l: &mut Vec<ChatMessage>, m: ChatMessage) {
    if let Err(i) = l.binary_search_by_key(&m.id, |x| x.id) {
        l.insert(i, m);
    }
}
