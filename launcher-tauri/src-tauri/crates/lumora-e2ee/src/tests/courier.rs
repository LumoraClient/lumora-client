//! The courier of several devices against a server that keeps to `docs/social-e2ee/CHAT.md`, also when connections break
//! at any moment.

use std::collections::{BTreeMap, BTreeSet, VecDeque};

use base64::prelude::{Engine, BASE64_STANDARD as B64};
use serde_json::{json, Value};

use super::{db_key, identity, ALICE, BOB};
use crate::history::Hex;
use crate::*;

pub(super) struct Client {
    pub account: Account,
    pub store: Store,
    pub trust: Trust,
    pub courier: Courier,
    /// What the server sent and the client has not read yet.
    pub inbox: VecDeque<Value>,
    live: bool,
    online: bool,
    pub failed: Vec<String>,
    pub done: Vec<Done>,
    check: BTreeSet<Account>,
    pub news: Vec<String>,
    wake: Option<u64>,
}

/// What the server knows of a chat.
#[derive(Default)]
pub(super) struct Chat {
    pub group: Value,
    pub epoch: u64,
    /// Whether it still has the group.
    pub members: BTreeMap<DeviceId, bool>,
    /// The rest only of groups.
    pub players: Vec<Account>,
    pub invited: Vec<Account>,
    pub joins: Vec<(Account, String)>,
    pub owner: Option<Account>,
    pub acts: Vec<Value>,
}

pub(super) struct Net {
    dir: tempfile::TempDir,
    pub clients: Vec<Client>,
    pub lists: BTreeMap<Account, DeviceList>,
    pub now: u64,
    n: u64,
    pub chats: BTreeMap<String, Chat>,
    /// What waits for each device.
    pub waiting: BTreeMap<DeviceId, Vec<Value>>,
    /// Every entry there ever was, with its data.
    pub sent: Vec<Value>,
    /// The other player of the chat a request is about.
    partner: Account,
    pub packages: BTreeMap<DeviceId, Vec<Vec<u8>>>,
    /// Files nobody needs any more.
    pub dropped: Vec<String>,
    /// Requests so far, without confirmations.
    pub requests: Vec<String>,
    /// The connection breaks before the answer to this one.
    pub cut: Option<usize>,
    /// The next request with this operation is refused.
    pub refuse: Option<(&'static str, &'static str)>,
}

pub(super) fn name(id: &[u8; 16]) -> String {
    Hex(id).to_string()
}

fn other(account: Account) -> Account {
    if account == ALICE { BOB } else { ALICE }
}

/// The chat of two players for the server.
fn pair(a: Account, b: Account) -> String {
    name(&a.min(b)) + &name(&a.max(b))
}

pub(super) fn words(text: &str) -> Content {
    Content::Text(Text { text: text.into(), ..Text::default() })
}

fn known(account: &Value) -> Option<Account> {
    account.as_str().and_then(crate::courier::hex)
}

fn no(code: &str) -> std::result::Result<Value, Refusal> {
    Err(Refusal { code: code.into(), retry_after: 0 })
}

impl Net {
    pub fn new(accounts: &[Account]) -> Self {
        let dir = tempfile::tempdir().unwrap();
        let mut net = Self {
            dir,
            clients: vec![],
            lists: BTreeMap::new(),
            now: 1_000_000,
            n: 1000,
            chats: BTreeMap::new(),
            waiting: BTreeMap::new(),
            sent: vec![],
            partner: BOB,
            packages: BTreeMap::new(),
            dropped: vec![],
            requests: vec![],
            cut: None,
            refuse: None,
        };
        for account in accounts {
            net.add(*account);
        }
        net.tell_lists();
        net
    }

