//! What a client has to tell the server, and when, so that the chats of this device work: get what waits, confirm it, bring
//! the group of a chat up to date and send what the player wrote. Launcher and game only carry the messages; the rules are
//! in `docs/social-e2ee/CHAT.md` and `GROUPS.md`.
//!
//! One request after the other. The server hands over an own entry before it answers, so after an answer the store is up to
//! date. When that is not certain, everything starts again with `mls.sync`: nothing is lost and nothing is sent twice.

use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

use base64::prelude::{Engine, BASE64_STANDARD as B64};
use serde::Serialize;
use serde_json::{json, Value};

use crate::chat::{Entry, EntryKind, Lists, Queued, Received, ServerGroup, Step};
use crate::content::{Content, MessageId};
use crate::file::MAX_FILES;
use crate::history::{Hex, Message};
use crate::roster::{ChatId, Edit, Info, LinkKey, Role, OWNER};
use crate::{Account, DeviceId, DeviceList, Error, Link, Result, Store, Trust};

/// Entries are confirmed together.
const ACK_MS: u64 = 1000;
const RETRY_MS: u64 = 5000;
const LONGEST_MS: u64 = 60_000;
/// How long a partner without a device is left alone if the server does not tell of a new one.
const ALONE_MS: u64 = 10 * 60 * 1000;
/// Refusals of one chat after which it is not tried again at once.
const TRIES: u32 = 4;
/// Packages the server gives out in one answer.
const CLAIM: usize = 100;
/// Devices let in with one commit: with more it could get longer than [`MAX_GROUP_HANDSHAKE`](crate::MAX_GROUP_HANDSHAKE).
/// The others come with the next one.
pub const MAX_ADDED: usize = 400;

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
    /// Another member has to let this device into the group first.
    Outside,
    /// The partner has no device for encrypted chats.
    NoDevice,
    /// The server has shown no identity of the partner yet.
    NoIdentity,
    /// The partner has another identity than before, and the player has not accepted it.
    Changed,
    /// The own identity is not certain, or this device is not part of it.
    Own,
}

impl Problem {
    fn code(self) -> &'static str {
        match self {
            Self::Outside => "chat.outside",
            Self::NoDevice => "chat.no_device",
            Self::NoIdentity => "chat.no_identity",
            Self::Changed => "chat.keys_changed",
            Self::Own => "chat.own_keys",
        }
    }
}

/// What became of something the player wanted to change in a group.
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct Done {
    /// The number the player got for it.
    pub wish: u64,
    /// Why it was not possible.
    pub error: Option<String>,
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
    pub done: Vec<Done>,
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
    Claim { partner: Account, asked: Vec<DeviceId>, then: Vec<Value>, packages: Vec<Vec<u8>> },
    /// With the wish that is in it.
    Change(Account, MessageId, Option<u64>),
    Send(Account, MessageId),
}

#[derive(Default)]
struct Pause {
    until: u64,
    tries: u32,
    problem: Option<Problem>,
    /// In a group: the players it is about.
    who: Vec<Account>,
    /// Holds only as long as there are nothing but receipts to send.
    receipts: bool,
}

/// Something the player wants to change in a group.
struct Wish {
    id: u64,
    chat: ChatId,
    /// None: the group itself.
    edit: Option<Edit>,
    /// What the server has to know of it.
    act: Value,
    /// The code of a new link.
    code: Option<String>,
}

/// What the server said about a chat.
struct Known {
    group: ServerGroup,
    /// Generation and number of the device lists the players of a group have now.
    lists: Vec<(Account, u32, u64)>,
}

