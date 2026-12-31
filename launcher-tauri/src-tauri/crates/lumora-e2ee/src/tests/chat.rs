//! Whole conversations between several devices, with a server that keeps to `docs/social-e2ee/CHAT.md`.

use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::path::PathBuf;
use std::time::Instant;

use super::storage::open;
use super::{db_key, identity, ALICE, BOB, proof};
use crate::package::credential;
use crate::wire::now_ms;
use crate::{db, *};

const EVE: Account = [0xe0; 16];

pub(super) struct Machine {
    account: Account,
    pub path: PathBuf,
    pub store: Option<Store>,
    queue: VecDeque<Entry>,
}

/// One chat between ALICE and BOB.
pub(super) struct World {
    dir: tempfile::TempDir,
    pub machines: Vec<Machine>,
    lists: BTreeMap<Account, DeviceList>,
    n: u64,
    group: Option<GroupId>,
    epoch: u64,
    members: BTreeSet<DeviceId>,
}

fn other(account: Account) -> Account {
    if account == ALICE { BOB } else { ALICE }
}

impl World {
    /// With one device for each of `accounts`.
    pub fn new(accounts: &[Account]) -> Self {
        let dir = tempfile::tempdir().unwrap();
        let mut world =
            Self { dir, machines: vec![], lists: BTreeMap::new(), n: 1000, group: None, epoch: 0, members: BTreeSet::new() };
        for account in accounts {
            world.add(*account);
        }
        world
    }

    /// A new device that is in the list of its account.
    pub fn add(&mut self, account: Account) -> usize {
        let i = self.machines.len();
        let path = self.dir.path().join(format!("{i}.db"));
        let store = Store::create(&path, &db_key(), &account).unwrap();
        let device = Device::new([i as u8; 16], DeviceKind::Game, store.device().public, 1);
        let by = identity(account[0]).public();
        let list = match self.lists.get(&account) {
            None => DeviceList::first(account, 1, by, 1, vec![device]),
            Some(list) => list.next(2, [list.devices.clone(), vec![device]].concat()),
        };
        self.lists.insert(account, list.unwrap());
        self.machines.push(Machine { account, path, store: Some(store), queue: VecDeque::new() });
        i
    }

    fn id(&self, i: usize) -> DeviceId {
        self.machines[i].store.as_ref().unwrap().device().id
    }

    fn unlist(&mut self, i: usize) {
        let (account, id) = (self.machines[i].account, self.id(i));
        let list = &self.lists[&account];
        let rest = list.devices.iter().filter(|device| device.id != id).cloned().collect();
        let next = list.next(3, rest).unwrap();
        self.lists.insert(account, next);
    }

    pub fn reopen(&mut self, i: usize) {
        let machine = &mut self.machines[i];
        machine.store = None;
        machine.store = Some(Store::open(&machine.path, &db_key(), &machine.account).unwrap());
    }

    fn store(&mut self, i: usize) -> &mut Store {
        self.machines[i].store.as_mut().unwrap()
    }

    fn partner(&self, i: usize) -> Account {
        other(self.machines[i].account)
    }

    fn says(&self) -> ServerGroup {
        let missing = self.lists.values().flat_map(|list| &list.devices).map(|d| d.id).filter(|id| !self.members.contains(id)).collect();
        ServerGroup { group: self.group, epoch: self.epoch, members: self.members.iter().copied().collect(), missing, ..ServerGroup::default() }
    }

    fn with<T>(&mut self, i: usize, run: impl FnOnce(&mut Store, &Account, Lists, &ServerGroup) -> T) -> T {
        let (partner, server, account) = (self.partner(i), self.says(), self.machines[i].account);
        let (mine, theirs) = (self.lists[&account].clone(), self.lists[&partner].clone());
        run(self.store(i), &partner, Lists { mine: &mine, others: &[theirs] }, &server)
    }

    fn deliver(&mut self, from: usize, kind: EntryKind, id: MessageId, to: &BTreeSet<DeviceId>, data: &[u8], proof: Option<Proof>) {
        self.n += 1;
        for i in 0..self.machines.len() {
            if to.contains(&self.id(i)) {
                let data = (i != from).then(|| data.to_vec());
                let entry = Entry { n: self.n, partner: self.partner(i), grouped: false, group: self.group.unwrap(), kind, id, at: self.n * 10, data, proof };
                self.machines[i].queue.push_back(entry);
            }
        }
    }

    fn step(&mut self, i: usize) -> Step {
        self.with(i, |store, partner, lists, server| store.chat_step(partner, lists, server, false)).unwrap()
    }

    /// Prepares the change that is needed.
    fn prepare(&mut self, i: usize) -> Option<Change> {
        let Step::Change { claim } = self.step(i) else { return None };
        let mut packages = vec![];
        for other in 0..self.machines.len() {
            if claim.contains(&self.id(other)) {
                packages.push(self.store(other).key_packages(1).unwrap().remove(0));
            }
        }
        assert_eq!(packages.len(), claim.len());
        self.with(i, |store, partner, lists, server| store.chat_change(partner, lists, server, &packages, None)).unwrap()
    }

