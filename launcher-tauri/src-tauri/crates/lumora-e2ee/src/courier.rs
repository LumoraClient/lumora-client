//! What a client has to tell the server, and when, so that the chats of this device work: get what waits, confirm it, bring
//! the group of a chat up to date and send what the player wrote. Launcher and game only carry the messages; the rules are
//! in `docs/social-e2ee/CHAT.md`.
//!
//! One request after the other. The server hands over an own entry before it answers, so after an answer the store is up to
//! date. When that is not certain, everything starts again with `mls.sync`: nothing is lost and nothing is sent twice.

use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

use base64::prelude::{Engine, BASE64_STANDARD as B64};
use serde::Serialize;
use serde_json::{json, Value};

use crate::chat::{Entry, EntryKind, Lists, Received, ServerGroup, Step};
use crate::content::MessageId;
use crate::history::{Hex, Message};
use crate::{Account, DeviceId, Error, Result, Store, Trust};

/// Entries are confirmed together.
const ACK_MS: u64 = 1000;
const RETRY_MS: u64 = 5000;
const LONGEST_MS: u64 = 60_000;
/// How long a partner without a device is left alone if the server does not tell of a new one.
const ALONE_MS: u64 = 10 * 60 * 1000;
/// Refusals of one chat after which it is not tried again at once.
const TRIES: u32 = 4;

/// Something for the server. The answer goes to [`Courier::answered`] with the same ID.
#[derive(Clone, PartialEq, Eq, Serialize)]
pub struct Request {
    /// 0: the answer says nothing.
    pub id: u64,
    pub body: Value,
}

/// Why the server refused something.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Refusal {
    pub code: String,
    /// Milliseconds
    pub retry_after: u64,
}

/// Why nothing can be sent in a chat right now.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Problem {
    /// The partner has no device for encrypted chats.
    NoDevice,
    /// The server has shown no identity of the partner yet.
    NoIdentity,
    /// The partner has another identity than before, and the player has not accepted it.
    Changed,
    /// The own identity is not certain, or this device is not part of it.
    Own,
}

#[derive(Default)]
pub struct Output {
    pub requests: Vec<Request>,
    /// Chats that look different now.
    pub chats: BTreeSet<Account>,
    /// New messages of partners, for notifications.
    pub new: Vec<Message>,
    /// Players whose device list is needed: ask the server, check it, and call [`Courier::trusted`].
    pub check: BTreeSet<Account>,
    /// The server does not take what the player wrote, with its code.
    pub failed: BTreeMap<Account, String>,
    /// Call [`Courier::step`] again at this time if nothing happens before.
    pub wake: Option<u64>,
}

enum Line {
    Off,
    /// Asks at this time for what waits.
    Sync(u64),
    Live,
}

enum Task {
    Sync,
    State(Account),
    Claim { partner: Account, asked: Vec<DeviceId>, then: Option<Value>, packages: Vec<Vec<u8>> },
    Change(Account, MessageId),
    Send(Account, MessageId),
}

#[derive(Default)]
struct Pause {
    until: u64,
    tries: u32,
    problem: Option<Problem>,
    /// Holds only as long as there are nothing but receipts to send.
    receipts: bool,
}

pub struct Courier {
    line: Line,
    asked: Option<(u64, Task)>,
    last: u64,
    /// What the server said about the group of a chat; gone as soon as it may be different.
    groups: HashMap<Account, ServerGroup>,
    /// The server had no package for these.
    bare: HashSet<DeviceId>,
    pauses: HashMap<Account, Pause>,
    entries: Vec<Entry>,
    /// The highest number that was handed over.
    seen: u64,
    acked: u64,
    ack_at: u64,
    out: Output,
}

impl Default for Courier {
    fn default() -> Self {
        Self::new()
    }
}

impl Courier {
    pub fn new() -> Self {
        Self {
            line: Line::Off,
            asked: None,
            last: 0,
            groups: HashMap::new(),
            bare: HashSet::new(),
            pauses: HashMap::new(),
            entries: vec![],
            seen: 0,
            acked: 0,
            ack_at: 0,
            out: Output::default(),
        }
    }

