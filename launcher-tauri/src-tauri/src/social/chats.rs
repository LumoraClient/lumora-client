//! The encrypted chats and groups. What is said, encrypted and stored is the matter of `lumora_e2ee::run`, the same code as in
//! the game; here its requests go to the server and the answers come back. Everything happens on one thread, in the order
//! in which it came, and never on the threads of the page or the connection: the database computes and waits for the disk.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::{mpsc, Arc, Mutex, MutexGuard, Weak};
use std::time::{Duration, Instant};

use lumora_e2ee::{Courier, DeviceId, Error, FileRef};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tokio::sync::oneshot;

use super::client::{code_text, Client, Event};
use super::devices;
use super::links::Link;
use super::model::{num, text, Failure};
use super::rules;
use crate::e2ee::files::Folder;
use crate::e2ee::pc;
use crate::UiError;

type Result<T> = std::result::Result<T, Failure>;

/// Messages the core gives in one part.
const PAGE: usize = 50;
/// What fits into the roster of a group.
const GROUP_NAME_MAX: usize = 32;
const GROUP_DESCRIPTION_MAX: usize = 300;
/// So many messages of one chat are shown at most; the search finds older ones.
const SHOWN_MAX: usize = 2000;
const WAKE_MIN: Duration = Duration::from_millis(50);
const WAKE_MAX: Duration = Duration::from_secs(600);
/// After the files could not be used; doubles up to [`WAKE_MAX`].
const AGAIN: Duration = Duration::from_secs(5);
/// How long the page waits for a change of a group; it needs several requests, one after the other.
const CHANGE_MAX: Duration = Duration::from_secs(45);

enum Job {
    Connected,
    Disconnected,
    /// `mls.entry` and `mls.changed`
    Pushed(Value),
    Answered { courier: u64, id: u64, answer: Result<Value> },
    /// The device list of a player was checked or accepted.
    Trusted(String),
    /// Another chat is on the screen, or none.
    Looked,
    Ask(Box<Question>),
}

type Question = dyn FnOnce(&mut Worker) + Send;
type Waiting = oneshot::Sender<Result<()>>;

/// What the page may do in a chat. Only these reach the core: the page cannot say what the server sent.
#[derive(Deserialize)]
#[serde(tag = "do", rename_all = "camelCase")]
pub enum Write {
    Say {
        text: String,
        quote: Option<String>,
        #[serde(default)]
        mentions: Vec<String>,
        #[serde(default)]
        link: Option<Link>,
    },
    /// A message of the chat `from` with everything in it.
    Forward { from: String, id: String },
    Edit { id: String, text: String },
    /// For both sides.
    Delete { id: String },
    /// 0 takes it back.
    React { id: String, code: u8 },
    Pin { id: String, on: bool },
    Retry { id: String },
    /// From this device only; without `id` the whole chat.
    Forget { id: Option<String> },
}

impl Write {
    fn command(self, uuid: &str) -> Value {
        let mut o = match self {
            Write::Say { text, quote, mentions, link } => {
                json!({"do": "write", "kind": "text", "text": text, "quote": quote, "mentions": mentions, "link": link})
            }
            Write::Forward { from, id } => json!({"do": "write", "kind": "forward", "from": from, "id": id}),
            Write::Edit { id, text } => json!({"do": "write", "kind": "edit", "id": id, "text": text}),
            Write::Delete { id } => json!({"do": "write", "kind": "delete", "id": id}),
            Write::React { id, code } => json!({"do": "write", "kind": "react", "id": id, "code": code}),
            Write::Pin { id, on } => json!({"do": "write", "kind": "pin", "id": id, "on": on}),
            Write::Retry { id } => json!({"do": "retry", "id": id}),
            Write::Forget { id: Some(id) } => json!({"do": "forget", "id": id}),
            Write::Forget { id: None } => json!({"do": "forget"}),
        };
        o["uuid"] = uuid.into();
        o
    }
}