    /// What the server does with it.
    fn submit(&mut self, i: usize, change: &Change) -> bool {
        let me = self.id(i);
        let added: BTreeSet<_> = change.add.iter().copied().collect();
        if let Some(commit) = &change.commit {
            if self.group != Some(change.group) || self.epoch != change.epoch || !self.members.contains(&me) {
                return false;
            }
            self.epoch += 1;
            self.members.retain(|id| !change.remove.contains(id));
            let old = self.members.clone();
            self.deliver(i, EntryKind::Commit, change.id, &old, commit, None);
            self.members.extend(&added);
        } else {
            (self.group, self.epoch) = (Some(change.group), 1);
            self.members = added.clone();
            self.members.insert(me);
        }
        if let Some(welcome) = &change.welcome {
            let mut to = added;
            if change.commit.is_none() {
                to.insert(me);
            }
            self.deliver(i, EntryKind::Welcome, change.id, &to, welcome, None);
        }
        true
    }

    fn receive(&mut self, i: usize) -> Received {
        let entries: Vec<_> = self.machines[i].queue.drain(..).collect();
        let lists = self.lists.clone();
        self.store(i).receive(&entries, &|account| lists.get(account).cloned()).unwrap()
    }

    fn receive_all(&mut self) {
        for i in 0..self.machines.len() {
            let out = self.receive(i);
            assert!(out.lost.is_empty() && out.unknown.is_empty());
        }
    }

    /// Everything that waits on a device goes out and arrives at all others.
    pub fn flush(&mut self, i: usize) {
        // only while there is something: nobody changes a group without it
        while !self.store(i).queued().unwrap().is_empty() {
            if let Some(change) = self.prepare(i) {
                assert!(self.submit(i, &change));
                self.receive_all();
            }
            assert_eq!(self.step(i), Step::Ready);
            let Some(sealed) = self.with(i, |store, partner, lists, _| store.seal(partner, lists)).unwrap() else { return };
            assert_eq!((Some(sealed.group), sealed.epoch), (self.group, self.epoch));
            let members = self.members.clone();
            self.deliver(i, EntryKind::Message, sealed.id, &members, &sealed.data, proof(&sealed));
            self.receive_all();
        }
    }

    pub fn write(&mut self, i: usize, content: Content) -> MessageId {
        let partner = self.partner(i);
        self.store(i).write(&partner, content).unwrap()
    }

    pub fn say(&mut self, i: usize, text: &str) -> MessageId {
        let id = self.write(i, words(text));
        self.flush(i);
        id
    }

    fn history(&mut self, i: usize) -> Vec<Message> {
        let partner = self.partner(i);
        self.store(i).messages(&partner, i64::MAX, 100).unwrap()
    }

    fn texts(&mut self, i: usize) -> Vec<String> {
        self.history(i).into_iter().map(|m| m.text.unwrap_or_else(|| format!("<{}>", serde_json::to_value(m.kind).unwrap().as_str().unwrap()))).collect()
    }
}

fn words(text: &str) -> Content {
    Content::Text(Text { text: text.into(), ..Text::default() })
}

#[test]
fn everything_a_player_can_do() {
    let mut world = World::new(&[ALICE, ALICE, BOB, BOB]);
    let hello = world.say(0, "  Hallo\u{202e}  Bob §4rot ");
    let answer = world.write(2, Content::Text(Text { text: "Hi".into(), quote: Some(hello), forwarded: true, mentions: vec![], ..Text::default() }));
    world.flush(2);
    for i in 0..4 {
        assert_eq!(world.texts(i), ["Hallo Bob rot", "Hi"], "device {i}");
        let history = world.history(i);
        let mine = i < 2;
        assert!(history[0].mine == mine && history[1].mine != mine);
        assert!(history.iter().all(|m| m.state == Delivery::Sent && !m.edited && !m.pinned));
        let quote = history[1].quote.as_ref().unwrap();
        assert!(quote.id == hello && quote.mine == mine && quote.text.as_deref() == Some("Hallo Bob rot"));
        assert!(history[1].forwarded && !history[0].forwarded);
        assert_eq!(history[0].at, history[0].n * 10);
    }

    world.write(1, Content::Edit { target: hello, text: "Hallo!".into() });
    world.write(1, Content::Reaction { target: answer, code: 3 });
    world.write(1, Content::Pin { target: answer, on: true });
    world.flush(1);
    world.write(3, Content::Reaction { target: answer, code: 8 });
    world.flush(3);
    for i in 0..4 {
        let history = world.history(i);
        assert!(history[0].text.as_deref() == Some("Hallo!") && history[0].edited);
        assert!(history[1].reactions == [Reaction { code: 3, by: vec![ALICE] }, Reaction { code: 8, by: vec![BOB] }]);
        assert!(history[1].pinned && world.with(i, |store, partner, _, _| store.pins(partner)).unwrap().len() == 1);
    }

    // only the own ones, and only what is there
    let bob = world.partner(0);
    for wrong in [
        Content::Edit { target: answer, text: "x".into() },
        Content::Delete { target: answer },
        Content::Reaction { target: [9; 16], code: 1 },
        Content::Reaction { target: answer, code: 9 },
        Content::Read { target: answer },
        words(" \u{200b}\n "),
        words(&"x".repeat(501)),
    ] {
        assert!(world.store(0).write(&bob, wrong).err() == Some(Error::Invalid));
    }
    assert!(world.store(0).write(&ALICE, words("an mich")).err() == Some(Error::Invalid));

    world.write(0, Content::Reaction { target: answer, code: 0 });
    world.write(0, Content::Delete { target: hello });
    world.write(0, Content::Pin { target: answer, on: false });
    world.flush(0);
    for i in 0..4 {
        assert_eq!(world.texts(i), ["<deleted>", "Hi"]);
        let history = world.history(i);
        assert!(history[1].reactions == [Reaction { code: 8, by: vec![BOB] }]);
        assert!(!history[1].pinned && history[1].quote.as_ref().unwrap().text.is_none());
    }
}