    /// `device.hello` was accepted on a new connection.
    pub fn connected(&mut self) {
        self.resync(0);
        self.pauses.clear();
    }

    pub fn disconnected(&mut self) {
        self.resync(0);
        self.line = Line::Off;
    }

    /// The device lists of this player are others now, or were accepted.
    pub fn trusted(&mut self, store: &mut Store, trust: &Trust, account: &Account) -> Result<()> {
        self.bare.clear();
        if *account == store.device().account {
            self.pauses.clear();
        } else {
            self.pauses.remove(account);
        }
        self.out.chats.insert(*account);
        self.out.chats.extend(store.review(&|account| trust.list(account).ok())?);
        Ok(())
    }

    /// Why nothing can be sent in this chat.
    pub fn problem(&self, partner: &Account) -> Option<Problem> {
        self.pauses.get(partner).and_then(|pause| pause.problem)
    }

    /// The player wants it now, so nothing waits for its time.
    pub fn hurry(&mut self, partner: &Account) {
        if self.pauses.get(partner).is_some_and(|pause| matches!(pause.problem, Some(Problem::NoDevice | Problem::NoIdentity))) {
            self.pauses.remove(partner);
            self.groups.remove(partner);
            self.bare.clear();
        }
    }

    /// The player changed something in this chat.
    pub(crate) fn touched(&mut self, partner: &Account) {
        self.out.chats.insert(*partner);
    }

    /// What there is to do after [`step`](Self::step) failed.
    pub(crate) fn interrupted(&mut self, now: u64) -> Output {
        self.out.requests.clear();
        // nothing else may come that would go on with what is left
        let again = (!matches!(self.line, Line::Off)).then_some(now + RETRY_MS);
        self.out.wake = self.wake(now).into_iter().chain(again).min();
        std::mem::take(&mut self.out)
    }

    /// `mls.entry` or `mls.changed`; everything else is passed over.
    pub fn pushed(&mut self, message: &Value) {
        match text(message, "op") {
            // until everything older is here, a new one would hide what is missing. `mls.sync` brings it as well
            "mls.entry" if matches!(self.line, Line::Live) => self.entry(message),
            "mls.changed" => {
                if let Some(partner) = hex(text(message, "uuid")) {
                    self.groups.remove(&partner);
                    self.bare.clear();
                    if self.pauses.get(&partner).is_some_and(|pause| matches!(pause.problem, None | Some(Problem::NoDevice))) {
                        self.pauses.remove(&partner);
                        self.out.chats.insert(partner);
                    }
                }
            }
            _ => {}
        }
    }

    fn entry(&mut self, value: &Value) {
        // one that is not readable is confirmed too, or it would come for ever
        self.seen = self.seen.max(number(value, "n"));
        if let Some(entry) = entry(value) {
            if entry.kind != EntryKind::Message {
                self.groups.remove(&entry.partner);
            }
            self.entries.push(entry);
        }
    }

    /// Everything has to be compared with the server before anything is sent.
    fn resync(&mut self, at: u64) {
        self.line = Line::Sync(at);
        self.asked = None;
        self.groups.clear();
        self.bare.clear();
        self.entries.clear();
        self.seen = 0;
        self.acked = 0;
        self.ack_at = 0;
    }

    /// The answer to a request; one that belongs to an older connection is passed over. If none came, it is a refusal without
    /// a code: then `mls.sync` shows what the server has.
    pub fn answered(&mut self, store: &mut Store, trust: &Trust, id: u64, answer: std::result::Result<Value, Refusal>, now: u64) -> Result<()> {
        if self.asked.as_ref().is_none_or(|(asked, _)| *asked != id) {
            return Ok(());
        }
        let Some((_, task)) = self.asked.take() else { return Ok(()) };
        let done = self.receive(store, trust).and_then(|()| self.done(store, trust, task, answer, now));
        self.unless_failed(done, now)
    }

