//! Connection to a Lumora Social server (friends, groups, chat), ported from `dev.lumora.social.SocialClient`:
//! WebSocket → `hello` with the profile → the server hands out a random server id → [`Join`] proves the account to
//! Mojang (official session join) → `login` → `welcome` with friends, requests, groups and conversations. No token or
//! password ever reaches the Lumora server. A lost connection is re-established with backoff (2 s … 60 s); a rejected
//! login waits for [`Client::reconnect`]. Messages typed while offline stay pending and are sent after the next login.

use std::collections::{HashMap, HashSet};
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

use super::model::{flag, list, num, text, ChatMessage, Conversation, Friend, FriendRequest, Group, Presence, Profile};
use super::rules;
use crate::UiError;

const WATCHDOG: Duration = Duration::from_secs(75);
const CALL_TIMEOUT: Duration = Duration::from_secs(15);
const MAX_MESSAGE: usize = 4_000_000;

/// Official Mojang session join for the server id of this login.
pub type Join = Box<dyn Fn(String) -> BoxFuture<'static, Result<(), UiError>> + Send + Sync>;
type Listener = Box<dyn Fn(&Client, &Event) + Send + Sync>;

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
    /// Messages, pending messages or the read position of a conversation changed.
    Conversation { conv: String },
    /// A new message from someone else (for notifications).
    #[serde(skip)]
    Message(ChatMessage),
    Notice { text: String },
    Error { error: UiError },
}

/// A message typed here and not yet confirmed by the server.
#[derive(Clone, Debug, Serialize)]
pub struct Pending {
    pub nonce: String,
    #[serde(skip)]
    pub conv: String,
    pub text: String,
    pub at: i64,
    pub error: Option<UiError>,
}

struct State {
    status: Status,
    status_text: Option<UiError>,
    me: Profile,
    friends: HashMap<String, Friend>,
    requests: Vec<FriendRequest>,
    request_policy: &'static str,
    presence_mode: &'static str,
    blocked: Vec<Profile>,
    groups: HashMap<String, Group>,
    convs: HashMap<String, Conversation>,
    messages: HashMap<String, Vec<ChatMessage>>,
    complete: HashSet<String>,
    loading: HashSet<String>,
    pending: Vec<Pending>,
    focused: Option<String>,
}

/// Everything the Social page shows except the messages.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Snapshot {
    status: Status,
    status_text: Option<UiError>,
    server: String,
    me: Profile,
    /// Online first (in game before launcher), then by name.
    friends: Vec<Friend>,
    requests: Vec<FriendRequest>,
    /// Most recent activity first.
    groups: Vec<Group>,
    conversations: HashMap<String, Conversation>,
    request_policy: &'static str,
    presence_mode: &'static str,
    blocked: Vec<Profile>,
}

#[derive(Serialize)]
pub struct Chat {
    messages: Vec<ChatMessage>,
    pending: Vec<Pending>,
    /// The first message ever is loaded.
    complete: bool,
    loaded: bool,
}

/// Why a connection ended.
enum End {
    Lost(UiError),
    Rejected(UiError),
}

/// What the connection has to do after a message.
enum Next {
    Nothing,
    Join { server_id: String, dev: bool },
    Rejected(UiError),
    Online,
}

fn error(key: &str) -> UiError {
    UiError { key: key.into(), args: Vec::new() }
}

/// A text the server wrote for the player.
fn server_text(o: &Value, key: &str, fallback: &str) -> UiError {
    let s = rules::clean(text(o, key), 200, false);
    if s.is_empty() {
        error(fallback)
    } else {
        UiError { key: "error.plain".into(), args: vec![s] }
    }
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
    state: Mutex<State>,
    out: Mutex<Option<mpsc::UnboundedSender<String>>>,
    calls: Mutex<HashMap<i64, oneshot::Sender<Result<Value, UiError>>>>,
    rids: AtomicI64,
    retry: Notify,
    closed: CancellationToken,
}

impl Client {
    pub fn new(url: &str, profile: Profile, join: Join, listener: Listener) -> Arc<Self> {
        let server = url::Url::parse(url).map_or_else(
            |_| String::new(),
            |u| {
                let host = u.host_str().unwrap_or("");
                u.port().map_or_else(|| host.to_string(), |p| format!("{host}:{p}"))
            },
        );
        Arc::new(Self {
            url: url.to_string(),
            server,
            join,
            listener,
            state: Mutex::new(State {
                status: Status::Offline,
                status_text: None,
                me: profile.clone(),
                friends: HashMap::new(),
                requests: Vec::new(),
                request_policy: "everyone",
                presence_mode: "online",
                blocked: Vec::new(),
                groups: HashMap::new(),
                convs: HashMap::new(),
                messages: HashMap::new(),
                complete: HashSet::new(),
                loading: HashSet::new(),
                pending: Vec::new(),
                focused: None,
            }),
            profile,
            out: Mutex::new(None),
            calls: Mutex::new(HashMap::new()),
            rids: AtomicI64::new(1),
            retry: Notify::new(),
            closed: CancellationToken::new(),
        })
    }