/// Somebody with another program: what is refused here at writing has to be refused at reading too.
#[test]
fn nobody_changes_messages_of_others() {
    let mut world = World::new(&[ALICE, BOB]);
    let hello = world.say(0, "von Alice");
    let id = random().unwrap();
    let forged = [
        Content::Edit { target: hello, text: "gefälscht".into() },
        Content::Delete { target: hello },
        Content::Text(Text { text: "doppelt".into(), ..Text::default() }),
    ];
    for (i, content) in forged.iter().enumerate() {
        let path = world.machines[1].path.clone();
        world.machines[1].store = None;
        let inner = if i == 2 { hello } else { random().unwrap() };
        open(&path)
            .unwrap()
            .execute(
                "INSERT INTO lumora_outbox (partner, id, receipt, content) VALUES (?1, ?2, 0, ?3)",
                (ALICE.as_slice(), random::<16>().unwrap().as_slice(), content.bytes(&inner).unwrap()),
            )
            .unwrap();
        world.reopen(1);
        world.flush(1);
        assert_eq!(world.texts(0), ["von Alice"]);
    }
    assert!(world.store(0).message(&BOB, &id).unwrap().is_none());
}

#[test]
fn reading_and_counting() {
    let mut world = World::new(&[ALICE, ALICE, BOB]);
    world.say(2, "eins");
    world.say(2, "zwei");
    for i in 0..2 {
        assert_eq!(world.store(i).chats().unwrap()[0].unread, 2);
    }
    assert!(world.history(2).iter().all(|m| !m.read));
    // without telling: only this device knows
    world.store(0).read(&BOB, false).unwrap();
    assert!(world.store(0).queued().unwrap().is_empty());
    assert_eq!((world.store(0).chats().unwrap()[0].unread, world.store(1).chats().unwrap()[0].unread), (0, 2));
    world.store(0).read(&BOB, true).unwrap();
    assert_eq!(world.store(0).queued().unwrap(), [Queued { partner: BOB, grouped: false, only_receipts: true }]);
    world.flush(0);
    assert_eq!(world.store(1).chats().unwrap()[0].unread, 0);
    assert!(world.history(2).iter().all(|m| m.read));
    // once is enough
    world.store(0).read(&BOB, true).unwrap();
    assert!(world.store(0).queued().unwrap().is_empty());
    // several at once are one
    world.say(2, "drei");
    world.store(0).read(&BOB, true).unwrap();
    world.say(2, "vier");
    world.store(0).read(&BOB, true).unwrap();
    let id = world.with(0, |store, partner, lists, _| store.seal(partner, lists)).unwrap().unwrap().id;
    world.store(0).failed(&id).unwrap();
    assert!(world.store(0).queued().unwrap().is_empty());
    // an answer means that the rest was read, also on the other device
    world.say(1, "fünf");
    world.say(2, "sechs");
    world.say(0, "sieben");
    assert_eq!(world.store(1).chats().unwrap()[0].unread, 0);
}

#[test]
fn looking_for_words() {
    let mut world = World::new(&[ALICE, BOB]);
    for text in ["Größe XL", "eine 100% Sache", "ÄPFEL und Birnen", "nichts"] {
        world.say(0, text);
    }
    let mut find = |text: &str| -> Vec<String> {
        world.store(1).search(Some(&ALICE), text, i64::MAX, 10).unwrap().into_iter().filter_map(|m| m.text).collect()
    };
    assert_eq!(find("GRÖSSE").len(), 0);
    assert_eq!(find("größe"), ["Größe XL"]);
    assert_eq!(find("äpfel"), ["ÄPFEL und Birnen"]);
    assert_eq!(find("%"), ["eine 100% Sache"]);
    assert_eq!(find("n"), ["nichts", "ÄPFEL und Birnen", "eine 100% Sache"]);
    assert!(find("  ").is_empty() && find("'; DROP TABLE lumora_messages; --").is_empty());
    assert!(world.store(1).search(Some(&EVE), "n", i64::MAX, 10).unwrap().is_empty());
    assert_eq!(world.store(1).search(None, "n", i64::MAX, 2).unwrap().len(), 2);
}