    pub fn add(&mut self, account: Account) -> usize {
        let i = self.clients.len();
        let path = |kind: &str| self.dir.path().join(format!("{i}-{kind}.db"));
        let mut store = Store::create(&path("game"), &db_key(), &account).unwrap();
        let trust = Trust::create(&path("trust"), &db_key(), &account).unwrap();
        let device = Device::new([i as u8; 16], DeviceKind::Game, store.device().public, 1);
        let list = match self.lists.get(&account) {
            None => DeviceList::first(account, 1, identity(account[0]).public(), 1, vec![device]),
            Some(list) => list.next(2, [list.devices.clone(), vec![device]].concat()),
        };
        self.lists.insert(account, list.unwrap());
        self.packages.insert(store.device().id, store.key_packages(5).unwrap());
        self.clients.push(Client {
            account,
            store,
            trust,
            courier: Courier::new(),
            inbox: VecDeque::new(),
            live: false,
            online: false,
            done: vec![],
            failed: vec![],
            check: BTreeSet::new(),
            news: vec![],
            wake: None,
        });
        i
    }

    /// Everybody gets the newest lists, signed.
    pub fn tell_lists(&mut self) {
        for list in self.lists.values() {
            let by = identity(list.account[0]);
            let data = IdentityData { sig: by.sign_list(list).unwrap(), list: list.bytes(), blocked: vec![] };
            for client in &mut self.clients {
                client.trust.check(&list.account, &data).unwrap();
                client.courier.trusted(&mut client.store, &client.trust, &list.account).unwrap();
            }
        }
    }

    pub fn id(&self, i: usize) -> DeviceId {
        self.clients[i].store.device().id
    }

    pub fn deliver(&mut self, from: usize, chat: &Value, to: &BTreeSet<DeviceId>, entry: Value, data: &Value) -> u64 {
        self.n += 1;
        let writer = self.clients[from].account;
        let from = self.id(from);
        for client in &mut self.clients {
            let id = client.store.device().id;
            if to.contains(&id) {
                let mut entry = entry.clone();
                entry["n"] = self.n.into();
                entry["at"] = (self.n * 10).into();
                if chat.is_null() {
                    entry["uuid"] = name(if client.account == writer { &self.partner } else { &writer }).into();
                } else {
                    entry["chat"] = chat.clone();
                }
                if id != from {
                    entry["data"] = data.clone();
                }
                self.waiting.entry(id).or_default().push(entry.clone());
                if client.live {
                    entry["op"] = "mls.entry".into();
                    client.inbox.push_back(entry);
                }
            }
        }
        let mut entry = entry;
        entry["chat"] = chat.clone();
        entry["data"] = data.clone();
        self.sent.push(entry);
        self.n
    }

    /// Hands an entry to a device that should not get it.
    pub fn leak(&mut self, i: usize, mut entry: Value) {
        self.n += 1;
        entry["op"] = "mls.entry".into();
        entry["n"] = self.n.into();
        self.clients[i].inbox.push_back(entry);
    }