/// What a group is called and looks like.
#[derive(Deserialize)]
pub struct Look {
    pub name: String,
    #[serde(default)]
    pub description: String,
    pub icon: String,
    pub color: i64,
}

impl Look {
    fn command(&self, kind: &str, name_max: usize, description_max: usize) -> Value {
        json!({
            "do": "edit", "kind": kind, "name": rules::clean(&self.name, name_max, false),
            "description": rules::clean(&self.description, description_max, true), "icon": rules::icon(&self.icon), "color": rules::color(self.color),
        })
    }
}

/// What the page may change in a group. This computer, the server and every member check whether the player may do it.
#[derive(Deserialize)]
#[serde(tag = "do", rename_all = "camelCase")]
pub enum Change {
    Info { look: Look },
    Invite { who: String },
    /// 0 hands the group over.
    Assign { who: String, role: u8 },
    /// Without `role` a new one.
    Role { role: Option<u8>, rights: u8, look: Look },
    DropRole { role: u8 },
    /// `uses`: 0 for any number; `until` in ms.
    Link { uses: u32, until: u64 },
    Unlink { link: String },
}

impl Change {
    fn command(self, uuid: &str) -> Value {
        let mut o = match self {
            Change::Info { look } => look.command("info", GROUP_NAME_MAX, GROUP_DESCRIPTION_MAX),
            Change::Invite { who } => json!({"do": "edit", "kind": "invite", "who": who}),
            Change::Assign { who, role } => json!({"do": "edit", "kind": "assign", "who": who, "role": role}),
            Change::Role { role, rights, look } => {
                let mut o = look.command("role", rules::ROLE_NAME_MAX, 0);
                (o["role"], o["rights"]) = (json!(role), rights.into());
                o
            }
            Change::DropRole { role } => json!({"do": "edit", "kind": "drop_role", "role": role}),
            Change::Link { uses, until } => json!({"do": "edit", "kind": "link", "uses": uses, "until": until}),
            Change::Unlink { link } => json!({"do": "edit", "kind": "unlink", "link": link}),
        };
        o["uuid"] = uuid.into();
        o
    }
}

/// The group behind a link. The server only knows how many are in it.
#[derive(Serialize)]
pub struct Preview {
    id: String,
    /// Name, description, icon and colour
    #[serde(flatten)]
    info: Value,
    members: i64,
    /// The player is in it already.
    member: bool,
    #[serde(skip)]
    lookup: Value,
    #[serde(skip)]
    sig: Value,
}

/// The newest messages of a chat, the oldest first.
#[derive(Serialize)]
pub struct History {
    messages: Vec<Value>,
    pins: Value,
    /// There are no older ones, or no more are shown.
    complete: bool,
}

#[derive(Default)]
struct State {
    jobs: Option<mpsc::Sender<Job>>,
    /// All chats with their newest message, as the core tells them.
    all: Vec<Value>,
    /// The chat the player sees.
    focused: Option<String>,
}

/// What the rest of the launcher knows of the thread.
#[derive(Default)]
pub struct Chats {
    state: Mutex<State>,
}

impl Chats {
    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// False: there is no thread, because this computer keeps no keys or the account is another one by now.
    fn tell(&self, job: Job) -> bool {
        self.state().jobs.as_ref().is_some_and(|jobs| jobs.send(job).is_ok())
    }

    pub fn all(&self) -> Vec<Value> {
        self.state().all.clone()
    }

    /// What a group on this computer is called.
    pub fn group_name(&self, uuid: &str) -> Option<String> {
        let s = self.state();
        let group = s.all.iter().find(|chat| text(chat, "uuid") == uuid && chat["group"] == true)?;
        group["name"].as_str().map(str::to_string)
    }

    /// Signed in as a device at a server that knows encrypted chats.
    pub fn connected(&self) {
        self.tell(Job::Connected);
    }

    pub fn disconnected(&self) {
        self.tell(Job::Disconnected);
    }

    pub fn pushed(&self, message: Value) {
        self.tell(Job::Pushed(message));
    }