/// Both commit in the same epoch: one wins, the other catches up and tries again.
#[test]
fn two_commits_at_once() {
    let mut world = World::new(&[ALICE, ALICE, BOB]);
    world.say(0, "Anfang");
    world.add(BOB);
    let (a, b) = (world.prepare(1).unwrap(), world.prepare(2).unwrap());
    assert!(world.submit(2, &b));
    assert!(!world.submit(1, &a));
    assert_eq!(world.step(1), Step::Wait);
    world.receive_all();
    // late, and nothing happens any more
    world.store(1).refused(&BOB, &a.id).unwrap();
    assert!(world.store(1).unanswered().unwrap().is_empty());
    for i in 0..4 {
        world.say(i, &format!("von {i}"));
    }
    assert_eq!(world.texts(0), ["Anfang", "von 0", "von 1", "von 2", "von 3"]);
    // a new device begins with nothing
    assert_eq!(world.texts(3), ["von 0", "von 1", "von 2", "von 3"]);
}

/// Two new groups at once: the second one replaces a group the server does not have any more.
#[test]
fn two_new_groups_at_once() {
    let mut world = World::new(&[ALICE, BOB]);
    let (a, b) = (world.prepare(0).unwrap(), world.prepare(1).unwrap());
    assert!(a.commit.is_none() && a.epoch == 1 && a.group != b.group);
    assert!(world.submit(0, &a));
    world.store(1).refused(&ALICE, &b.id).unwrap();
    world.receive_all();
    world.say(1, "geht");
    world.say(0, "auch");
    assert_eq!(world.texts(0), world.texts(1));
}

/// Every place where the connection or the process can end between two steps.
#[test]
fn lost_answers_change_nothing() {
    let mut world = World::new(&[ALICE, BOB]);
    // the group: the server has it, the device does not know
    let change = world.prepare(0).unwrap();
    world.reopen(0);
    assert!(world.store(0).unanswered().unwrap() == [(BOB, change.id)]);
    assert!(world.submit(0, &change));
    world.receive_all();
    assert!(world.store(0).unanswered().unwrap().is_empty());

    // a message: the same bytes again until it is there
    let id = world.write(0, words("einmal"));
    let seal = |world: &mut World| world.with(0, |store, partner, lists, _| store.seal(partner, lists)).unwrap().unwrap();
    let first = seal(&mut world);
    world.reopen(0);
    let again = seal(&mut world);
    assert!(first == again && first.id == id);
    assert!(world.history(0)[0].state == Delivery::Waiting);
    let members = world.members.clone();
    world.deliver(0, EntryKind::Message, first.id, &members, &first.data, proof(&first));
    // the entry comes twice as well
    let twice: Vec<_> = world.machines[0].queue.iter().cloned().collect();
    world.receive_all();
    world.machines[0].queue.extend(twice);
    world.receive_all();
    assert!(world.store(0).queued().unwrap().is_empty());
    assert_eq!((world.texts(0), world.texts(1)), (vec!["einmal".to_string()], vec!["einmal".to_string()]));

    // the group changes in between: encrypted again, for the new one
    world.write(0, words("zweimal"));
    let old = seal(&mut world);
    world.add(BOB);
    let commit = world.prepare(1).unwrap();
    assert!(world.submit(1, &commit));
    world.receive_all();
    let new = seal(&mut world);
    assert!(new.id == old.id && new.epoch == old.epoch + 1 && new.data != old.data);
    world.flush(0);
    assert_eq!(world.texts(2), ["zweimal"]);
}

#[test]
fn refused_messages_can_be_sent_again() {
    let mut world = World::new(&[ALICE, BOB]);
    world.say(0, "da");
    let id = world.write(0, words("abgelehnt"));
    world.with(0, |store, partner, lists, _| store.seal(partner, lists)).unwrap().unwrap();
    assert!(world.store(0).forget_message(&BOB, &id).err() == Some(Error::Invalid));
    world.store(0).failed(&id).unwrap();
    assert!(world.history(0)[1].state == Delivery::Failed && world.store(0).queued().unwrap().is_empty());
    world.say(1, "dazwischen");
    world.store(0).retry(&BOB, &id).unwrap();
    assert!(world.store(0).retry(&BOB, &id).is_err());
    world.flush(0);
    assert_eq!(world.texts(0), ["da", "dazwischen", "abgelehnt"]);
    assert_eq!(world.texts(0), world.texts(1));
    // only here
    world.store(0).forget_message(&BOB, &id).unwrap();
    assert_eq!((world.texts(0).len(), world.texts(1).len()), (2, 3));
    world.store(0).forget_chat(&BOB).unwrap();
    assert!(world.store(0).chats().unwrap().is_empty());
    world.say(0, "weiter");
    assert_eq!(world.texts(0), ["weiter"]);
}