    fn server(&mut self, i: usize, o: &Value) -> std::result::Result<Value, Refusal> {
        let me = self.id(i);
        let ids = |key: &str| -> BTreeSet<DeviceId> {
            let known = self.lists.values().flat_map(|list| &list.devices).map(|device| device.id);
            known.filter(|id| o[key].as_array().is_some_and(|all| all.contains(&name(id).into()))).collect()
        };
        let op = o["op"].as_str().unwrap();
        if op != "mls.ack" {
            self.requests.push(op.into());
        }
        if let Some((_, code)) = self.refuse.take_if(|(refused, _)| *refused == op) {
            return no(code);
        }
        if op.starts_with("mls.") && !matches!(op, "mls.sync" | "mls.state") && !self.clients[i].live && op != "mls.ack" {
            return no("chat.sync_first");
        }
        // one of the two, or a group
        let account = self.clients[i].account;
        self.partner = known(&o["uuid"]).unwrap_or(other(account));
        let to = o["chat"].clone();
        let key = o["chat"].as_str().map_or_else(|| pair(account, self.partner), String::from);
        if !to.is_null() && op != "mls.create" && !self.chats.get(&key).is_some_and(|chat| chat.players.contains(&account)) {
            return no("chat.not_found");
        }
        let fresh = !self.chats.contains_key(&key);
        let chat = self.chats.entry(key.clone()).or_default();
        let current = o["group"] == chat.group && o["epoch"] == chat.epoch;
        match op {
            "mls.sync" => {
                let waiting = self.waiting.entry(me).or_default();
                let page: Vec<_> = waiting.iter().take(3).cloned().collect();
                let more = waiting.len() > page.len();
                self.clients[i].live = !more;
                return Ok(json!({"entries": page, "more": more}));
            }
            "mls.ack" => self.waiting.entry(me).or_default().retain(|entry| entry["n"].as_u64() > o["n"].as_u64()),
            "mls.state" => {
                let members: Vec<_> = chat.members.iter().filter(|(_, on)| **on).map(|(id, _)| name(id)).collect();
                let inside = |id: &DeviceId| chat.players.iter().any(|player| self.lists[player].device(id).is_some());
                let missing = self.packages.iter().filter(|(id, all)| {
                    !all.is_empty() && **id != me && !members.contains(&name(id)) && (to.is_null() || inside(id))
                });
                let missing: Vec<_> = missing.map(|(id, _)| name(id)).collect();
                let players: Vec<_> = chat.players.iter().map(|player| {
                    let list = &self.lists[player];
                    json!({"uuid": name(player), "generation": list.generation, "number": list.number})
                }).collect();
                let invited: Vec<_> = chat.invited.iter().map(name).collect();
                let joins: Vec<_> = chat.joins.iter().map(|(player, sig)| json!({"uuid": name(player), "sig": sig})).collect();
                return Ok(json!({"group": chat.group, "epoch": chat.epoch, "members": members, "missing": missing,
                    "players": players, "invited": invited, "joins": joins}));
            }
            "keys.claim" => {
                let wanted = ids("devices");
                let mut out = vec![];
                for (id, all) in &mut self.packages {
                    if wanted.contains(id) && !all.is_empty() {
                        out.push(json!({"device": name(id), "data": B64.encode(all.remove(0)), "lastResort": false}));
                    }
                }
                return Ok(json!({"packages": out}));
            }
            "mls.lost" => {
                if o["group"] == chat.group {
                    chat.members.insert(me, false);
                    let of = |entry: &Value| entry.get("chat").unwrap_or(&Value::Null) == &to;
                    self.waiting.entry(me).or_default().retain(|entry| !of(entry));
                }
            }
            "mls.create" => {
                if o["replaces"] != chat.group || !to.is_null() && chat.members.values().any(|on| *on) {
                    return no("chat.stale_epoch");
                }
                let members = ids("members");
                assert!(members.contains(&me));
                (chat.group, chat.epoch) = (o["group"].clone(), 1);
                chat.members = members.iter().map(|id| (*id, true)).collect();
                if fresh && !to.is_null() {
                    (chat.players, chat.owner) = (vec![account], Some(account));
                    self.tell(account, json!({"op": "group", "group": {"id": to}}));
                } else if let Some(owner) = known(&o["owner"]) {
                    assert!(chat.owner.is_none());
                    chat.owner = Some(owner);
                }
                let entry = json!({"group": o["group"], "epoch": 1, "kind": "welcome", "id": o["id"]});
                return Ok(json!({"n": self.deliver(i, &to, &members, entry, &o["welcome"])}));
            }
            "mls.commit" | "mls.send" if !current => return no("chat.stale_epoch"),
            "mls.commit" | "mls.send" if chat.members.get(&me) != Some(&true) => return no("chat.not_member"),
            "mls.commit" => {
                let (add, remove) = (ids("add"), ids("remove"));
                chat.members.retain(|id, _| !remove.contains(id));
                let all = chat.members.iter().filter(|(_, on)| **on).map(|(id, _)| *id).collect();
                chat.epoch += 1;
                chat.members.extend(add.iter().map(|id| (*id, true)));
                // who is in it needs no proof any more
                let inside = |player: &Account| self.lists[player].devices.iter().any(|device| add.contains(&device.id));
                chat.joins.retain(|(player, _)| !inside(player));
                if let Some(owner) = known(&o["owner"]) {
                    assert!(chat.owner.is_none());
                    chat.owner = Some(owner);
                }
                if let Some(act) = o.get("act") {
                    chat.invited.extend(known(&act["invite"]));
                    chat.owner = known(&act["owner"]).or(chat.owner);
                    chat.acts.push(act.clone());
                }
                let entry = json!({"group": o["group"], "epoch": o["epoch"], "kind": "commit", "id": o["id"]});
                let n = self.deliver(i, &to, &all, entry, &o["commit"]);
                if !add.is_empty() {
                    let entry = json!({"group": o["group"], "epoch": o["epoch"].as_u64().unwrap() + 1, "kind": "welcome", "id": o["id"]});
                    self.deliver(i, &to, &add, entry, &o["welcome"]);
                }
                return Ok(json!({"n": n}));
            }
            "mls.send" => {
                if chat.members.values().any(|on| !on) {
                    return no("chat.rekey");
                }
                let all = chat.members.keys().copied().collect();
                let proof = [B64.decode(o["proof"].as_str().unwrap()).unwrap(), vec![0x5a; 32]].concat();
                assert_eq!(proof.len(), 64);
                let proof = B64.encode(proof);
                let entry = json!({"group": o["group"], "epoch": o["epoch"], "kind": "message", "id": o["id"], "proof": proof});
                return Ok(json!({"n": self.deliver(i, &to, &all, entry, &o["data"])}));
            }
            "file.drop" => self.dropped.extend(o["ids"].as_array().unwrap().iter().map(|id| id.as_str().unwrap().to_string())),
            _ => panic!("{op}"),
        }
        Ok(json!({}))
    }