    /// Does what can be done now, and gives back what has to be sent and shown.
    pub fn step(&mut self, store: &mut Store, trust: &Trust, now: u64) -> Result<Output> {
        let done = self.work(store, trust, now);
        self.unless_failed(done, now)?;
        self.acknowledge(now);
        self.out.wake = self.wake(now);
        Ok(std::mem::take(&mut self.out))
    }

    /// After an error of the store it is not certain what it has.
    fn unless_failed<T>(&mut self, done: Result<T>, now: u64) -> Result<T> {
        if done.is_err() && !matches!(self.line, Line::Off) {
            self.resync(now + RETRY_MS);
        }
        done
    }

    fn work(&mut self, store: &mut Store, trust: &Trust, now: u64) -> Result<()> {
        self.receive(store, trust)?;
        while self.asked.is_none() {
            match self.line {
                Line::Sync(at) if at <= now => self.ask(Task::Sync, json!({"op": "mls.sync"})),
                Line::Off | Line::Sync(_) => return Ok(()),
                Line::Live => {
                    let next = store.queued()?.into_iter().find(|chat| {
                        self.pauses.get(&chat.partner).is_none_or(|pause| pause.until <= now || pause.receipts && !chat.only_receipts)
                    });
                    let Some(chat) = next else { return Ok(()) };
                    self.send(store, trust, chat.partner, chat.only_receipts, now)?;
                }
            }
        }
        Ok(())
    }

    fn ask(&mut self, task: Task, body: Value) {
        self.last += 1;
        self.asked = Some((self.last, task));
        self.out.requests.push(Request { id: self.last, body });
    }

    fn acknowledge(&mut self, now: u64) {
        if self.seen > self.acked && self.ack_at <= now && self.entries.is_empty() {
            self.acked = self.seen;
            self.ack_at = now + ACK_MS;
            // before a request of this step: `mls.sync` goes on after what is confirmed
            self.out.requests.insert(0, Request { id: 0, body: json!({"op": "mls.ack", "n": self.acked}) });
        }
    }

    fn wake(&self, now: u64) -> Option<u64> {
        let line = match self.line {
            Line::Off => return None,
            Line::Sync(at) => (self.asked.is_none()).then_some(at),
            Line::Live => None,
        };
        let ack = (self.seen > self.acked).then_some(self.ack_at);
        let pauses = self.pauses.values().map(|pause| pause.until).filter(|until| *until > now && *until != u64::MAX);
        line.into_iter().chain(ack).chain(pauses).min().map(|at| at.max(now))
    }

    fn receive(&mut self, store: &mut Store, trust: &Trust) -> Result<()> {
        if self.entries.is_empty() {
            return Ok(());
        }
        let entries = std::mem::take(&mut self.entries);
        let Received { chats, lost, unknown, new, .. } = store.receive(&entries, &|account| trust.list(account).ok())?;
        self.out.chats.extend(chats);
        self.out.new.extend(new);
        self.out.check.extend(unknown);
        for (partner, group) in lost {
            self.groups.remove(&partner);
            self.out.requests.push(Request { id: 0, body: json!({"op": "mls.lost", "uuid": name(&partner), "group": B64.encode(group)}) });
        }
        Ok(())
    }