#[test]
fn removed_devices_read_nothing_more() {
    let mut world = World::new(&[ALICE, BOB, BOB]);
    world.say(0, "für alle");
    let stolen = world.id(2);
    world.unlist(2);
    // not before it is out
    assert_eq!(world.with(0, |store, partner, lists, _| store.seal(partner, lists)).err(), None);
    world.write(0, words("geheim"));
    assert!(world.with(0, |store, partner, lists, _| store.seal(partner, lists)).err() == Some(Error::NotTrusted));
    let change = world.prepare(0).unwrap();
    assert!(change.remove == [stolen] && change.add.is_empty() && change.welcome.is_none());
    // it even gets the commit and everything after it
    world.members.insert(stolen);
    assert!(world.submit(0, &change));
    world.members.insert(stolen);
    let commit = change.commit.unwrap();
    let (n, group) = (world.n, change.group);
    world.machines[2].queue.push_back(Entry { n, partner: ALICE, grouped: false, group, kind: EntryKind::Commit, id: change.id, at: 1, data: Some(commit), proof: None });
    world.members.remove(&stolen);
    for i in 0..3 {
        world.receive(i);
    }
    let sealed = world.with(0, |store, partner, lists, _| store.seal(partner, lists)).unwrap().unwrap();
    let everyone = [world.members.clone(), [stolen].into()].concat_sets();
    world.deliver(0, EntryKind::Message, sealed.id, &everyone, &sealed.data, proof(&sealed));
    for i in 0..3 {
        world.receive(i);
    }
    assert_eq!(world.texts(1), ["für alle", "geheim"]);
    assert_eq!(world.texts(2), ["für alle", "<unreadable>"]);
}

trait Concat {
    fn concat_sets(self) -> BTreeSet<DeviceId>;
}

impl Concat for [BTreeSet<DeviceId>; 2] {
    fn concat_sets(self) -> BTreeSet<DeviceId> {
        self.into_iter().flatten().collect()
    }
}

/// Bob adds a device that is in no list Alice knows: she reads nothing of it, sends nothing to it, and sees what it wrote
/// once she has the list.
#[test]
fn unknown_devices_wait() {
    let mut world = World::new(&[ALICE, BOB]);
    world.say(0, "hallo");
    let old = world.lists[&BOB].clone();
    world.add(BOB);
    let new = world.lists[&BOB].clone();
    let change = world.prepare(1).unwrap();
    world.submit(1, &change);
    world.receive(1);
    world.receive(2);
    world.write(2, words("vom neuen Gerät"));
    let sealed = world.with(2, |store, partner, lists, _| store.seal(partner, lists)).unwrap().unwrap();
    let members = world.members.clone();
    world.deliver(2, EntryKind::Message, sealed.id, &members, &sealed.data, proof(&sealed));
    world.lists.insert(BOB, old.clone());
    let out = world.receive(0);
    assert!(out.lost.is_empty() && out.new.is_empty() && out.unknown == [BOB].into());
    assert_eq!(world.texts(0), ["hallo"]);
    assert_eq!(world.store(0).chats().unwrap()[0].held, 1);
    world.write(0, words("nur an Bekannte"));
    assert!(world.with(0, |store, partner, lists, _| store.seal(partner, lists)).err() == Some(Error::NotTrusted));
    let lists = |list: DeviceList| move |account: &Account| (*account == BOB).then(|| list.clone());
    assert!(world.store(0).review(&lists(old)).unwrap().is_empty());
    assert!(world.store(0).review(&|_| None).unwrap().is_empty());
    assert_eq!(world.store(0).review(&lists(new.clone())).unwrap(), [BOB].into());
    assert_eq!(world.texts(0), ["hallo", "vom neuen Gerät", "nur an Bekannte"]);
    assert_eq!(world.store(0).chats().unwrap()[0].held, 0);
    // without it she sends to nobody she does not know: her next commit removes it
    world.receive(1);
    world.receive(2);
    let change = world.prepare(0);
    assert!(change.is_some_and(|change| change.remove == [world.id(2)] && change.add.is_empty()));
}