    pub fn trusted(&self, uuid: &str) {
        self.tell(Job::Trusted(uuid.to_string()));
    }

    /// The chat the player sees now; its messages count as read.
    pub fn focus(&self, uuid: Option<String>) {
        {
            let mut s = self.state();
            if s.focused == uuid {
                return;
            }
            s.focused = uuid;
        }
        self.tell(Job::Looked);
    }

    /// Ends the thread when it is done with what it has.
    pub fn close(&self) {
        self.state().jobs = None;
    }

    async fn ask<T: Send + 'static>(&self, f: impl FnOnce(&mut Worker) -> Result<T> + Send + 'static) -> Result<T> {
        let (tx, rx) = oneshot::channel();
        let asked = self.tell(Job::Ask(Box::new(move |w| drop(tx.send(f(w))))));
        match rx.await {
            Ok(answer) if asked => answer,
            _ => Err(Error::Unavailable.into()),
        }
    }

    /// The newest `count` messages, in whole parts.
    pub async fn history(&self, uuid: &str, count: usize) -> Result<History> {
        let uuid = uuid.to_string();
        self.ask(move |w| w.history(&uuid, count)).await
    }

    /// Looks on this computer only, the newest first.
    pub async fn search(&self, uuid: &str, wanted: &str, before: i64) -> Result<Value> {
        let command = json!({"do": "search", "uuid": uuid, "text": wanted, "before": before});
        self.ask(move |w| w.look(&command)).await
    }

    pub async fn write(&self, uuid: &str, what: Write) -> Result<()> {
        self.say(what.command(uuid)).await
    }

    /// A text with files, whose keys the page does not know.
    pub(super) async fn say(&self, command: Value) -> Result<()> {
        self.ask(move |w| w.run(&command).map(drop)).await
    }

    /// Where a file of a message is and what opens it.
    pub(super) async fn file(&self, uuid: &str, id: &str, index: usize) -> Result<FileRef> {
        let command = json!({"do": "file", "uuid": uuid, "id": id, "index": index});
        self.ask(move |w| Ok(FileRef::from_json(&w.look(&command)?)?)).await
    }

    /// What proves these messages to the moderation; all of them or none.
    pub async fn evidence(&self, uuid: &str, ids: &[String]) -> Result<Value> {
        let command = json!({"do": "evidence", "uuid": uuid, "ids": ids});
        self.ask(move |w| w.look(&command)).await.map_err(|_| plain("social.server.report.not_proven"))
    }

    /// Everything about a group that is shown; null for one that is not on this computer.
    pub async fn group(&self, uuid: &str) -> Result<Value> {
        let command = json!({"do": "group", "uuid": uuid});
        self.ask(move |w| w.look(&command)).await
    }

    /// Makes a group and gives back its ID.
    pub async fn found(&self, look: &Look) -> Result<String> {
        let mut command = look.command("", GROUP_NAME_MAX, GROUP_DESCRIPTION_MAX);
        command["do"] = "found".into();
        self.change(command).await.map(|made| text(&made, "uuid").to_string())
    }

    pub async fn edit(&self, uuid: &str, what: Change) -> Result<()> {
        self.change(what.command(uuid)).await.map(drop)
    }

    /// Ends when the change is made, or with the reason why it cannot be.
    async fn change(&self, command: Value) -> Result<Value> {
        let (tx, rx) = oneshot::channel();
        let result = self.ask(move |w| w.change(&command, tx)).await?;
        match tokio::time::timeout(CHANGE_MAX, rx).await {
            Ok(Ok(done)) => done.map(|()| result),
            Ok(Err(_)) => Err(plain("social.error.disconnected")),
            Err(_) => Err(plain("social.error.no_answer")),
        }
    }

    async fn code(&self, command: Value) -> Result<Value> {
        self.ask(move |w| w.step(&command).map(|mut answer| answer["result"].take()).map_err(|e| match e {
            Error::Invalid => plain("chat.link.bad"),
            e => e.into(),
        }))
        .await
    }
}