    fn done(&mut self, store: &mut Store, trust: &Trust, task: Task, answer: std::result::Result<Value, Refusal>, now: u64) -> Result<()> {
        match (task, answer) {
            (Task::Sync, Ok(page)) => {
                let entries = page.get("entries").and_then(Value::as_array).map(Vec::as_slice).unwrap_or_default();
                entries.iter().for_each(|value| self.entry(value));
                self.receive(store, trust)?;
                self.ack_at = 0;
                if page.get("more").and_then(Value::as_bool).unwrap_or(false) {
                    self.line = Line::Sync(if entries.is_empty() { now + ACK_MS } else { 0 });
                    return Ok(());
                }
                for (partner, id) in store.unanswered()? {
                    store.refused(&partner, &id)?;
                }
                self.line = Line::Live;
            }
            (Task::Sync, Err(refusal)) => self.resync(now + refusal.retry_after.max(RETRY_MS)),
            (Task::State(partner), Ok(state)) => match group(&state) {
                Some(mut group) => {
                    group.missing.retain(|id| !self.bare.contains(id));
                    self.groups.insert(partner, group);
                }
                None => self.pause(partner, now + LONGEST_MS, None),
            },
            (Task::Claim { partner, asked, then, mut packages }, Ok(answer)) => {
                let given = answer.get("packages").and_then(Value::as_array).map(Vec::as_slice).unwrap_or_default();
                let devices: HashSet<DeviceId> = given.iter().filter_map(|package| hex(text(package, "device"))).collect();
                self.bare.extend(asked.iter().filter(|id| !devices.contains(*id)));
                packages.extend(given.iter().filter_map(|package| B64.decode(text(package, "data")).ok()));
                match then {
                    Some(body) => {
                        let asked = ids(body.get("devices"));
                        self.ask(Task::Claim { partner, asked, then: None, packages }, body);
                    }
                    None => self.change(store, trust, partner, packages, now)?,
                }
            }
            (Task::Change(partner, _), Ok(_)) => {
                self.groups.remove(&partner);
            }
            (Task::Send(partner, _), Ok(_)) => {
                self.pauses.remove(&partner);
            }
            (Task::Change(partner, id), Err(refusal)) => {
                store.refused(&partner, &id)?;
                if refusal.code == "chat.invalid" {
                    // for the server other devices are in the group than in the tree: only a new one helps
                    store.abandon(&partner)?;
                    self.again(partner, now);
                } else {
                    self.refused(store, partner, None, refusal, now)?;
                }
            }
            (Task::Send(partner, id), Err(refusal)) => self.refused(store, partner, Some(id), refusal, now)?,
            (Task::State(partner) | Task::Claim { partner, .. }, Err(refusal)) => self.refused(store, partner, None, refusal, now)?,
        }
        Ok(())
    }

    fn refused(&mut self, store: &mut Store, partner: Account, message: Option<MessageId>, refusal: Refusal, now: u64) -> Result<()> {
        self.groups.remove(&partner);
        match refusal.code.as_str() {
            // everything that was missing has arrived before the refusal
            "chat.stale_epoch" | "chat.not_member" | "chat.rekey" => self.again(partner, now),
            // the server does not know this connection as the one of the device, or nobody knows what it did
            "" | "chat.sync_first" | "device.not_signed_in" => self.resync(now + RETRY_MS),
            code if code.starts_with("rate.") || refusal.retry_after > 0 => {
                self.pause(partner, now + refusal.retry_after.max(ACK_MS), None);
            }
            "server.internal" | "request.invalid" => self.pause(partner, now + RETRY_MS, None),
            _ => {
                let written = match message.filter(|_| refusal.code == "chat.invalid") {
                    Some(id) => {
                        store.failed(&id)?;
                        true
                    }
                    None => store.fail_all(&partner)?,
                };
                self.out.chats.insert(partner);
                if written {
                    self.out.failed.insert(partner, refusal.code);
                }
            }
        }
        Ok(())
    }

    /// Tries again at once, but not for ever.
    fn again(&mut self, partner: Account, now: u64) {
        self.groups.remove(&partner);
        let pause = self.pauses.entry(partner).or_default();
        pause.tries += 1;
        pause.until = if pause.tries < TRIES { now } else { now + (RETRY_MS << (pause.tries - TRIES).min(4)).min(LONGEST_MS) };
    }

    fn pause(&mut self, partner: Account, until: u64, problem: Option<Problem>) {
        let pause = self.pauses.entry(partner).or_default();
        if pause.problem != problem {
            self.out.chats.insert(partner);
        }
        *pause = Pause { until, tries: pause.tries, problem, receipts: false };
    }