    /// Not about a message.
    pub fn tell(&mut self, account: Account, message: Value) {
        for client in self.clients.iter_mut().filter(|client| client.online && client.account == account) {
            client.inbox.push_back(message.clone());
        }
    }

    pub fn connect(&mut self, i: usize) {
        let account = self.clients[i].account;
        let groups: Vec<_> = self.chats.iter().filter(|(_, chat)| chat.players.contains(&account)).filter_map(|(id, _)| crate::courier::hex(id)).collect();
        let client = &mut self.clients[i];
        client.online = true;
        client.courier.connected();
        client.courier.groups(groups);
    }

    pub fn cut(&mut self, i: usize) {
        let client = &mut self.clients[i];
        (client.live, client.online) = (false, false);
        client.inbox.clear();
        client.courier.disconnected();
    }

    /// Until nobody has anything to say. Whoever loses the connection comes back.
    pub fn run(&mut self) {
        for round in 0.. {
            assert!(round < 500, "no end: {:?}", &self.requests[self.requests.len().saturating_sub(20)..]);
            let mut quiet = true;
            for i in 0..self.clients.len() {
                let now = self.now;
                let client = &mut self.clients[i];
                while let Some(message) = client.inbox.pop_front() {
                    client.courier.pushed(&message);
                }
                let out = client.courier.step(&mut client.store, &client.trust, now).unwrap();
                client.failed.extend(out.failed.into_values());
                client.check.extend(out.check);
                client.done.extend(out.done);
                client.news.extend(out.new.into_iter().filter_map(|message| message.text));
                client.wake = out.wake;
                for request in out.requests {
                    quiet = false;
                    let answer = self.server(i, &request.body);
                    if request.body["op"] != "mls.ack" && self.cut == Some(self.requests.len()) {
                        self.cut = None;
                        self.cut(i);
                        self.connect(i);
                        break;
                    }
                    let client = &mut self.clients[i];
                    // what was sent before the answer is read before it
                    while let Some(message) = client.inbox.pop_front() {
                        client.courier.pushed(&message);
                    }
                    if request.id != 0 {
                        client.courier.answered(&mut client.store, &client.trust, request.id, answer, now).unwrap();
                    }
                }
            }
            if quiet {
                return;
            }
            self.now += 10;
        }
    }