    pub fn is_for(&self, url: &str, uuid: &str) -> bool {
        self.url == url && self.profile.uuid == uuid
    }

    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn fire(&self, e: Event) {
        // a replaced client (other account) must not talk to the page any more
        if !self.closed.is_cancelled() {
            (self.listener)(self, &e);
        }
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
        tokio::select! {
            _ = self.closed.cancelled() => {}
            _ = self.keep_connected() => {}
        }
        *self.out.lock().unwrap_or_else(|e| e.into_inner()) = None;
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
        self.send(json!({"op": "hello", "v": rules::PROTOCOL, "profile": self.profile, "client": "launcher", "version": crate::VERSION}));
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
                    Ok(()) => self.send(json!({"op": "login"})),
                    Err(e) => return End::Rejected(e),
                },
                message = stream.next() => {
                    seen = Instant::now();
                    match message {
                        Some(Ok(Message::Text(t))) => match self.handle(t.as_str()) {
                            Next::Nothing => {}
                            Next::Join { dev: true, .. } => self.send(json!({"op": "login"})),
                            Next::Join { server_id, .. } => joins.push((self.join)(server_id)),
                            Next::Rejected(e) => return End::Rejected(e),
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

    fn send(&self, body: Value) {
        if let Some(tx) = self.out.lock().unwrap_or_else(|e| e.into_inner()).as_ref() {
            let _ = tx.send(body.to_string());
        }
    }

    fn fail_calls(&self) {
        let calls = std::mem::take(&mut *self.calls.lock().unwrap_or_else(|e| e.into_inner()));
        for (_, tx) in calls {
            let _ = tx.send(Err(error("social.error.disconnected")));
        }
    }

    /// Sends a request and waits for the server's answer.
    pub async fn call(&self, mut body: Value) -> Result<Value, UiError> {
        if self.status() != Status::Online {
            return Err(error("social.error.not_connected"));
        }
        let rid = self.rids.fetch_add(1, Ordering::Relaxed);
        body["rid"] = rid.into();
        let (tx, rx) = oneshot::channel();
        self.calls.lock().unwrap_or_else(|e| e.into_inner()).insert(rid, tx);
        self.send(body);
        match tokio::time::timeout(CALL_TIMEOUT, rx).await {
            Ok(Ok(r)) => r,
            Ok(Err(_)) => Err(error("social.error.disconnected")),
            Err(_) => {
                self.calls.lock().unwrap_or_else(|e| e.into_inner()).remove(&rid);
                Err(error("social.error.no_answer"))
            }
        }
    }

    // ---- incoming

    fn handle(self: &Arc<Self>, raw: &str) -> Next {
        let Ok(o) = serde_json::from_str::<Value>(raw) else { return Next::Nothing };
        match text(&o, "op") {
            "challenge" => {
                let id = text(&o, "serverId");
                if (16..=64).contains(&id.len()) && id.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b)) {
                    return Next::Join { server_id: id.to_string(), dev: flag(&o, "dev") };
                }
            }
            "welcome" => {
                self.welcome(&o);
                return Next::Online;
            }
            "rejected" => return Next::Rejected(server_text(&o, "reason", "social.error.rejected")),
            // the own rank changed
            "self" => {
                if let Some(me) = o.get("self").and_then(Profile::read) {
                    self.state().me = me;
                    self.fire(Event::State);
                }
            }
            "friends" => {
                self.state().friends = by_uuid(list(&o, "friends", Friend::read));
                self.fire(Event::State);
            }
            "requests" => {
                self.state().requests = list(&o, "requests", FriendRequest::read);
                self.fire(Event::State);
            }
            "presence" => {
                let known = rules::uuid(text(&o, "uuid")).is_some_and(|u| {
                    self.state().friends.get_mut(&u).map(|f| f.presence = Presence::read(o.get("presence"))).is_some()
                });
                if known {
                    self.fire(Event::State);
                }
            }
            "group" => {
                if let Some(g) = o.get("group").and_then(Group::read) {
                    self.state().groups.insert(g.id.clone(), g);
                    self.fire(Event::State);
                }
            }
            "group.removed" => {
                let id = text(&o, "id");
                let conv = format!("g:{id}");
                {
                    let mut s = self.state();
                    s.groups.remove(id);
                    s.convs.remove(&conv);
                    s.messages.remove(&conv);
                    s.complete.remove(&conv);
                    s.pending.retain(|p| p.conv != conv);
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
                let text = rules::clean(text(&o, "text"), 200, false);
                if !text.is_empty() {
                    self.fire(Event::Notice { text });
                }
            }
            op @ ("ok" | "error") => {
                let call = self.calls.lock().unwrap_or_else(|e| e.into_inner()).remove(&num(&o, "rid"));
                let failed = (op == "error").then(|| server_text(&o, "message", "common.failed"));
                match (call, failed) {
                    (Some(tx), Some(e)) => drop(tx.send(Err(e))),
                    (Some(tx), None) => drop(tx.send(Ok(o))),
                    (None, Some(error)) => self.fire(Event::Error { error }),
                    (None, None) => {}
                }
            }
            // cosmetics, emotes and parties belong to the game; unknown messages come from a newer server
            _ => {}
        }
        Next::Nothing
    }

    fn welcome(self: &Arc<Self>, o: &Value) {
        let (resend, focus) = {
            let mut s = self.state();
            if let Some(me) = o.get("self").and_then(Profile::read) {
                s.me = me;
            }
            s.friends = by_uuid(list(o, "friends", Friend::read));
            s.requests = list(o, "requests", FriendRequest::read);
            s.apply_settings(o);
            s.groups = list(o, "groups", Group::read).into_iter().map(|g| (g.id.clone(), g)).collect();
            s.convs = list(o, "conversations", Conversation::read).into_iter().map(|c| (c.conv.clone(), c)).collect();
            // history may have changed while offline: reloaded when a conversation is shown
            s.messages.clear();
            s.complete.clear();
            s.loading.clear();
            s.status = Status::Online;
            s.status_text = None;
            for p in &mut s.pending {
                p.error = None;
            }
            (s.pending.clone(), s.focused.clone())
        };
        self.send(json!({"op": "presence", "presence": {"state": "LAUNCHER", "detail": "", "version": ""}}));
        for p in resend {
            self.send_pending(&p);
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
            let nonce = text(o, "nonce");
            s.pending.retain(|p| p.nonce != nonce);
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
        let focused = {
            let mut s = self.state();
            s.loading.remove(&conv);
            let l = s.messages.entry(conv.clone()).or_default();
            for m in list(o, "messages", ChatMessage::read) {
                if m.conv == conv {
                    insert(l, m);
                }
            }
            if flag(o, "complete") {
                s.complete.insert(conv.clone());
            }
            s.focused.as_deref() == Some(conv.as_str())
        };
        self.conversation_changed(&conv);
        if focused {
            self.mark_read(&conv);
        }
    }

    // ---- outgoing

    /// Sends a message; it stays pending until the server confirms it (also across a reconnect).
    pub fn send_message(self: &Arc<Self>, conv: &str, text: &str) {
        let text = rules::clean(text, rules::MESSAGE_MAX, true);
        if text.is_empty() {
            return;
        }
        let nonce = format!("{:016x}", rand::random::<u64>());
        let p = Pending { nonce, conv: conv.to_string(), text, at: crate::game::stats::now_millis() as i64, error: None };
        self.state().pending.push(p.clone());
        self.conversation_changed(conv);
        if self.status() == Status::Online {
            self.send_pending(&p);
        }
    }

    /// The server confirms with the message itself (`msg` with the nonce); an `error` answer marks it as failed.
    fn send_pending(self: &Arc<Self>, p: &Pending) {
        let (client, p) = (self.clone(), p.clone());
        let body = json!({"op": "msg.send", "conv": p.conv, "text": p.text, "nonce": p.nonce});
        tauri::async_runtime::spawn(async move {
            let Err(e) = client.call(body).await else { return };
            if let Some(mine) = client.state().pending.iter_mut().find(|x| x.nonce == p.nonce) {
                mine.error = Some(e);
            }
            client.conversation_changed(&p.conv);
        });
    }

    /// Sends a failed message again.
    pub fn retry_message(self: &Arc<Self>, nonce: &str) {
        let p = {
            let mut s = self.state();
            let i = s.pending.iter().position(|p| p.nonce == nonce && p.error.is_some());
            i.map(|i| s.pending.remove(i))
        };
        if let Some(p) = p {
            self.send_message(&p.conv, &p.text);
        }
    }

    /// Asks for the page before the oldest loaded message (the newest page when nothing is loaded).
    pub fn load_history(&self, conv: &str) {
        let before = {
            let mut s = self.state();
            if s.status != Status::Online || s.complete.contains(conv) || !s.loading.insert(conv.to_string()) {
                return;
            }
            s.messages.get(conv).and_then(|l| l.first()).map_or(0, |m| m.id)
        };
        self.send(json!({"op": "msg.history", "conv": conv, "before": before, "limit": rules::HISTORY_PAGE}));
    }

    /// The conversation on screen; its new messages are marked read right away. None when none is shown.
    pub fn focus(&self, conv: Option<String>) {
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

    // ---- state

    pub fn snapshot(&self) -> Snapshot {
        let s = self.state();
        let mut friends: Vec<Friend> = s.friends.values().cloned().collect();
        friends.sort_by_cached_key(|f| (std::cmp::Reverse(f.presence.state), f.profile.name.to_lowercase()));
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
            friends,
            requests: s.requests.clone(),
            groups,
            conversations: s.convs.clone(),
            request_policy: s.request_policy,
            presence_mode: s.presence_mode,
            blocked: s.blocked.clone(),
        }
    }

    pub fn chat(&self, conv: &str) -> Chat {
        let s = self.state();
        let messages = s.messages.get(conv);
        Chat {
            messages: messages.cloned().unwrap_or_default(),
            pending: s.pending.iter().filter(|p| p.conv == conv).cloned().collect(),
            complete: s.complete.contains(conv),
            loaded: messages.is_some(),
        }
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
    fn apply_settings(&mut self, o: &Value) {
        if let Some(st) = o.get("settings") {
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
    }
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
