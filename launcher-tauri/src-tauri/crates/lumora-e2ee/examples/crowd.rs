//! How long a group with 100 players takes and how large it is, see e2ee.yml. Without a server: only what a client does.
//! `cargo run --example crowd -- <empty folder> <devices of each player>`

use std::path::Path;
use std::time::{Duration, Instant};

use lumora_e2ee::*;

type Outcome<T> = std::result::Result<T, Box<dyn std::error::Error>>;

struct Crowd {
    /// The first device of each player; the others only have packages.
    stores: Vec<Store>,
    lists: Vec<DeviceList>,
    packages: Vec<(DeviceId, Vec<u8>)>,
    chat: ChatId,
    server: ServerGroup,
    n: u64,
}

fn took<T>(name: &str, most: u64, run: impl FnOnce() -> T) -> T {
    let start = Instant::now();
    let out = run();
    let time = start.elapsed();
    println!("{name}: {time:.1?}");
    assert!(time < Duration::from_millis(most), "{name} takes too long");
    out
}

impl Crowd {
    fn with<T>(&mut self, i: usize, run: impl FnOnce(&mut Store, &ChatId, Lists, &ServerGroup) -> T) -> T {
        let inside = |list: &&DeviceList| self.server.players.contains(&list.account);
        let me = self.stores[i].device().account;
        let others: Vec<_> = self.lists.iter().filter(inside).filter(|list| list.account != me).cloned().collect();
        run(&mut self.stores[i], &self.chat, Lists { mine: &self.lists[i], others: &others }, &self.server)
    }

    fn receive(&mut self, i: usize, kind: EntryKind, id: MessageId, data: Option<Vec<u8>>, commitment: Option<Commitment>) -> Outcome<()> {
        self.n += 1;
        // nobody checks what the server adds
        let proof = commitment.map(|value| [value, [0; 32]].concat().try_into().expect("64 bytes"));
        let entry = Entry { n: self.n, partner: self.chat, grouped: true, group: self.server.group.ok_or("no group")?, kind, id, at: self.n, data, proof };
        let lists = &self.lists;
        let out = self.stores[i].receive(&[entry], &|account| lists.iter().find(|list| list.account == *account).cloned())?;
        if out.lost.is_empty() && out.unknown.is_empty() { Ok(()) } else { Err("lost the group".into()) }
    }

    /// The next change of player `i`, which `others` get too.
    fn change(&mut self, name: &str, i: usize, others: &[usize]) -> Outcome<Change> {
        let missing = self.packages.iter().filter(|(id, _)| self.server.missing.contains(id));
        let packages: Vec<_> = missing.take(MAX_ADDED).map(|(_, data)| data.clone()).collect();
        let change = took(name, 20_000, || self.with(i, |store, chat, lists, server| store.chat_change(chat, lists, server, &packages, None)))?;
        let change = change.ok_or("nothing to change")?;
        self.server.group = Some(change.group);
        self.server.epoch = change.epoch + u64::from(change.commit.is_some());
        self.server.members.retain(|id| !change.remove.contains(id));
        self.server.members.extend(&change.add);
        if change.commit.is_none() {
            self.server.members.push(self.stores[i].device().id);
        }
        self.server.missing.retain(|id| !change.add.contains(id));
        let size = |data: &Option<Vec<u8>>| data.as_ref().map_or(0, Vec::len) / 1024;
        println!("  commit {} KB, welcome {} KB, {} members", size(&change.commit), size(&change.welcome), self.server.members.len());
        let kind = if change.commit.is_some() { EntryKind::Commit } else { EntryKind::Welcome };
        self.receive(i, kind, change.id, None, None)?;
        for other in others {
            took("  one member reads the commit", 5000, || self.receive(*other, EntryKind::Commit, change.id, change.commit.clone(), None))?;
        }
        Ok(change)
    }

    fn say(&mut self, i: usize, to: &[usize]) -> Outcome<()> {
        let words = Content::Text(Text { text: "Hallo zusammen".into(), ..Text::default() });
        let chat = self.chat;
        self.stores[i].write(&chat, words)?;
        let sealed = took("a message is sealed", 2000, || self.with(i, |store, chat, lists, _| store.seal(chat, lists)))?.ok_or("nothing")?;
        for other in to {
            took("  and read", 1000, || self.receive(*other, EntryKind::Message, sealed.id, Some(sealed.data.clone()), Some(sealed.commitment)))?;
        }
        self.receive(i, EntryKind::Message, sealed.id, None, Some(sealed.commitment))
    }
}