    fn write(&mut self, i: usize, content: Content) -> MessageId {
        let client = &mut self.clients[i];
        client.store.write(&other(client.account), content).unwrap()
    }

    fn texts(&self, i: usize) -> Vec<String> {
        let client = &self.clients[i];
        let all = client.store.messages(&other(client.account), i64::MAX, 100).unwrap();
        all.into_iter().map(|m| format!("{}{}", if m.state == Delivery::Sent { "" } else { "?" }, m.text.unwrap_or_default())).collect()
    }

    fn problem(&self, i: usize) -> Option<Problem> {
        self.clients[i].courier.problem(&other(self.clients[i].account))
    }
}

/// Two devices of Alice and one of Bob; some of it is written while the others are away.
fn conversation(cut: Option<usize>) -> Net {
    let mut net = Net::new(&[ALICE, ALICE, BOB]);
    net.cut = cut;
    net.connect(0);
    net.connect(2);
    net.write(0, words("a1"));
    net.write(0, words("a2"));
    net.run();
    let b1 = net.write(2, words("b1"));
    net.write(0, words("a3"));
    net.run();
    net.write(2, Content::Edit { target: b1, text: "b1!".into() }); // only what has arrived can be changed
    net.connect(1);
    net.write(1, words("c1"));
    net.write(1, words("c2"));
    net.run();
    net
}

#[test]
fn everybody_reads_the_same() {
    let net = conversation(None);
    assert_eq!(net.texts(0), net.texts(2));
    assert_eq!(net.texts(1), net.texts(2), "it was a member from the beginning");
    assert_eq!(net.texts(0).len(), 6);
    assert_eq!(net.clients[2].news, ["a1", "a2", "a3", "c1", "c2"]);
    assert!(net.clients.iter().all(|client| client.failed.is_empty() && client.check.is_empty()));
    // one group for all of it, and no question that is not needed
    let count = |op: &str| net.requests.iter().filter(|request| *request == op).count();
    assert_eq!((count("mls.create"), count("mls.commit"), count("mls.send")), (1, 0, 7));
    assert!(count("mls.state") <= 4, "{:?}", net.requests);
}

/// Wherever the connection breaks: nothing is lost, nothing is there twice, everybody has the same order.
#[test]
fn a_broken_connection_changes_nothing() {
    let all = conversation(None).requests.len();
    assert!(all > 12);
    let mut expected = conversation(None).texts(0);
    expected.sort();
    for cut in 1..=all {
        let net = conversation(Some(cut));
        assert_eq!(net.cut, None);
        for i in 0..3 {
            assert_eq!(net.texts(i), net.texts(0), "device {i}, broken at {cut}");
        }
        let mut texts = net.texts(0);
        texts.sort();
        assert_eq!(texts, expected, "broken at {cut}: {:?}", net.requests);
    }
}

#[test]
fn two_write_at_the_same_time() {
    let mut net = Net::new(&[ALICE, BOB]);
    for i in 0..2 {
        net.connect(i);
    }
    for round in 0..3 {
        for i in 0..2 {
            net.write(i, words(&format!("{i}/{round}")));
        }
        net.run();
    }
    assert_eq!(net.texts(0), net.texts(1));
    assert_eq!(net.texts(0).len(), 6);
}

#[test]
fn whoever_lost_the_group_comes_back() {
    let mut net = Net::new(&[ALICE, BOB]);
    net.connect(0);
    net.connect(1);
    net.write(0, words("one"));
    net.run();
    // the server has another group than everybody else
    net.chats.values_mut().next().unwrap().group = Value::from(B64.encode([7; 32]));
    net.write(0, words("two"));
    net.run();
    assert_eq!(net.texts(1), ["one", "two"]);
    net.clients[1].store.abandon(&ALICE).unwrap();
    net.write(0, words("three"));
    net.run();
    assert_eq!(net.texts(1), ["one", "two", ""]);
    assert!(net.requests.contains(&"mls.lost".into()));
    net.write(0, words("four"));
    net.run();
    assert_eq!(net.texts(1), ["one", "two", "", "four"]);
    // the one who lost it writes first
    net.clients[1].store.abandon(&ALICE).unwrap();
    net.write(1, words("five"));
    net.run();
    assert_eq!(net.texts(0), ["one", "two", "three", "four", "five"]);
}