/// Looks up a link. The code itself stays here: the server gets something made of it that opens nothing.
pub async fn preview(client: &Client, code: &str) -> Result<Preview> {
    let code = code.trim();
    let lookup = client.chats.code(json!({"do": "code", "code": code})).await?["lookup"].take();
    let found = client.call(json!({"op": "group.link.open", "lookup": lookup})).await?;
    let mut opened = client.chats.code(json!({"do": "code", "code": code, "chat": found["id"], "data": found["data"]})).await?;
    let (id, members) = (text(&found, "id").to_string(), num(&found, "members"));
    Ok(Preview { id, info: opened["info"].take(), members, member: found["member"] == true, lookup, sig: opened["sig"].take() })
}

/// Goes into the group of a link and gives back its ID.
pub async fn join(client: &Client, code: &str) -> Result<String> {
    let Preview { id, lookup, sig, .. } = preview(client, code).await?;
    client.call(json!({"op": "group.link.join", "lookup": lookup, "sig": sig})).await?;
    Ok(id)
}

fn plain(key: &str) -> Failure {
    UiError { key: key.into(), args: Vec::new() }.into()
}

/// Starts the thread of this client, if this computer can keep keys.
pub fn start(client: &Arc<Client>) {
    let Some(folder) = client.devices.folder() else { return };
    let (tx, jobs) = mpsc::channel();
    client.chats.state().jobs = Some(tx);
    let mut worker = Worker {
        client: Arc::downgrade(client),
        folder,
        courier: Courier::new(),
        number: 0,
        device: None,
        started: Instant::now(),
        wake: None,
        online: false,
        failures: 0,
        again: None,
        checking: Arc::default(),
        waiting: HashMap::new(),
        refused: None,
    };
    let started = std::thread::Builder::new().name("lumora-chats".into()).spawn(move || {
        worker.overview();
        worker.work(&jobs);
        pc::close_chat();
    });
    if let Err(e) = started {
        log::warn!("Lumora Social: chats: {e}");
        client.chats.close();
    }
}

struct Worker {
    client: Weak<Client>,
    folder: Folder,
    courier: Courier,
    /// Counts the couriers: an answer for an older one says nothing to the next.
    number: u64,
    /// Whose database the courier belongs to; a new identity brings a new one.
    device: Option<DeviceId>,
    started: Instant,
    wake: Option<Instant>,
    /// Signed in, so the core has to be connected.
    online: bool,
    /// Commands in a row that did not reach the core.
    failures: u32,
    /// Then the core starts again from the disk: it does not know what it missed.
    again: Option<Instant>,
    /// Players whose device list is asked for right now.
    checking: Arc<Mutex<HashSet<String>>>,
    /// Who waits for which change of a group.
    waiting: HashMap<u64, Waiting>,
    /// What the server refused last: the core only knows the code of it.
    refused: Option<Failure>,
}