    /// The next thing for a chat with something in its queue.
    fn send(&mut self, store: &mut Store, trust: &Trust, partner: Account, only_receipts: bool, now: u64) -> Result<()> {
        let me = store.device().account;
        let Some((mine, theirs)) = self.lists(trust, &me, &partner, now)? else { return Ok(()) };
        let lists = Lists { mine: &mine, partner: &theirs };
        let Some(server) = self.groups.get(&partner) else {
            self.ask(Task::State(partner), json!({"op": "mls.state", "uuid": name(&partner)}));
            return Ok(());
        };
        let step = match store.chat_step(&partner, lists, server) {
            Err(Error::NotTrusted) => {
                self.pause(partner, u64::MAX, Some(Problem::Own));
                return Ok(());
            }
            step => step?,
        };
        match step {
            Step::Ready => match store.seal(&partner, lists)? {
                Some(sealed) => self.ask(
                    Task::Send(partner, sealed.id),
                    json!({"op": "mls.send", "uuid": name(&partner), "id": B64.encode(sealed.id), "group": B64.encode(sealed.group),
                        "epoch": sealed.epoch, "data": B64.encode(&sealed.data)}),
                ),
                None => self.again(partner, now),
            },
            Step::Wait => {
                self.again(partner, now);
                if self.pauses.get(&partner).is_some_and(|pause| pause.tries >= TRIES) {
                    // the store and the server do not fit together, and no entry says why
                    self.resync(now + RETRY_MS);
                }
            }
            Step::Change { .. } | Step::Alone if only_receipts => {
                self.pause(partner, u64::MAX, None);
                self.pauses.entry(partner).or_default().receipts = true;
            }
            Step::Alone => self.pause(partner, now + ALONE_MS, Some(Problem::NoDevice)),
            Step::Change { claim } => {
                let claims = [(&me, &mine), (&partner, &theirs)].map(|(account, list)| {
                    let devices: Vec<DeviceId> = claim.iter().copied().filter(|id| list.device(id).is_some()).collect();
                    let body = json!({"op": "keys.claim", "uuid": name(account), "devices": devices.iter().map(name).collect::<Vec<_>>()});
                    (!devices.is_empty()).then_some((devices, body))
                });
                let mut claims = claims.into_iter().flatten();
                match claims.next() {
                    Some((asked, body)) => {
                        let then = claims.next().map(|(_, body)| body);
                        self.ask(Task::Claim { partner, asked, then, packages: vec![] }, body);
                    }
                    None => self.change(store, trust, partner, vec![], now)?,
                }
            }
        }
        Ok(())
    }

    /// The accepted devices of both, or the reason why there are none.
    fn lists(
        &mut self,
        trust: &Trust,
        me: &Account,
        partner: &Account,
        now: u64,
    ) -> Result<Option<(crate::DeviceList, crate::DeviceList)>> {
        // the other problems end with a decision of the player. Asking for an identity can also just have failed
        let mut until = u64::MAX;
        let problem = match (trust.list(me), trust.list(partner)) {
            (Ok(mine), Ok(theirs)) => return Ok(Some((mine, theirs))),
            (Err(Error::NotTrusted), _) => Problem::Own,
            (Ok(_), Err(Error::NotTrusted)) if trust.state(partner)?.is_some() => Problem::Changed,
            (Ok(_), Err(Error::NotTrusted)) => {
                self.out.check.insert(*partner);
                until = now + ALONE_MS;
                Problem::NoIdentity
            }
            (Err(error), _) | (_, Err(error)) => return Err(error),
        };
        self.pause(*partner, until, Some(problem));
        Ok(None)
    }