/// A device that lost its group, or could not open its invitation, makes a new one.
#[test]
fn a_new_group_after_trouble() {
    let mut world = World::new(&[ALICE, BOB]);
    world.say(0, "vorher");
    let old = world.group;
    for (kind, data) in [(EntryKind::Commit, vec![0; 40]), (EntryKind::Welcome, vec![1; 40])] {
        world.n += 1;
        let entry = Entry { n: world.n, partner: ALICE, grouped: false, group: world.group.unwrap(), kind, id: [7; 16], at: 1, data: Some(data), proof: None };
        world.machines[1].queue.push_back(entry);
        let lost = world.receive(1).lost;
        assert_eq!(lost, [(ALICE, false, world.group.unwrap())]);
        let id = world.id(1);
        world.members.remove(&id);
        // it reads nothing more until it is back
        let step = world.step(1);
        assert!(step == Step::Change { claim: vec![world.id(0)] }, "{step:?}");
        world.say(1, "wieder da");
        assert_ne!(world.group, old);
        world.say(0, "schön");
    }
    let expected = ["vorher", "wieder da", "schön", "wieder da", "schön"];
    assert_eq!((world.texts(0), world.texts(1)), (expected.map(String::from).to_vec(), expected.map(String::from).to_vec()));

    // the other side can bring it back as well, with the same group
    let id = world.id(1);
    let entry = Entry { n: world.n + 1, partner: ALICE, grouped: false, group: world.group.unwrap(), kind: EntryKind::Commit, id, at: 1, data: Some(vec![]), proof: None };
    world.n += 1;
    world.machines[1].queue.push_back(entry);
    assert_eq!(world.receive(1).lost.len(), 1);
    world.members.remove(&id);
    let group = world.group;
    world.say(0, "komm zurück");
    assert_eq!(world.group, group);
    world.say(1, "danke");
    assert_eq!(world.texts(0), world.texts(1));
}

#[test]
fn nonsense_leaves_one_note() {
    let mut world = World::new(&[ALICE, BOB]);
    world.say(0, "a");
    let group = world.group.unwrap();
    for n in 0..20u8 {
        world.n += 1;
        let entry = Entry { n: world.n, partner: ALICE, grouped: false, group, kind: EntryKind::Message, id: [n; 16], at: 1, data: Some(vec![n; 300]), proof: None };
        world.machines[1].queue.push_back(entry);
    }
    world.n += 1;
    let far = Entry { n: u64::MAX, partner: ALICE, grouped: false, group, kind: EntryKind::Message, id: [99; 16], at: 1, data: Some(vec![]), proof: None };
    world.machines[1].queue.push_back(far);
    assert!(world.receive(1).ack < world.n);
    world.say(0, "b");
    assert_eq!(world.texts(1), ["a", "<unreadable>", "b"]);
}

/// An invitation as another program could write it.
fn invite(path: &std::path::Path, eve: &DeviceInfo, id: [u8; 32], owner: Vec<u8>, package: &[u8]) -> Vec<u8> {
    use openmls::prelude::{tls_codec::DeserializeBytes as _, *};
    let crypto = openmls_rust_crypto::RustCrypto::default();
    let mut db = open(path).unwrap();
    // nothing is kept, so the same ID works again
    let tx = db::begin(&mut db).unwrap();
    let storage = openmls_sqlite_storage::SqliteStorageProvider::new(&*tx);
    let provider = crate::store::Provider { crypto: &crypto, storage };
    let config = MlsGroupCreateConfig::builder()
        .ciphersuite(crate::package::SUITE)
        .capabilities(crate::store::capabilities())
        .use_ratchet_tree_extension(true)
        .build();
    let sign = crate::store::signer(&tx, eve).unwrap();
    let owner = CredentialWithKey { credential: BasicCredential::new(owner).into(), signature_key: eve.public.to_vec().into() };
    let mut group = MlsGroup::new_with_group_id(&provider, &sign, &config, GroupId::from_slice(&id), owner).unwrap();
    let package = KeyPackageIn::tls_deserialize_exact_bytes(package).unwrap().validate(&crypto, ProtocolVersion::Mls10).unwrap();
    let (_, welcome, _) = group.add_members(&provider, &sign, &[package]).unwrap();
    welcome.to_bytes().unwrap()
}

/// The strictest rule: an invitation must not replace the group of another chat, and nobody else may be in a chat.
#[test]
fn invitations_are_checked() {
    let mut world = World::new(&[ALICE, BOB]);
    world.say(0, "unser Chat");
    let victim = world.group.unwrap();
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("eve.db");
    let eve = Store::create(&path, &db_key(), &EVE).unwrap().device().clone();
    let right = credential(&EVE, &eve.id);
    let cases = [
        ("the group of another chat", victim, victim, right.clone(), EVE, false),
        ("another ID than the server says", [1; 32], [2; 32], right.clone(), EVE, false),
        ("somebody else", [3; 32], [3; 32], right.clone(), BOB, false),
        ("the name of another player", [4; 32], [4; 32], credential(&BOB, &eve.id), EVE, false),
        ("the device of another player", [5; 32], [5; 32], credential(&EVE, &world.id(1)), EVE, false),
        ("everything right", [6; 32], [6; 32], right, EVE, true),
    ];
    for (name, id, says, owner, partner, fine) in cases {
        let package = world.store(0).key_packages(1).unwrap().remove(0);
        let data = Some(invite(&path, &eve, id, owner, &package));
        world.n += 1;
        let entry = Entry { n: world.n, partner, grouped: false, group: says, kind: EntryKind::Welcome, id: [1; 16], at: 1, data, proof: None };
        if partner == EVE {
            let out = world.store(0).receive(&[entry], &|_| None).unwrap();
            assert_eq!(out.lost.is_empty(), fine, "{name}");
        } else {
            // into the chat with Bob: that one is lost, so it is made again
            let out = world.store(0).receive(&[entry], &|_| None).unwrap();
            assert_eq!(out.lost, [(BOB, false, says)], "{name}");
            let me = world.id(0);
            world.members.remove(&me);
        }
    }
    world.say(1, "geht noch");
    assert_eq!(world.texts(0), ["unser Chat", "geht noch"]);
}