fn main() -> Outcome<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let [dir, devices] = &args[..] else { return Err("a folder and a number".into()) };
    let (dir, devices) = (Path::new(dir), devices.parse::<usize>()?);
    let key = random_key()?;
    let mut crowd =
        Crowd { stores: vec![], lists: vec![], packages: vec![], chat: [0; 16], server: ServerGroup::default(), n: 0 };
    for player in 0..MAX_PLAYERS {
        let account = [player as u8 + 1; 16];
        let mut list = vec![];
        for device in 0..devices {
            let mut store = Store::create(&dir.join(format!("{player}-{device}.db")), &key, &account)?;
            // two on each computer
            let (pc, kind) = ([(8 * player + device / 2) as u8; 16], if device % 2 == 0 { DeviceKind::Launcher } else { DeviceKind::Game });
            list.push(Device::new(pc, kind, store.device().public, 1));
            crowd.packages.push((store.device().id, store.key_packages(1)?.remove(0)));
            if device == 0 {
                crowd.stores.push(store);
            }
        }
        // whoever signs it does not matter here: that is checked when the list comes in
        crowd.lists.push(DeviceList::first(account, 1, [1; 32], 1, list)?);
    }
    let info = Info { name: "Hundert".into(), description: String::new(), icon: "circle".into(), color: 0 };
    crowd.chat = crowd.stores[0].found(info)?;
    crowd.server.players = vec![[1; 16]];
    crowd.change("a new group", 0, &[])?;
    let link = Link::create()?;
    let chat = crowd.chat;
    let edit = Edit::AddLink(link.key());
    let change = crowd.with(0, |store, chat, lists, server| store.chat_change(chat, lists, server, &[], Some(&edit)))?.ok_or("nothing")?;
    crowd.server.epoch += 1;
    crowd.receive(0, EntryKind::Commit, change.id, None, None)?;

    let come = |crowd: &mut Crowd, players: std::ops::Range<usize>| {
        for player in players {
            let list = &crowd.lists[player];
            crowd.server.players.push(list.account);
            crowd.server.joins.push((list.account, link.join(&chat, &list.account)));
            crowd.server.missing.extend(list.devices.iter().map(|device| device.id));
        }
    };
    come(&mut crowd, 1..MAX_PLAYERS - 1);
    let change = crowd.change("98 players come at once", 0, &[])?;
    took("one of them opens the invitation", 10_000, || crowd.receive(1, EntryKind::Welcome, change.id, change.welcome.clone(), None))?;
    while !crowd.server.missing.is_empty() {
        let change = crowd.change("the others of them", 0, &[1])?;
        assert!(!change.add.is_empty());
    }
    crowd.server.joins.clear();
    come(&mut crowd, MAX_PLAYERS - 1..MAX_PLAYERS);
    let change = crowd.change("the last one comes", 1, &[0])?;
    let last = MAX_PLAYERS - 1;
    took("and opens the invitation", 10_000, || crowd.receive(last, EntryKind::Welcome, change.id, change.welcome.clone(), None))?;
    crowd.server.joins.clear();
    for i in [0, last, 1] {
        let others: Vec<_> = [0, 1, last].into_iter().filter(|other| *other != i).collect();
        crowd.say(i, &others)?;
    }
    let gone = crowd.lists[50].clone();
    crowd.server.players.retain(|player| *player != gone.account);
    crowd.server.members.retain(|id| gone.device(id).is_none());
    let change = crowd.change("one is removed", last, &[0, 1])?;
    assert_eq!(change.remove.len(), devices);
    crowd.say(1, &[0, last])?;
    let texts = |i: usize| crowd.stores[i].messages(&chat, i64::MAX, 100).map(|all| all.iter().filter(|m| m.kind == Kind::Text).count());
    assert_eq!((texts(0)?, texts(1)?, texts(last)?), (4, 4, 4));
    for i in [0, last] {
        println!("database of player {i}: {} KB", std::fs::metadata(dir.join(format!("{i}-0.db")))?.len() / 1024);
    }
    Ok(())
}