pub struct Courier {
    line: Line,
    asked: Option<(u64, Task)>,
    last: u64,
    /// What the server said about the group of a chat; gone as soon as it may be different.
    groups: HashMap<Account, Known>,
    /// The groups the player is in; None: the server has not said it yet.
    there: Option<BTreeSet<ChatId>>,
    /// The store does not know that yet.
    moved: bool,
    wishes: Vec<Wish>,
    /// Groups in which something has to be done that no player waits for.
    tidy: BTreeSet<ChatId>,
    /// Players whose list was asked for, and until when that is enough.
    checking: HashMap<Account, u64>,
    /// The server had no package for these.
    bare: HashSet<DeviceId>,
    pauses: HashMap<Account, Pause>,
    /// Files of deleted messages, for the server to delete as well. Not on the disk: one it never hears of ends by itself.
    dropping: Vec<Value>,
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
            there: None,
            moved: false,
            wishes: vec![],
            tidy: BTreeSet::new(),
            checking: HashMap::new(),
            bare: HashSet::new(),
            pauses: HashMap::new(),
            dropping: vec![],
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
        self.checking.clear();
    }

    /// The encrypted groups the player is in, right after [`connected`](Self::connected).
    pub fn groups(&mut self, there: impl IntoIterator<Item = ChatId>) {
        self.there = Some(there.into_iter().collect());
        self.moved = true;
    }

    pub fn disconnected(&mut self) {
        self.resync(0);
        self.line = Line::Off;
    }

    /// The device lists of this player are others now, or were accepted.
    pub fn trusted(&mut self, store: &mut Store, trust: &Trust, account: &Account) -> Result<()> {
        self.bare.clear();
        self.checking.remove(account);
        if *account == store.device().account {
            self.pauses.clear();
        } else {
            self.pauses.remove(account);
            // a group goes on when nobody is left it waits for
            for (chat, pause) in &mut self.pauses {
                let before = pause.who.len();
                pause.who.retain(|who| who != account);
                if pause.who.len() < before {
                    self.out.chats.insert(*chat);
                }
            }
            self.pauses.retain(|_, pause| !pause.who.is_empty() || !matches!(pause.problem, Some(Problem::Changed | Problem::NoIdentity)));
        }
        self.out.chats.insert(*account);
        self.out.chats.extend(store.review(&|account| trust.list(account).ok())?);
        Ok(())
    }

    /// Why nothing can be sent in this chat.
    pub fn problem(&self, partner: &Account) -> Option<Problem> {
        self.pauses.get(partner).and_then(|pause| pause.problem)
    }

    /// Whether the server counts the player as a member of the group.
    pub fn is_in(&self, chat: &ChatId) -> bool {
        self.there.as_ref().is_some_and(|there| there.contains(chat))
    }

    /// In a group: the players the problem is about.
    pub fn troublemakers(&self, chat: &ChatId) -> &[Account] {
        self.pauses.get(chat).map_or(&[], |pause| &pause.who)
    }

    /// Makes a new group. Like every wish it is only true once [`Output::done`] says so.
    pub fn found(&mut self, store: &mut Store, info: Info) -> Result<(ChatId, u64)> {
        let chat = store.found(info)?;
        Ok((chat, self.wish(chat, None, Value::Null, None)))
    }

    /// Changes something in a group.
    pub fn edit(&mut self, chat: &ChatId, edit: Edit) -> u64 {
        let act = match &edit {
            Edit::Info(_) => json!({"info": true}),
            Edit::Invite(account) => json!({"invite": name(account)}),
            Edit::Assign { account, role: OWNER } => json!({"owner": name(account)}),
            Edit::Assign { account, role } => json!({"role": {"uuid": name(account), "role": role}}),
            Edit::DropLink(id) => json!({"unlink": name(id)}),
            // known when the change is made
            Edit::SaveRole { .. } | Edit::DropRole(_) | Edit::AddLink(_) => Value::Null,
        };
        self.wish(*chat, Some(edit), act, None)
    }

    /// Makes a link into a group. `until`: milliseconds since 1970; `uses`: 0 for any number.
    pub fn link(&mut self, store: &Store, chat: &ChatId, uses: u32, until: u64) -> Result<u64> {
        let link = Link::create()?;
        let LinkKey { id, key } = link.key();
        let roster = store.roster(chat)?.ok_or(Error::Invalid)?;
        let data = B64.encode(link.seal(chat, &roster.info)?);
        let act = json!({"link": {"id": name(&id), "data": data, "uses": uses, "until": until}});
        Ok(self.wish(*chat, Some(Edit::AddLink(LinkKey { id, key })), act, Some(link.text())))
    }

    fn wish(&mut self, chat: ChatId, edit: Option<Edit>, act: Value, code: Option<String>) -> u64 {
        self.last += 1;
        self.wishes.push(Wish { id: self.last, chat, edit, act, code });
        // what the player wants is tried at once, except when the server asked for some time
        if self.pauses.get(&chat).is_some_and(|pause| pause.problem.is_some()) {
            self.pauses.remove(&chat);
            self.groups.remove(&chat);
        }
        self.last
    }

    /// A wish came true or cannot.
    fn finish(&mut self, store: &mut Store, id: u64, error: Option<&str>) -> Result<()> {
        let Some(at) = self.wishes.iter().position(|wish| wish.id == id) else { return Ok(()) };
        let Wish { chat, edit, code, .. } = self.wishes.remove(at);
        self.out.chats.insert(chat);
        self.out.done.push(Done { wish: id, error: error.map(Into::into) });
        match (edit, error) {
            // a group that nobody knows
            (None, Some(_)) => self.moved = true,
            (None, None) => {
                self.there.get_or_insert_default().insert(chat);
            }
            (Some(Edit::Invite(account)), None) => {
                // the server does not know what the group is called, so the friend learns it from here
                let name = store.roster(&chat)?.map(|roster| roster.info.name).ok_or(Error::Invalid)?;
                store.write(&account, Content::Invite { chat, name })?;
                self.hurry(&account);
                self.out.chats.insert(account);
            }
            (Some(Edit::AddLink(link)), None) => store.save_link(&chat, &link.id, code.as_deref().unwrap_or_default())?,
            _ => {}
        }
        Ok(())
    }

    /// None of the wishes in this group can come true now.
    fn refuse(&mut self, store: &mut Store, chat: &ChatId, error: &str) -> Result<()> {
        let wishes: Vec<_> = self.wishes.iter().filter(|wish| wish.chat == *chat).map(|wish| wish.id).collect();
        wishes.into_iter().try_for_each(|wish| self.finish(store, wish, Some(error)))
    }

    /// The player wants it now, so nothing waits for its time.
    pub fn hurry(&mut self, partner: &Account) {
        if self.pauses.get(partner).is_some_and(|pause| matches!(pause.problem, Some(Problem::NoDevice | Problem::NoIdentity))) {
            self.pauses.remove(partner);
            self.groups.remove(partner);
            self.bare.clear();
        }
    }

    /// Nobody needs these files any more.
    pub fn drop_files(&mut self, ids: impl IntoIterator<Item = [u8; 16]>) {
        self.dropping.extend(ids.into_iter().map(|id| Value::from(name(&id))));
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
                if let Some(partner) = hex(text(message, "uuid")).or_else(|| hex(text(message, "chat"))) {
                    self.groups.remove(&partner);
                    self.bare.clear();
                    // in a group the one it was about may not be there any more
                    let over = |pause: &Pause| matches!(pause.problem, None | Some(Problem::NoDevice | Problem::Outside)) || !pause.who.is_empty();
                    if self.pauses.get(&partner).is_some_and(over) {
                        self.pauses.remove(&partner);
                        self.out.chats.insert(partner);
                    }
                }
            }
            "mls.tidy" => {
                if let Some(chat) = hex(text(message, "chat")) {
                    self.groups.remove(&chat);
                    self.tidy.insert(chat);
                }
            }
            // the ID of an old group without encryption is shorter
            "group" => {
                if let Some(chat) = message.get("group").and_then(|group| hex(text(group, "id"))) {
                    self.moved |= self.there.get_or_insert_default().insert(chat);
                    self.out.chats.insert(chat);
                }
            }
            "group.removed" => {
                if let Some(chat) = hex(text(message, "id")) {
                    self.moved |= self.there.get_or_insert_default().remove(&chat);
                    self.out.chats.insert(chat);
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
                if self.problem(&entry.partner) == Some(Problem::Outside) {
                    self.pauses.remove(&entry.partner);
                }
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
        self.moved(store)?;
        if matches!(self.line, Line::Live) {
            for ids in std::mem::take(&mut self.dropping).chunks(MAX_FILES) {
                self.out.requests.push(Request { id: 0, body: json!({"op": "file.drop", "ids": ids}) });
            }
        }
        while self.asked.is_none() {
            match self.line {
                Line::Sync(at) if at <= now => self.ask(Task::Sync, json!({"op": "mls.sync"})),
                Line::Off | Line::Sync(_) => return Ok(()),
                Line::Live => {
                    let open = |chat: &Queued| {
                        self.pauses.get(&chat.partner).is_none_or(|pause| pause.until <= now || pause.receipts && !chat.only_receipts)
                    };
                    let groups = self.wishes.iter().map(|wish| wish.chat).chain(self.tidy.iter().copied());
                    let next = groups.map(|partner| Queued { partner, grouped: true, only_receipts: false }).find(open);
                    let next = match next {
                        None => store.queued()?.into_iter().find(open),
                        next => next,
                    };
                    let Some(chat) = next else { return Ok(()) };
                    self.send(store, trust, chat, now)?;
                    // a group that could not be made
                    self.moved(store)?;
                }
            }
        }
        Ok(())
    }

    /// The player is in other groups than before.
    fn moved(&mut self, store: &mut Store) -> Result<()> {
        if !self.moved {
            return Ok(());
        }
        let Some(there) = &self.there else {
            self.moved = false;
            return Ok(());
        };
        let founded = self.wishes.iter().filter(|wish| wish.edit.is_none()).map(|wish| wish.chat);
        let all: BTreeSet<ChatId> = there.iter().copied().chain(founded).collect();
        store.groups_are(&all.iter().copied().collect::<Vec<_>>())?;
        self.moved = false;
        self.tidy.retain(|chat| all.contains(chat));
        let over: BTreeSet<ChatId> = self.wishes.iter().map(|wish| wish.chat).filter(|chat| !all.contains(chat)).collect();
        over.iter().try_for_each(|chat| self.refuse(store, chat, "chat.not_member"))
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
        for (partner, grouped, group) in lost {
            self.groups.remove(&partner);
            let body = to(json!({"op": "mls.lost", "group": B64.encode(group)}), &partner, grouped);
            self.out.requests.push(Request { id: 0, body });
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
                Some(mut known) => {
                    known.group.missing.retain(|id| !self.bare.contains(id));
                    self.groups.insert(partner, known);
                }
                None => self.pause(partner, now + LONGEST_MS, None),
            },
            (Task::Claim { partner, asked, then, mut packages }, Ok(answer)) => {
                let given = answer.get("packages").and_then(Value::as_array).map(Vec::as_slice).unwrap_or_default();
                let devices: HashSet<DeviceId> = given.iter().filter_map(|package| hex(text(package, "device"))).collect();
                self.bare.extend(asked.iter().filter(|id| !devices.contains(*id)));
                packages.extend(given.iter().filter_map(|package| B64.decode(text(package, "data")).ok()));
                self.claim(store, trust, partner, then, packages, now)?;
            }
            (Task::Change(partner, _, wish), Ok(_)) => {
                self.groups.remove(&partner);
                if let Some(wish) = wish {
                    self.finish(store, wish, None)?;
                }
            }
            (Task::Send(partner, _), Ok(_)) => {
                self.pauses.remove(&partner);
            }
            (Task::Change(partner, id, _), Err(refusal)) => {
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
            // the player hears why. What is written there may still be right
            code if code != "server.internal" && self.wishes.iter().any(|wish| wish.chat == partner) => self.refuse(store, &partner, code)?,
            "server.internal" | "request.invalid" => self.pause(partner, now + RETRY_MS, None),
            _ => {
                self.tidy.remove(&partner);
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
        self.block(partner, until, problem, vec![]);
    }

    fn block(&mut self, partner: Account, until: u64, problem: Option<Problem>, who: Vec<Account>) {
        let pause = self.pauses.entry(partner).or_default();
        if pause.problem != problem || pause.who != who {
            self.out.chats.insert(partner);
        }
        *pause = Pause { until, tries: pause.tries, problem, who, receipts: false };
    }

    /// The next thing for a chat in which there is something to do.
    fn send(&mut self, store: &mut Store, trust: &Trust, chat: Queued, now: u64) -> Result<()> {
        self.next(store, trust, chat, now)?;
        // an identity that is asked for comes soon, everything else would take too long for the player
        match self.problem(&chat.partner).filter(|problem| *problem != Problem::NoIdentity) {
            Some(problem) if chat.grouped => {
                self.tidy.remove(&chat.partner);
                self.refuse(store, &chat.partner, problem.code())
            }
            _ => Ok(()),
        }
    }

    fn next(&mut self, store: &mut Store, trust: &Trust, chat: Queued, now: u64) -> Result<()> {
        let Queued { partner, grouped, only_receipts } = chat;
        let wish = self.wishes.iter().find(|wish| wish.chat == partner).map(|wish| (wish.id, wish.edit.clone()));
        let found = matches!(wish, Some((_, None)));
        if let Some((id, None)) = wish.as_ref().filter(|_| self.there.as_ref().is_some_and(|there| there.contains(&partner))) {
            // the answer was lost, but the group is there
            return self.finish(store, *id, None);
        }
        if found && !self.groups.contains_key(&partner) {
            // nobody knows it yet, only the own devices can be in it
            let me = store.device().clone();
            let Some((mine, _)) = self.lists(store, trust, &partner, true, now)? else { return Ok(()) };
            let missing = mine.devices.iter().map(|device| device.id).filter(|id| *id != me.id && !self.bare.contains(id)).collect();
            let group = ServerGroup { missing, players: vec![me.account], ..ServerGroup::default() };
            self.groups.insert(partner, Known { group, lists: vec![] });
        }
        if !self.groups.contains_key(&partner) {
            // nothing is asked for a player whose keys are not accepted
            if grouped || self.lists(store, trust, &partner, false, now)?.is_some() {
                self.ask(Task::State(partner), to(json!({"op": "mls.state"}), &partner, grouped));
            }
            return Ok(());
        }
        let Some((mine, others)) = self.lists(store, trust, &partner, grouped, now)? else { return Ok(()) };
        let lists = Lists { mine: &mine, others: &others };
        let Some(Known { group: server, .. }) = self.groups.get(&partner) else { return Ok(()) };
        if let Some((id, Some(edit))) = &wish {
            if store.roster(&partner)?.is_some() && !store.allows(&partner, server, edit)? {
                return self.finish(store, *id, Some("group.forbidden"));
            }
        }
        let step = match store.chat_step(&partner, lists, server, wish.is_some()) {
            Err(Error::NotTrusted) => {
                self.pause(partner, u64::MAX, Some(Problem::Own));
                return Ok(());
            }
            step => step?,
        };
        if step != Step::Wait && !matches!(step, Step::Change { .. }) && self.tidy.remove(&partner) {
            // somebody else has done it, or this device cannot
            return Ok(());
        }
        match step {
            Step::Ready => match store.seal(&partner, lists)? {
                Some(sealed) => {
                    let body = json!({"op": "mls.send", "id": B64.encode(sealed.id), "group": B64.encode(sealed.group),
                        "epoch": sealed.epoch, "data": B64.encode(&sealed.data), "proof": B64.encode(sealed.commitment)});
                    self.ask(Task::Send(partner, sealed.id), to(body, &partner, grouped));
                }
                None => self.again(partner, now),
            },
            Step::Outside => self.pause(partner, now + ALONE_MS, Some(Problem::Outside)),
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
                let body = |devices: &[DeviceId]| json!({"op": "keys.claim", "devices": devices.iter().map(name).collect::<Vec<_>>()});
                let claims = if grouped && !found {
                    claim[..claim.len().min(MAX_ADDED)].chunks(CLAIM).map(|devices| to(body(devices), &partner, true)).collect()
                } else {
                    let of = |list: &DeviceList| claim.iter().copied().filter(|id| list.device(id).is_some()).collect::<Vec<_>>();
                    let all = std::iter::once(&mine).chain(&others).map(|list| (list.account, of(list)));
                    all.filter(|(_, devices)| !devices.is_empty()).map(|(account, devices)| to(body(&devices), &account, false)).collect()
                };
                self.claim(store, trust, partner, claims, vec![], now)?;
            }
        }
        Ok(())
    }

    /// Asks for the packages of these requests, one after the other, and then makes the change.
    fn claim(&mut self, store: &mut Store, trust: &Trust, partner: Account, mut claims: Vec<Value>, packages: Vec<Vec<u8>>, now: u64) -> Result<()> {
        if claims.is_empty() {
            return self.change(store, trust, partner, packages, now);
        }
        let body = claims.remove(0);
        let asked = ids(body.get("devices"));
        self.ask(Task::Claim { partner, asked, then: claims, packages }, body);
        Ok(())
    }

    /// The device list of a player is needed. Asked only once: the answers come one after the other.
    fn check(&mut self, account: Account, now: u64) {
        if self.checking.get(&account).is_none_or(|until| *until <= now) {
            self.checking.insert(account, now + ALONE_MS);
            self.out.check.insert(account);
        }
    }

    /// The accepted devices of this player and of all others in the chat, or the reason why there are none.
    fn lists(
        &mut self,
        store: &Store,
        trust: &Trust,
        partner: &Account,
        grouped: bool,
        now: u64,
    ) -> Result<Option<(DeviceList, Vec<DeviceList>)>> {
        let me = &store.device().account;
        if grouped {
            return self.group_lists(store, trust, partner, now);
        }
        // the other problems end with a decision of the player. Asking for an identity can also just have failed
        let mut until = u64::MAX;
        let problem = match (trust.list(me), trust.list(partner)) {
            (Ok(mine), Ok(theirs)) => return Ok(Some((mine, vec![theirs]))),
            (Err(Error::NotTrusted), _) => Problem::Own,
            (Ok(_), Err(Error::NotTrusted)) if trust.state(partner)?.is_some() => Problem::Changed,
            (Ok(_), Err(Error::NotTrusted)) => {
                self.check(*partner, now);
                until = now + ALONE_MS;
                Problem::NoIdentity
            }
            (Err(error), _) | (_, Err(error)) => return Err(error),
        };
        self.pause(*partner, until, Some(problem));
        Ok(None)
    }

    fn group_lists(&mut self, store: &Store, trust: &Trust, chat: &ChatId, now: u64) -> Result<Option<(DeviceList, Vec<DeviceList>)>> {
        let me = &store.device().account;
        let mine = match trust.list(me) {
            Err(Error::NotTrusted) => {
                self.pause(*chat, u64::MAX, Some(Problem::Own));
                return Ok(None);
            }
            mine => mine?,
        };
        let roster = store.roster(chat)?;
        let known = self.groups.get(chat).map(|known| known.lists.as_slice()).unwrap_or_default();
        let (mut others, mut missing, mut changed) = (Vec::with_capacity(known.len()), vec![], vec![]);
        for (account, generation, number) in known.iter().filter(|(account, ..)| account != me) {
            match trust.list(account) {
                Ok(list) if (list.generation, list.number) >= (*generation, *number) => others.push(list),
                Ok(_) => missing.push(*account),
                Err(Error::NotTrusted) if trust.state(account)?.is_none() => missing.push(*account),
                // somebody who is not in the group yet can wait outside until another member accepts the keys
                Err(Error::NotTrusted) if roster.as_ref().is_some_and(|roster| !roster.has(account)) => {}
                Err(Error::NotTrusted) => changed.push(*account),
                Err(error) => return Err(error),
            }
        }
        if changed.is_empty() && missing.is_empty() {
            return Ok(Some((mine, others)));
        }
        missing.iter().for_each(|account| self.check(*account, now));
        if changed.is_empty() {
            self.block(*chat, now + ALONE_MS, Some(Problem::NoIdentity), missing);
        } else {
            self.block(*chat, u64::MAX, Some(Problem::Changed), changed);
        }
        Ok(None)
    }

    fn change(&mut self, store: &mut Store, trust: &Trust, partner: Account, packages: Vec<Vec<u8>>, now: u64) -> Result<()> {
        let grouped = store.grouped(&partner)?;
        // it was told that something is different while the packages were on their way: then everything is looked at again
        let Some(Known { group: server, .. }) = self.groups.get_mut(&partner) else { return Ok(()) };
        server.missing.retain(|id| !self.bare.contains(id));
        let server = server.clone();
        let Some((mine, others)) = self.lists(store, trust, &partner, grouped, now)? else { return Ok(()) };
        let wish = self.wishes.iter().find(|wish| wish.chat == partner);
        let (wish, edit, act) = wish.map_or((None, None, Value::Null), |wish| (Some(wish.id), wish.edit.clone(), wish.act.clone()));
        let change = match store.chat_change(&partner, Lists { mine: &mine, others: &others }, &server, &packages, edit.as_ref()) {
            Err(Error::NotTrusted) => {
                self.pause(partner, now + ALONE_MS, Some(Problem::NoDevice));
                return Ok(());
            }
            // the packages were not good enough, or something is different by now
            Err(Error::Invalid) => {
                self.again(partner, now);
                if self.pauses.get(&partner).is_some_and(|pause| pause.tries >= TRIES) {
                    self.refuse(store, &partner, "chat.invalid")?;
                }
                return Ok(());
            }
            change => change?,
        };
        // without a change everything that is missing has no package that can be used
        let Some(change) = change else {
            if let Some(known) = self.groups.get_mut(&partner) {
                self.bare.extend(known.group.missing.drain(..));
            }
            // it is like that already
            return wish.map_or(Ok(()), |wish| self.finish(store, wish, None));
        };
        let mut body = to(json!({"id": B64.encode(change.id), "group": B64.encode(change.group)}), &partner, grouped);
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
        if let Some((old, new)) = &change.rosters {
            let roles = |roles: &[Role]| json!({"roles": roles.iter().map(|role| [role.id, role.rights]).collect::<Vec<_>>()});
            match &edit {
                Some(_) if !change.edited => {}
                Some(Edit::SaveRole { .. } | Edit::DropRole(_)) => body["act"] = roles(&new.roles),
                Some(_) => body["act"] = act,
                None => {}
            }
            // the owner is not there any more: the server cannot know who follows
            if !new.owner().is_some_and(|owner| old.owner() == Some(owner)) && body.pointer("/act/owner").is_none() {
                body["owner"] = new.owner().map(name).into();
            }
        }
        let made = change.edited || matches!((wish, &edit), (Some(_), None));
        self.ask(Task::Change(partner, change.id, wish.filter(|_| made)), body);
        Ok(())
    }
}

/// Says which chat a request is about: the UUID of the other player, or the ID of a group.
fn to(mut body: Value, partner: &Account, grouped: bool) -> Value {
    body[if grouped { "chat" } else { "uuid" }] = name(partner).into();
    body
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
    let chat = hex(text(value, "chat"));
    Some(Entry {
        n: number(value, "n"),
        partner: chat.or_else(|| hex(text(value, "uuid")))?,
        grouped: chat.is_some(),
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
        proof: blob(value, "proof"),
    })
}

fn group(value: &Value) -> Option<Known> {
    let group = match value.get("group") {
        None | Some(Value::Null) => None,
        Some(_) => Some(blob(value, "group")?),
    };
    let list = |key: &str| value.get(key).and_then(Value::as_array).into_iter().flatten();
    // whoever has no identity has no devices either
    let lists = list("players").filter_map(|player| {
        let generation = u32::try_from(number(player, "generation")).ok().filter(|generation| *generation > 0)?;
        Some((hex(text(player, "uuid"))?, generation, number(player, "number")))
    });
    Some(Known {
        group: ServerGroup {
            group,
            epoch: number(value, "epoch"),
            members: ids(value.get("members")),
            missing: ids(value.get("missing")),
            players: list("players").filter_map(|player| hex(text(player, "uuid"))).collect(),
            invited: ids(value.get("invited")),
            joins: list("joins").filter_map(|join| Some((hex(text(join, "uuid"))?, blob(join, "sig")?))).collect(),
            links: value.get("links").filter(|links| links.is_array()).map(|links| ids(Some(links))),
        },
        lists: lists.collect(),
    })
}