impl Worker {
    fn work(&mut self, jobs: &mpsc::Receiver<Job>) {
        let mut next = None;
        loop {
            let job = match next.take() {
                Some(job) => job,
                None => {
                    let next = self.wake.into_iter().chain(self.again).min();
                    let wait = next.map_or(Duration::MAX, |at| at.saturating_duration_since(Instant::now()));
                    // `recv_timeout` cannot wait for ever
                    match jobs.recv_timeout(wait.min(Duration::from_secs(86_400))) {
                        Ok(job) => job,
                        Err(mpsc::RecvTimeoutError::Disconnected) => return,
                        Err(mpsc::RecvTimeoutError::Timeout) => {
                            if self.again.is_some_and(|at| at <= Instant::now()) {
                                self.again = None;
                                self.quietly(&json!({"do": "connected"}));
                            } else if self.wake.is_some_and(|at| at <= Instant::now()) {
                                self.wake = None;
                                self.quietly(&json!({"do": "step"}));
                            }
                            continue;
                        }
                    }
                }
            };
            match job {
                Job::Connected => {
                    (self.online, self.failures, self.again) = (true, 0, None);
                    self.quietly(&json!({"do": "connected"}));
                    if let Some(chats) = self.client.upgrade().and_then(|client| client.circles()) {
                        self.quietly(&json!({"do": "groups", "chats": chats}));
                    }
                }
                Job::Disconnected => {
                    (self.online, self.wake, self.again) = (false, None, None);
                    self.waiting.clear();
                    self.quietly(&json!({"do": "disconnected"}));
                }
                Job::Pushed(first) => {
                    // what has come until now is worked through together
                    let mut messages = vec![first];
                    while messages.len() < PAGE && next.is_none() {
                        match jobs.try_recv() {
                            Ok(Job::Pushed(message)) => messages.push(message),
                            Ok(other) => next = Some(other),
                            Err(_) => break,
                        }
                    }
                    self.quietly(&json!({"do": "pushed", "messages": messages}));
                }
                Job::Answered { courier, .. } if courier != self.number => {}
                Job::Answered { id, answer: Ok(answer), .. } => self.quietly(&json!({"do": "answered", "id": id, "answer": answer})),
                // without a code nobody knows what the server did: then the core looks again itself
                Job::Answered { id, answer: Err(e), .. } => {
                    let command = json!({"do": "answered", "id": id, "code": e.code, "retryAfter": e.retry_after});
                    self.refused = Some(e);
                    self.quietly(&command);
                    self.refused = None;
                }
                Job::Trusted(uuid) => self.quietly(&json!({"do": "trusted", "uuid": uuid})),
                Job::Looked => self.looked(),
                Job::Ask(question) => question(self),
            }
        }
    }

    fn step(&mut self, command: &Value) -> lumora_e2ee::Result<Value> {
        let now = u64::try_from(self.started.elapsed().as_millis()).unwrap_or(u64::MAX).saturating_add(1);
        let Self { folder, courier, number, device, waiting, .. } = self;
        pc::chat(folder, |store, trust| {
            let id = store.device().id;
            if *device != Some(id) {
                if device.replace(id).is_some() {
                    *courier = Courier::new();
                    *number += 1;
                    waiting.clear();
                }
            }
            lumora_e2ee::run(courier, store, trust, command, now)
        })
    }

    /// A command that changes nothing.
    fn look(&mut self, command: &Value) -> Result<Value> {
        Ok(self.step(command)?["result"].take())
    }

    fn run(&mut self, command: &Value) -> Result<Value> {
        let mut answer = self.step(command)?;
        self.out(&answer["out"]);
        Ok(answer["result"].take())
    }

    /// A change of a group: `tx` hears when it is made. The core says that later, or at once.
    fn change(&mut self, command: &Value, tx: Waiting) -> Result<Value> {
        if !self.online {
            return Err(plain("social.error.not_connected"));
        }
        let mut answer = self.step(command)?;
        self.waiting.insert(answer["result"]["wish"].as_u64().unwrap_or(0), tx);
        self.out(&answer["out"]);
        Ok(answer["result"].take())
    }

    /// Why the core or the server does not do something, in the words of the launcher.
    fn reason(&self, code: &str) -> Option<UiError> {
        let refused = self.refused.as_ref().filter(|e| e.code == code).map(|e| e.error.clone());
        let own = || {
            let key = format!("chat.refused.{}", code.strip_prefix("chat.")?);
            crate::i18n::known(&key).then(|| UiError { key, args: Vec::new() })
        };
        refused.or_else(own).or_else(|| code_text(code, []))
    }

    /// A command nobody waits for.
    fn quietly(&mut self, command: &Value) {
        match self.step(command) {
            Ok(answer) => {
                self.failures = 0;
                self.out(&answer["out"]);
            }
            Err(e) => {
                // no keys here, or none yet: then there are no chats
                log::debug!("Lumora Social: chats: {}: {}", text(command, "do"), e.code());
                if self.online && e != Error::Invalid && self.again.is_none() {
                    self.again = Some(Instant::now() + (AGAIN * (1 << self.failures.min(7))).min(WAKE_MAX));
                    self.failures += 1;
                }
            }
        }
    }