/// Hundred messages, then new keys by themselves.
#[test]
fn keys_are_renewed() {
    let mut world = World::new(&[ALICE, BOB]);
    world.say(0, "0");
    let epoch = world.epoch;
    for n in 1..100 {
        world.say(0, &n.to_string());
    }
    assert_eq!(world.epoch, epoch);
    world.say(0, "100");
    assert_eq!(world.epoch, epoch + 1);
    let path = world.machines[0].path.clone();
    world.machines[0].store = None;
    let week = 7 * 24 * 60 * 60 * 1000;
    let days = |renewed: i64| open(&path).unwrap().execute("UPDATE lumora_chats SET renewed = ?1", [renewed]).unwrap();
    days(now_ms() as i64 - week - 1);
    world.reopen(0);
    assert_eq!(world.step(0), Step::Change { claim: vec![] });
    world.say(0, "eine Woche später");
    assert_eq!(world.epoch, epoch + 2);
    assert_eq!(world.texts(1).len(), 100);
}

/// A device that cannot be reached is left out, and without one of the partner nothing goes out.
#[test]
fn devices_without_packages() {
    let mut world = World::new(&[ALICE, BOB]);
    let change = |world: &mut World, packages: &[Vec<u8>]| {
        world.with(0, |store, partner, lists, server| store.chat_change(partner, lists, server, packages, None))
    };
    assert!(change(&mut world, &[]).err() == Some(Error::NotTrusted));
    assert!(change(&mut world, &[vec![0; 100], vec![0; 9000]]).err() == Some(Error::NotTrusted));
    // a package of somebody else
    let own = world.store(0).key_packages(1).unwrap();
    assert!(change(&mut world, &own).err() == Some(Error::NotTrusted));
    world.say(0, "da");
    world.add(BOB);
    assert!(matches!(world.step(0), Step::Change { claim } if claim.len() == 1));
    assert!(change(&mut world, &[]).unwrap().is_none());
    assert!(world.store(0).unanswered().unwrap().is_empty());
    let step = world.with(0, |store, partner, lists, _| store.chat_step(partner, lists, &ServerGroup::default(), false));
    assert_eq!(step, Ok(Step::Alone));
}

#[test]
fn databases_of_the_first_version_are_brought_up_to_date() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    Store::create(&path, &db_key(), &ALICE).unwrap().key_packages(3).unwrap();
    let db = open(&path).unwrap();
    for table in ["chats", "messages", "reactions", "outbox", "held", "sync", "links"] {
        db.execute_batch(&format!("DROP TABLE lumora_{table}")).unwrap();
    }
    db.pragma_update(None, "user_version", 1).unwrap();
    drop(db);
    let mut store = Store::open(&path, &db_key(), &ALICE).unwrap();
    assert_eq!(store.package_count(), Ok(3));
    assert!(store.write(&BOB, words("neu")).is_ok());
    drop(store);
    assert_eq!(Store::open(&path, &db_key(), &ALICE).unwrap().chats().unwrap().len(), 1);
}

/// 10,000 messages: a page must fit between two frames of the launcher, a search into a blink.
#[test]
fn long_histories_stay_fast() {
    let mut world = World::new(&[ALICE, BOB]);
    let first = world.say(0, "Anfang");
    let path = world.machines[0].path.clone();
    world.machines[0].store = None;
    let mut db = open(&path).unwrap();
    let tx = db::begin(&mut db).unwrap();
    for n in 0..10_000i64 {
        tx.execute(
            "INSERT INTO lumora_messages (n, partner, id, mine, at, kind, state, text, search, quote)
             VALUES (?1, ?2, ?3, ?4, ?1, 0, 1, ?5, ?5, ?6)",
            (5000 + n, BOB.as_slice(), random::<16>().unwrap().as_slice(), n % 2, format!("nachricht {n} mit etwas Text"), first.as_slice()),
        )
        .unwrap();
    }
    tx.commit().unwrap();
    drop(db);
    world.reopen(0);
    let store = world.store(0);
    let time = |run: &mut dyn FnMut()| {
        run();
        let start = Instant::now();
        (0..10).for_each(|_| run());
        start.elapsed().as_millis() / 10
    };
    let page = time(&mut || assert_eq!(store.messages(&BOB, 9000, 100).unwrap().len(), 100));
    let chats = time(&mut || assert_eq!(store.chats().unwrap().len(), 1));
    let search = time(&mut || assert_eq!(store.search(Some(&BOB), "Nachricht 4242 mit", i64::MAX, 50).unwrap().len(), 1));
    println!("page {page} ms, chats {chats} ms, search {search} ms");
    // generous: the machines of the tests are slow and the build is not optimised
    assert!(page < 60 && chats < 120 && search < 250, "page {page} ms, chats {chats} ms, search {search} ms");
}

