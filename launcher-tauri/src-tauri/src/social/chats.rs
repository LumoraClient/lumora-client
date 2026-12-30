//! The encrypted direct chats. What is said, encrypted and stored is the matter of `lumora_e2ee::run`, the same code as in
//! the game; here its requests go to the server and the answers come back. Everything happens on one thread, in the order
//! in which it came, and never on the threads of the page or the connection: the database computes and waits for the disk.

use std::collections::{BTreeSet, HashSet};
use std::sync::{mpsc, Arc, Mutex, MutexGuard, Weak};
use std::time::{Duration, Instant};

use lumora_e2ee::{Courier, DeviceId, Error};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tokio::sync::oneshot;

use super::client::{code_text, Client, Event};
use super::devices;
use super::model::{num, text, Failure};
use super::rules;
use crate::e2ee::files::Folder;
use crate::e2ee::pc;
use crate::UiError;

type Result<T> = std::result::Result<T, Failure>;

/// Messages the core gives in one part.
const PAGE: usize = 50;
/// So many messages of one chat are shown at most; the search finds older ones.
const SHOWN_MAX: usize = 2000;
const WAKE_MIN: Duration = Duration::from_millis(50);
const WAKE_MAX: Duration = Duration::from_secs(600);
/// After the files could not be used; doubles up to [`WAKE_MAX`].
const AGAIN: Duration = Duration::from_secs(5);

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

/// What the page may do in a chat. Only these reach the core: the page cannot say what the server sent.
#[derive(Deserialize)]
#[serde(tag = "do", rename_all = "camelCase")]
pub enum Write {
    Say { text: String, quote: Option<String>, forwarded: bool },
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
            Write::Say { text, quote, forwarded } => {
                json!({"do": "write", "kind": "text", "text": text, "quote": quote, "forwarded": forwarded})
            }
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
        let command = what.command(uuid);
        self.ask(move |w| w.run(&command).map(drop)).await
    }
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
                }
                Job::Disconnected => {
                    (self.online, self.wake, self.again) = (false, None, None);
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
                    self.quietly(&json!({"do": "answered", "id": id, "code": e.code, "retryAfter": e.retry_after}));
                }
                Job::Trusted(uuid) => self.quietly(&json!({"do": "trusted", "uuid": uuid})),
                Job::Looked => self.looked(),
                Job::Ask(question) => question(self),
            }
        }
    }

    fn step(&mut self, command: &Value) -> lumora_e2ee::Result<Value> {
        let now = u64::try_from(self.started.elapsed().as_millis()).unwrap_or(u64::MAX).saturating_add(1);
        let Self { folder, courier, number, device, .. } = self;
        pc::chat(folder, |store, trust| {
            let id = store.device().id;
            if *device != Some(id) {
                if device.replace(id).is_some() {
                    *courier = Courier::new();
                    *number += 1;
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
        // one word for each partner, however much came
        let new: BTreeSet<&str> = out["new"].as_array().into_iter().flatten().map(|m| text(m, "uuid")).collect();
        for uuid in new {
            client.fire(Event::Letter { uuid: uuid.to_string() });
        }
        for uuid in names(&out["check"]) {
            self.check(&client, uuid);
        }
        for (uuid, code) in out["failed"].as_object().into_iter().flatten() {
            let who = client.friend_name(uuid).unwrap_or_else(|| uuid.chars().take(8).collect());
            let why = code.as_str().and_then(|code| code_text(code, []));
            let error = why.unwrap_or_else(|| UiError { key: "chat.failed".into(), args: vec![who] });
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
        let said = command(json!({"do": "say", "text": "Hi", "quote": null, "forwarded": false})).unwrap();
        assert_eq!(said, json!({"do": "write", "kind": "text", "text": "Hi", "quote": null, "forwarded": false, "uuid": "a0"}));
        // an `id` that is there but null would not mean the whole chat to the core
        assert_eq!(command(json!({"do": "forget", "id": null})).unwrap(), json!({"do": "forget", "uuid": "a0"}));
        assert_eq!(command(json!({"do": "forget", "id": "b1"})).unwrap(), json!({"do": "forget", "id": "b1", "uuid": "a0"}));
        assert_eq!(command(json!({"do": "react", "id": "b1", "code": 3})).unwrap()["kind"], "react");
        for bad in [json!({"do": "pushed", "messages": []}), json!({"do": "trusted"}), json!({"do": "react", "id": "b1", "code": 300})] {
            assert!(command(bad).is_err());
        }
    }
}