    fn out(&mut self, out: &Value) {
        let Some(client) = self.client.upgrade() else { return };
        for request in out["requests"].as_array().into_iter().flatten() {
            self.request(&client, request);
        }
        let changed = names(&out["chats"]);
        if !changed.is_empty() {
            self.overview();
        }
        // one word for each chat, however much came
        let mut new = BTreeMap::new();
        for message in out["new"].as_array().into_iter().flatten() {
            *new.entry(text(message, "uuid")).or_default() |= message["mentioned"] == true;
        }
        for (uuid, mentioned) in new {
            client.fire(Event::Letter { uuid: uuid.to_string(), mentioned });
        }
        for done in out["done"].as_array().into_iter().flatten() {
            let Some(tx) = done["wish"].as_u64().and_then(|wish| self.waiting.remove(&wish)) else { continue };
            let refused = done["error"].as_str().map(|code| self.reason(code).map_or_else(|| plain("common.failed"), Failure::from));
            let _ = tx.send(refused.map_or(Ok(()), Err));
        }
        for uuid in names(&out["check"]) {
            self.check(&client, uuid);
        }
        for (uuid, code) in out["failed"].as_object().into_iter().flatten() {
            let who = || client.friend_name(uuid).or_else(|| client.chats.group_name(uuid)).unwrap_or_else(|| uuid.chars().take(8).collect());
            let why = code.as_str().and_then(|code| self.reason(code));
            let error = why.unwrap_or_else(|| UiError { key: "chat.failed".into(), args: vec![who()] });
            client.fire(Event::Error { error: error.into() });
        }
        // the clock of the core is not that of the computer: it says when, and this asks how long that is
        self.wake = out["wake"].as_u64().map(|at| {
            let wait = Duration::from_millis(at.saturating_sub(out["now"].as_u64().unwrap_or(at)));
            Instant::now() + wait.clamp(WAKE_MIN, WAKE_MAX)
        });
        if !changed.is_empty() {
            self.mark_read(&client);
        }
    }

    fn request(&self, client: &Arc<Client>, request: &Value) {
        let (id, body) = (request["id"].as_u64().unwrap_or(0), request["body"].clone());
        if text(&body, "op") == "mls.ack" {
            client.send(body); // the only one without an answer
            return;
        }
        let rid = client.next_rid();
        // sent here, not by the task: requests keep their order
        let rx = client.request(rid, body);
        let (client, courier) = (client.clone(), self.number);
        tauri::async_runtime::spawn(async move {
            let answer = client.answer(rid, rx).await;
            if id != 0 {
                client.chats.tell(Job::Answered { courier, id, answer });
            }
        });
    }

    /// Asks the server for the device list of a player, unless that is under way.
    fn check(&self, client: &Arc<Client>, uuid: &str) {
        if !lock(&self.checking).insert(uuid.to_string()) {
            return;
        }
        let (client, checking, uuid) = (client.clone(), self.checking.clone(), uuid.to_string());
        tauri::async_runtime::spawn(async move {
            devices::check_player(&client, &uuid).await;
            lock(&checking).remove(&uuid);
        });
    }

    fn overview(&mut self) {
        let Ok(Value::Array(all)) = self.look(&json!({"do": "chats"})) else { return };
        let Some(client) = self.client.upgrade() else { return };
        client.chats.state().all = all;
        client.fire(Event::Direct);
    }

    fn history(&mut self, uuid: &str, count: usize) -> Result<History> {
        let (mut parts, mut n, mut before, mut complete) = (Vec::new(), 0, 0, false);
        while n < count.clamp(PAGE, SHOWN_MAX) && !complete {
            let Value::Array(part) = self.look(&json!({"do": "history", "uuid": uuid, "before": before}))? else { break };
            complete = part.len() < PAGE;
            n += part.len();
            before = part.first().map_or(0, |first| num(first, "n"));
            parts.push(part);
        }
        let messages = parts.into_iter().rev().flatten().collect();
        Ok(History { messages, pins: self.look(&json!({"do": "pins", "uuid": uuid}))?, complete: complete || n >= SHOWN_MAX })
    }