    fn change(&mut self, store: &mut Store, trust: &Trust, partner: Account, packages: Vec<Vec<u8>>, now: u64) -> Result<()> {
        let me = store.device().account;
        // it was told that something is different while the packages were on their way: then everything is looked at again
        let Some(server) = self.groups.get_mut(&partner) else { return Ok(()) };
        server.missing.retain(|id| !self.bare.contains(id));
        let server = server.clone();
        let Some((mine, theirs)) = self.lists(trust, &me, &partner, now)? else { return Ok(()) };
        let change = match store.chat_change(&partner, Lists { mine: &mine, partner: &theirs }, &server, &packages) {
            Err(Error::NotTrusted) => {
                self.pause(partner, now + ALONE_MS, Some(Problem::NoDevice));
                return Ok(());
            }
            // the packages were not good enough, or something is different by now
            Err(Error::Invalid) => {
                self.again(partner, now);
                return Ok(());
            }
            change => change?,
        };
        // without a change everything that is missing has no package that can be used
        let Some(change) = change else {
            if let Some(server) = self.groups.get_mut(&partner) {
                self.bare.extend(server.missing.drain(..));
            }
            return Ok(());
        };
        let mut body = json!({"uuid": name(&partner), "id": B64.encode(change.id), "group": B64.encode(change.group)});
        let names = |ids: &[DeviceId]| ids.iter().map(name).collect::<Vec<_>>();
        if let Some(welcome) = &change.welcome {
            body["welcome"] = B64.encode(welcome).into();
        }
        if let Some(commit) = &change.commit {
            body["op"] = "mls.commit".into();
            body["epoch"] = change.epoch.into();
            body["commit"] = B64.encode(commit).into();
            body["add"] = names(&change.add).into();
            body["remove"] = names(&change.remove).into();
        } else {
            body["op"] = "mls.create".into();
            body["replaces"] = server.group.map(|group| B64.encode(group)).into();
            body["members"] = names(&[&[store.device().id][..], &change.add].concat()).into();
        }
        self.ask(Task::Change(partner, change.id), body);
        Ok(())
    }
}

// ---- reading what the server sends

pub(crate) fn name(id: &[u8; 16]) -> String {
    Hex(id).to_string()
}

pub(crate) fn text<'a>(value: &'a Value, key: &str) -> &'a str {
    value.get(key).and_then(Value::as_str).unwrap_or_default()
}

fn number(value: &Value, key: &str) -> u64 {
    value.get(key).and_then(Value::as_u64).unwrap_or_default()
}

pub(crate) fn hex(text: &str) -> Option<[u8; 16]> {
    let digit = |byte: u8| char::from(byte).to_digit(16).filter(|_| !byte.is_ascii_uppercase()).map(|digit| digit as u8);
    let bytes: Option<Vec<u8>> = text.as_bytes().chunks(2).map(|pair| Some(digit(pair[0])? << 4 | digit(*pair.get(1)?)?)).collect();
    bytes?.try_into().ok()
}

fn blob<const N: usize>(value: &Value, key: &str) -> Option<[u8; N]> {
    B64.decode(text(value, key)).ok()?.try_into().ok()
}

fn ids(value: Option<&Value>) -> Vec<DeviceId> {
    value.and_then(Value::as_array).into_iter().flatten().filter_map(|id| hex(id.as_str()?)).collect()
}

fn entry(value: &Value) -> Option<Entry> {
    Some(Entry {
        n: number(value, "n"),
        partner: hex(text(value, "uuid"))?,
        group: blob(value, "group")?,
        kind: match text(value, "kind") {
            "message" => EntryKind::Message,
            "commit" => EntryKind::Commit,
            "welcome" => EntryKind::Welcome,
            _ => return None,
        },
        id: blob(value, "id")?,
        // what does not fit into the database would be an error of the disk
        at: number(value, "at").min(i64::MAX as u64),
        data: match value.get("data") {
            None | Some(Value::Null) => None,
            Some(data) => Some(B64.decode(data.as_str()?).ok()?),
        },
    })
}

fn group(value: &Value) -> Option<ServerGroup> {
    let group = match value.get("group") {
        None | Some(Value::Null) => None,
        Some(_) => Some(blob(value, "group")?),
    };
    Some(ServerGroup { group, epoch: number(value, "epoch"), members: ids(value.get("members")), missing: ids(value.get("missing")) })
}