/// Whoever leaves out the value that proves a message, or sends another one, is not shown at all.
#[test]
fn only_what_can_be_proven_is_shown() {
    let mut world = World::new(&[ALICE, BOB]);
    let first = world.say(0, "vorher");
    for wrong in [None, Some([0; 64])] {
        world.write(0, words("nicht zu beweisen"));
        let sealed = world.with(0, |store, partner, lists, _| store.seal(partner, lists)).unwrap().unwrap();
        let members = world.members.clone();
        world.deliver(0, EntryKind::Message, sealed.id, &members, &sealed.data, wrong);
        world.receive(0);
        assert!(world.receive(1).new.is_empty());
        let shown = world.history(0).pop().unwrap();
        assert!(!shown.provable && shown.text.is_some(), "the writer knows what they wrote");
        assert!(world.store(0).evidence(&BOB, &[shown.id]).is_err());
    }
    assert_eq!(world.texts(1), ["vorher", "<unreadable>"]);

    // what the moderation gets is what was sent, and the last change of it
    let second = world.say(1, "danach");
    world.write(0, Content::Edit { target: first, text: "geändert".into() });
    world.flush(0);
    for (i, partner) in [(0, BOB), (1, ALICE)] {
        let all = world.store(i).evidence(&partner, &[first, second]).unwrap();
        assert!(all.len() == 2 && all[0].at < all[1].at && all.iter().all(|one| one.stamp == [0x5a; 32]));
        let texts: Vec<_> = all
            .iter()
            .map(|one| match crate::content::Content::parse(&one.content).unwrap() {
                crate::content::Parsed::Known(_, Content::Text(Text { text, .. }) | Content::Edit { text, .. }) => text,
                _ => panic!("a text"),
            })
            .collect();
        assert_eq!(texts, ["danach", "geändert"]);
        assert!(world.history(i).iter().filter(|m| m.text.is_some()).filter(|m| m.id == first || m.id == second).all(|m| m.provable));
    }
    world.write(0, Content::Delete { target: first });
    world.flush(0);
    assert!(world.store(1).evidence(&ALICE, &[first]).is_err(), "deleted is deleted");
}

/// The files of a message come along when it is forwarded, and go when it is deleted.
#[test]
fn files_of_a_message() {
    let mut world = World::new(&[ALICE, BOB]);
    let sealed = seal_file("Baupläne.zip", vec![7; 5000]).unwrap();
    let file = FileRef { id: [9; 16], ..sealed.file };
    let id = world.write(0, Content::Text(Text { files: vec![file.clone()], ..Text::default() }));
    world.flush(0);
    let shown = world.history(1).pop().unwrap();
    assert_eq!((shown.text.as_deref(), shown.files.len(), shown.files[0].name.as_str()), (Some(""), 1, "Baupläne.zip"));
    let got = world.store(1).written(&ALICE, &id).unwrap();
    assert!(*open_file(&got.files[0], &sealed.data).unwrap() == [7; 5000]);
    assert_eq!(world.store(1).search(None, "bauplän", i64::MAX, 10).unwrap().len(), 1, "found by the name");
    let quoted = world.write(1, Content::Text(Text { text: "Danke".into(), quote: Some(id), ..Text::default() }));
    world.flush(1);
    let answer = world.store(0).message(&BOB, &quoted).unwrap().unwrap();
    assert_eq!(answer.quote.unwrap().files, 1);

    // a text that could not be sent keeps them
    let failed = world.write(0, Content::Text(Text { files: vec![file.clone()], ..Text::default() }));
    world.store(0).failed(&failed).unwrap();
    world.store(0).retry(&BOB, &failed).unwrap();
    world.flush(0);
    assert!(world.store(1).written(&ALICE, &failed).unwrap().files == [file]);

    world.write(0, Content::Delete { target: id });
    world.flush(0);
    assert!(world.store(1).written(&ALICE, &id).is_err());
    let gone = world.store(1).message(&ALICE, &id).unwrap().unwrap();
    assert!(gone.files.is_empty() && !gone.provable);
}