    /// The player opened a chat. What was decided about the identity in the game is only on the disk, so it is looked at again.
    fn looked(&mut self) {
        let Some(client) = self.client.upgrade() else { return };
        let stuck = {
            let s = client.chats.state();
            let shown = s.focused.as_ref().and_then(|uuid| s.all.iter().find(|chat| text(chat, "uuid") == uuid));
            shown.filter(|chat| matches!(text(chat, "problem"), "changed" | "own")).map(|chat| text(chat, "uuid").to_string())
        };
        if let Some(uuid) = stuck {
            self.quietly(&json!({"do": "trusted", "uuid": uuid}));
        }
        self.mark_read(&client);
    }

    fn mark_read(&mut self, client: &Client) {
        let unread = {
            let s = client.chats.state();
            s.focused.clone().filter(|uuid| s.all.iter().any(|chat| text(chat, "uuid") == uuid && num(chat, "unread") > 0))
        };
        if let Some(uuid) = unread {
            let tell = client.shows_online(&uuid);
            self.quietly(&json!({"do": "read", "uuid": uuid, "tell": tell}));
        }
    }
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn names(v: &Value) -> Vec<&str> {
    v.as_array().into_iter().flatten().filter_map(Value::as_str).filter(|uuid| rules::uuid(uuid).is_some()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// What the page sends becomes exactly the command it stands for; nothing else can be said.
    #[test]
    fn the_page_can_only_do_what_a_player_can() {
        let command = |v: Value| serde_json::from_value::<Write>(v).map(|w| w.command("a0"));
        let said = command(json!({"do": "say", "text": "Hi", "quote": null})).unwrap();
        assert_eq!(said, json!({"do": "write", "kind": "text", "text": "Hi", "quote": null, "mentions": [], "link": null, "uuid": "a0"}));
        let passed = command(json!({"do": "forward", "from": "c0", "id": "b1", "text": "x"})).unwrap();
        assert_eq!(passed, json!({"do": "write", "kind": "forward", "from": "c0", "id": "b1", "uuid": "a0"}), "not with other words");
        // an `id` that is there but null would not mean the whole chat to the core
        assert_eq!(command(json!({"do": "forget", "id": null})).unwrap(), json!({"do": "forget", "uuid": "a0"}));
        assert_eq!(command(json!({"do": "forget", "id": "b1"})).unwrap(), json!({"do": "forget", "id": "b1", "uuid": "a0"}));
        assert_eq!(command(json!({"do": "react", "id": "b1", "code": 3})).unwrap()["kind"], "react");
        for bad in [json!({"do": "pushed", "messages": []}), json!({"do": "trusted"}), json!({"do": "react", "id": "b1", "code": 300})] {
            assert!(command(bad).is_err());
        }
    }

    #[test]
    fn changes_of_a_group_are_cleaned() {
        let command = |v: Value| serde_json::from_value::<Change>(v).map(|c| c.command("a0"));
        let look = json!({"name": " A\nB ", "description": "x\ny", "icon": "nope", "color": 1});
        let info = json!({"do": "edit", "kind": "info", "name": "A B", "description": "x\ny", "icon": "circle", "color": 0x18B4CC, "uuid": "a0"});
        assert_eq!(command(json!({"do": "info", "look": look})).unwrap(), info);
        let role = command(json!({"do": "role", "role": null, "rights": 3, "look": look})).unwrap();
        assert_eq!((&role["kind"], &role["role"], &role["rights"], &role["description"]), (&json!("role"), &json!(null), &json!(3), &json!("")));
        assert_eq!(command(json!({"do": "dropRole", "role": 4})).unwrap(), json!({"do": "edit", "kind": "drop_role", "role": 4, "uuid": "a0"}));
        assert!(command(json!({"do": "assign", "who": "b0", "role": 256})).is_err() && command(json!({"do": "found"})).is_err());
    }
}