#[test]
fn says_why_nothing_goes_out() {
    let mut net = Net::new(&[ALICE, BOB]);
    let packages = std::mem::take(&mut net.packages);
    net.connect(0);
    net.connect(1);
    net.write(0, words("one"));
    net.run();
    assert_eq!((net.problem(0), net.texts(0)), (Some(Problem::NoDevice), vec!["?one".to_string()]));
    let requests = net.requests.len();
    net.now += 1000;
    net.run();
    assert_eq!(net.requests.len(), requests, "does not ask all the time");
    net.packages = packages;
    net.clients[0].courier.pushed(&json!({"op": "mls.changed", "uuid": name(&BOB)}));
    net.run();
    assert_eq!((net.problem(0), net.texts(1)), (None, vec!["one".to_string()]));

    // Bob has another identity: nothing goes out until Alice accepts it
    let old = net.lists[&BOB].clone();
    let list = DeviceList::first(BOB, 2, identity(99).public(), 5, old.devices.clone()).unwrap();
    let data = IdentityData { sig: identity(99).sign_list(&list).unwrap(), list: list.bytes(), blocked: vec![] };
    let alice = &mut net.clients[0];
    assert_eq!(alice.trust.check(&BOB, &data).unwrap(), Verdict::Changed { was_verified: false });
    alice.courier.trusted(&mut alice.store, &alice.trust, &BOB).unwrap();
    net.write(0, words("two"));
    net.run();
    assert_eq!((net.problem(0), net.texts(1).len()), (Some(Problem::Changed), 1));
    let alice = &mut net.clients[0];
    alice.trust.accept(&BOB).unwrap();
    alice.courier.trusted(&mut alice.store, &alice.trust, &BOB).unwrap();
    net.run();
    assert_eq!((net.problem(0), net.texts(1)), (None, vec!["one".to_string(), "two".to_string()]));
}

#[test]
fn refusals() {
    let mut net = Net::new(&[ALICE, BOB]);
    net.connect(0);
    net.connect(1);
    net.write(0, words("one"));
    net.run();
    for code in ["chat.stale_epoch", "chat.rekey", "chat.not_member"] {
        net.refuse = Some(("mls.send", code));
        net.write(0, words(code));
        net.run();
        assert_eq!(net.texts(1).last().unwrap(), code);
    }
    // these have to wait, but nothing is given up
    for code in ["server.internal", "rate.changes", "chat.sync_first"] {
        net.refuse = Some(("mls.send", code));
        net.write(0, words(code));
        net.run();
        assert_eq!(net.texts(0).last().unwrap(), &format!("?{code}"));
        for _ in 0..3 {
            net.now = net.clients[0].wake.unwrap_or(net.now);
            net.run();
        }
        assert_eq!(net.texts(1).last().unwrap(), code, "comes back by itself");
    }
    assert!(net.clients[0].failed.is_empty());
    net.refuse = Some(("mls.send", "msg.friends_only"));
    net.write(0, words("x"));
    let last = net.write(0, words("y"));
    net.run();
    assert_eq!(net.clients[0].failed, ["msg.friends_only"]);
    assert!(net.clients[0].store.queued().unwrap().is_empty());
    assert!(net.clients[0].store.message(&BOB, &last).unwrap().unwrap().state == Delivery::Failed);
    // nobody hears of a receipt that could not be sent
    net.write(1, words("z"));
    net.run();
    net.refuse = Some(("mls.send", "msg.friends_only"));
    net.clients[0].store.read(&BOB, true).unwrap();
    net.run();
    assert_eq!(net.clients[0].failed.len(), 1);
    // a commit the server does not understand leads to a new group
    net.add(BOB);
    net.tell_lists();
    net.clients[0].courier.pushed(&json!({"op": "mls.changed", "uuid": name(&BOB)}));
    net.refuse = Some(("mls.commit", "chat.invalid"));
    net.connect(2);
    net.write(0, words("again"));
    net.run();
    assert_eq!((net.texts(1).last().unwrap().as_str(), net.texts(2).last().unwrap().as_str()), ("again", "again"));
}

/// Whatever a server sends: no panic, and what is right afterwards still works.
#[test]
fn nonsense_from_the_server() {
    let mut net = Net::new(&[ALICE, BOB]);
    net.connect(0);
    net.connect(1);
    net.write(0, words("one"));
    net.run();
    let group = net.chats.values().next().unwrap().group.clone();
    let nonsense = [
        json!(null),
        json!([]),
        json!({"op": "mls.entry"}),
        json!({"op": "mls.entry", "n": -1, "uuid": 5}),
        json!({"op": "mls.entry", "n": net.n, "uuid": name(&BOB), "group": "", "kind": "message", "id": "", "data": 1}),
        json!({"op": "mls.entry", "n": net.n + 1, "at": u64::MAX, "uuid": "é".repeat(16), "group": group, "kind": "x"}),
        json!({"op": "mls.changed", "uuid": "b0"}),
    ];
    for message in &nonsense {
        net.clients[0].courier.pushed(message);
    }
    net.run();
    for answer in [json!(null), json!({"group": 5}), json!({"members": 3, "missing": ["x"], "epoch": "1"})] {
        let client = &mut net.clients[0];
        client.store.write(&BOB, words("x")).unwrap();
        client.courier.pushed(&json!({"op": "mls.changed", "uuid": name(&BOB)}));
        let out = client.courier.step(&mut client.store, &client.trust, net.now).unwrap();
        let id = out.requests.iter().map(|request| request.id).max().unwrap();
        client.courier.answered(&mut client.store, &client.trust, id, Ok(answer), net.now).unwrap();
        net.cut(0);
        net.connect(0);
        net.run();
    }
    assert_eq!(net.texts(1).len(), 4);
    assert_eq!(net.texts(0), net.texts(1));
}

/// Who deletes a message does not leave its files at the server, unless they are needed somewhere else.
#[test]
fn files_go_with_their_message() {
    let mut net = Net::new(&[ALICE, BOB]);
    net.connect(0);
    net.connect(1);
    let file = |n: u8| FileRef { id: [n; 16], ..seal_file("a.txt", vec![n; 10]).unwrap().file };
    let with = |files: Vec<FileRef>| Content::Text(Text { files, ..Text::default() });
    let both = file(1);
    let first = net.write(0, with(vec![both.clone(), file(2)]));
    let second = net.write(0, with(vec![both]));
    let theirs = net.write(1, with(vec![file(3)]));
    net.run();
    let delete = |net: &mut Net, id: MessageId| {
        let client = &mut net.clients[0];
        let command = json!({"do": "write", "uuid": name(&BOB), "kind": "delete", "id": name(&id)});
        let out = run(&mut client.courier, &mut client.store, &client.trust, &command, net.now);
        // carried out like everything else that has to be sent
        let requests = out.unwrap()["out"]["requests"].take();
        for request in requests.as_array().unwrap() {
            let answer = net.server(0, &request["body"]);
            let client = &mut net.clients[0];
            while let Some(message) = client.inbox.pop_front() {
                client.courier.pushed(&message);
            }
            client.courier.answered(&mut client.store, &client.trust, request["id"].as_u64().unwrap(), answer, net.now).unwrap();
        }
        net.run();
        std::mem::take(&mut net.dropped)
    };
    assert_eq!(delete(&mut net, first), [name(&[2; 16])]);
    assert!(net.clients[0].store.only_here(&BOB, &theirs).unwrap().is_empty(), "not an own one");
    net.cut(0);
    assert_eq!(delete(&mut net, second), [""; 0], "nobody to tell");
    net.connect(0);
    net.run();
    assert_eq!(net.dropped, [name(&[1; 16])]);
}
