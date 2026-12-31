//! Groups of several players against a server that keeps to `docs/social-e2ee/GROUPS.md`.

use base64::prelude::{Engine, BASE64_STANDARD as B64};
use serde_json::{json, Value};

use super::courier::{name, words, Net};
use super::{identity, ALICE, BOB};
use crate::roster::{MEMBER, MODERATOR, OWNER};
use crate::*;

const CARLA: Account = [0xc0; 16];
const DORA: Account = [0xd0; 16];

fn info(name: &str) -> Info {
    Info { name: name.into(), description: String::new(), icon: "circle".into(), color: 1 }
}

impl Net {
    /// What became of the last wish.
    fn result(&mut self, i: usize, wish: u64) -> Option<String> {
        self.run();
        let done = std::mem::take(&mut self.clients[i].done);
        done.into_iter().find(|done| done.wish == wish).expect("there is always an answer").error
    }

    fn found(&mut self, i: usize) -> ChatId {
        let client = &mut self.clients[i];
        let (chat, wish) = client.courier.found(&mut client.store, info("Baugruppe")).unwrap();
        assert_eq!(self.result(i, wish), None);
        chat
    }

    fn edit(&mut self, i: usize, chat: ChatId, edit: Edit) -> Option<String> {
        let wish = self.clients[i].courier.edit(&chat, edit);
        self.result(i, wish)
    }

    fn changed(&mut self, chat: ChatId) {
        for player in self.chats[&name(&chat)].players.clone() {
            self.tell(player, json!({"op": "mls.changed", "chat": name(&chat)}));
        }
    }

    fn enter(&mut self, chat: ChatId, account: Account) {
        let server = self.chats.get_mut(&name(&chat)).unwrap();
        server.invited.retain(|invited| *invited != account);
        server.players.push(account);
        self.tell(account, json!({"op": "group", "group": {"id": name(&chat)}}));
        self.changed(chat);
    }

    /// The player left or was removed; `quiet`: the server keeps that from the player.
    fn leave(&mut self, chat: ChatId, account: Account, quiet: bool) {
        let devices: Vec<_> = self.lists[&account].devices.iter().map(|device| device.id).collect();
        let server = self.chats.get_mut(&name(&chat)).unwrap();
        server.players.retain(|player| *player != account);
        server.owner = server.owner.filter(|owner| *owner != account);
        server.members.iter_mut().filter(|(id, _)| devices.contains(id)).for_each(|(_, on)| *on = false);
        for id in devices {
            self.waiting.entry(id).or_default().retain(|entry| entry.get("chat") != Some(&name(&chat).into()));
        }
        if !quiet {
            self.tell(account, json!({"op": "group.removed", "id": name(&chat)}));
        }
        self.changed(chat);
    }

    fn tidy(&mut self, i: usize, chat: ChatId) {
        self.clients[i].inbox.push_back(json!({"op": "mls.tidy", "chat": name(&chat)}));
        self.run();
    }

    fn bring(&mut self, i: usize, chat: ChatId, account: Account) {
        assert_eq!(self.edit(i, chat, Edit::Invite(account)), None);
        self.enter(chat, account);
        self.tidy(i, chat);
    }

    fn put(&mut self, i: usize, chat: ChatId, content: Content) -> MessageId {
        self.clients[i].store.write(&chat, content).unwrap()
    }

    fn say(&mut self, i: usize, chat: ChatId, text: &str) -> MessageId {
        let id = self.put(i, chat, words(text));
        self.run();
        id
    }

    fn seen(&self, i: usize, chat: ChatId) -> Vec<String> {
        let show = |event: Event| {
            let who: String = event.who.iter().map(|who| who[..2].to_string()).collect();
            format!("{:?} {who}{}", event.what, event.text.unwrap_or_default())
        };
        let all = self.clients[i].store.messages(&chat, i64::MAX, 100).unwrap();
        all.into_iter().flat_map(|m| m.text.into_iter().chain(m.events.into_iter().map(show))).collect()
    }

    fn roster(&self, i: usize, chat: ChatId) -> Roster {
        self.clients[i].store.roster(&chat).unwrap().unwrap()
    }

    fn info(&self, i: usize, chat: ChatId) -> ChatInfo {
        self.clients[i].store.chats().unwrap().into_iter().find(|info| info.uuid == chat).unwrap()
    }

    fn all(accounts: &[Account]) -> Self {
        let mut net = Self::new(accounts);
        (0..accounts.len()).for_each(|i| net.connect(i));
        net
    }
}

/// Alice with two devices, Bob, Carla. Bob comes, then Carla, then Bob is removed.
fn story(cut: Option<usize>) -> (Net, ChatId) {
    let mut net = Net::all(&[ALICE, ALICE, BOB, CARLA]);
    net.cut = cut;
    let chat = net.found(0);
    net.say(0, chat, "one");
    assert_eq!(net.edit(0, chat, Edit::Invite(BOB)), None);
    net.say(1, chat, "two");
    net.enter(chat, BOB);
    net.tidy(1, chat);
    net.say(2, chat, "three");
    net.bring(0, chat, CARLA);
    net.say(3, chat, "four");
    net.leave(chat, BOB, false);
    net.say(3, chat, "five");
    net.say(0, chat, "six");
    (net, chat)
}

#[test]
fn whoever_comes_and_goes() {
    let (mut net, chat) = story(None);
    assert_eq!(net.seen(0, chat), ["Created Baugruppe", "one", "two", "Joined b0", "three", "Joined c0", "four", "Gone b0", "five", "six"]);
    assert_eq!(net.seen(1, chat), net.seen(0, chat)[1..]);
    assert_eq!(net.seen(2, chat), ["Joined b0", "three", "Joined c0", "four"], "nothing before and nothing after");
    assert_eq!(net.seen(3, chat), ["Joined c0", "four", "Gone b0", "five", "six"]);
    // the name came from the friend, not from the server
    let invitation = net.clients[2].store.messages(&ALICE, i64::MAX, 10).unwrap().remove(0);
    assert!(invitation.kind == Kind::Invite && invitation.invite == Some(chat) && invitation.text.as_deref() == Some("Baugruppe"));
    for entry in &net.sent {
        let data = B64.decode(entry["data"].as_str().unwrap()).unwrap();
        assert!(!entry.to_string().contains("Baugruppe") && !data.windows(9).any(|part| part == b"Baugruppe"));
    }
    // it stays readable, but nothing can be written there
    assert!(net.info(2, chat).gone && !net.info(0, chat).gone);
    assert!(net.clients[2].store.write(&chat, words("x")).err() == Some(Error::Invalid));
    // and comes back
    net.bring(0, chat, BOB);
    net.say(2, chat, "again");
    assert_eq!(net.seen(2, chat).last(), net.seen(3, chat).last());
    assert!(!net.info(2, chat).gone);
    net.leave(chat, BOB, false);
    net.run();
    net.clients[2].store.forget_chat(&chat).unwrap();
    assert!(net.clients[2].store.chats().unwrap().iter().all(|info| info.uuid != chat));
}

/// Also with a server that hands everything to everybody.
#[test]
fn a_server_cannot_let_anybody_read() {
    let mut net = Net::all(&[ALICE, BOB, CARLA]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    net.say(0, chat, "before");
    let first = net.sent.len();
    net.bring(0, chat, CARLA);
    let secret = net.sent[..first].to_vec();
    secret.into_iter().filter(|entry| entry["chat"] == name(&chat)).for_each(|entry| net.leak(2, entry));
    net.run();
    assert!(!net.seen(2, chat).contains(&"before".into()));

    let mut net = Net::all(&[ALICE, BOB, CARLA]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    net.bring(0, chat, CARLA);
    let first = net.sent.len();
    net.leave(chat, BOB, true);
    net.say(0, chat, "after");
    net.say(2, chat, "and more");
    let secret = net.sent[first..].to_vec();
    assert!(secret.len() >= 3);
    // without the commit he is in the old epoch, with it he is out
    secret.iter().skip(1).chain(&secret).cloned().for_each(|entry| net.leak(1, entry));
    net.run();
    assert!(net.seen(1, chat).iter().all(|text| text != "after" && text != "and more"), "{:?}", net.seen(1, chat));
    assert_eq!(net.seen(2, chat)[1..], ["Gone b0", "after", "and more"]);
}

#[test]
fn somebody_the_server_invented() {
    let mut net = Net::all(&[ALICE, BOB, CARLA]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    net.enter(chat, CARLA); // nobody invited her
    net.tidy(0, chat);
    net.say(0, chat, "only us");
    assert!(net.roster(0, chat).player(&CARLA).is_none());
    assert!(!net.chats[&name(&chat)].members.contains_key(&net.id(2)));
    assert_eq!(net.seen(1, chat).last().unwrap(), "only us");
    assert!(net.seen(2, chat).is_empty());
}

/// Wherever the connection breaks: nothing is lost and nothing is there twice.
#[test]
fn a_broken_connection_changes_nothing() {
    let (net, chat) = story(None);
    let all = net.requests.len();
    let expected = net.seen(0, chat);
    assert!(all > 20);
    for cut in 1..=all {
        let (net, chat) = story(Some(cut));
        assert_eq!(net.cut, None);
        let words = |i: usize| net.seen(i, chat).into_iter().filter(|text| !text.contains(' ')).collect::<Vec<_>>();
        assert_eq!(net.seen(0, chat), expected, "broken at {cut}: {:?}", net.requests);
        assert_eq!(words(1), words(0), "broken at {cut}");
        assert_eq!(words(2), ["three", "four"], "broken at {cut}");
        assert_eq!(words(3), ["four", "five", "six"], "broken at {cut}");
        let invitations = net.clients[2].store.messages(&ALICE, i64::MAX, 10).unwrap();
        assert_eq!(invitations.len(), 1, "broken at {cut}");
    }
}

#[test]
fn wishes_and_rights() {
    let mut net = Net::all(&[ALICE, BOB, CARLA]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    net.bring(0, chat, CARLA);
    let forbidden = Some("group.forbidden".to_string());
    let requests = net.requests.len();
    assert_eq!(net.edit(1, chat, Edit::Info(info("Meins"))), forbidden);
    assert!(!net.requests[requests..].contains(&"mls.commit".into()));
    assert_eq!(net.edit(0, chat, Edit::Info(info("Neu"))), None);
    assert_eq!(net.edit(0, chat, Edit::Assign { account: BOB, role: MODERATOR }), None);
    assert_eq!(net.edit(1, chat, Edit::Assign { account: CARLA, role: MODERATOR }), forbidden);
    let role = Edit::SaveRole { id: 4, rights: 3, name: "Architekt".into(), icon: "bow".into(), color: 7 };
    assert_eq!(net.edit(0, chat, role), None);
    let acts = &net.chats[&name(&chat)].acts;
    assert_eq!(acts[2..], [
        json!({"info": true}),
        json!({"role": {"uuid": name(&BOB), "role": MODERATOR}}),
        json!({"roles": [[0, 127], [1, 127], [2, 99], [3, 0], [4, 3]]}),
    ]);
    for i in 0..3 {
        let roster = net.roster(i, chat);
        assert!(roster.info.name == "Neu" && roster.player(&BOB).unwrap().role == MODERATOR && roster.roles.len() == 5);
    }
    // the server says no: that is the end of it, and what is written still goes out
    net.refuse = Some(("mls.commit", "rate.invites"));
    net.clients[0].courier.edit(&chat, Edit::Info(info("Später")));
    net.run();
    assert!(net.clients[0].done.is_empty(), "it only takes longer");
    net.now += 2000;
    net.run();
    assert!(net.roster(1, chat).info.name == "Später");
    net.clients[0].done.clear();
    net.refuse = Some(("mls.commit", "group.full"));
    net.put(0, chat, words("text"));
    assert_eq!(net.edit(0, chat, Edit::Info(info("Nie"))), Some("group.full".into()));
    assert!(net.roster(0, chat).info.name == "Später" && net.seen(1, chat).last().unwrap() == "text");
    // a group that could not be made is not there
    net.refuse = Some(("mls.create", "limit.groups"));
    let client = &mut net.clients[0];
    let (other, wish) = client.courier.found(&mut client.store, info("Zweite")).unwrap();
    assert_eq!(net.result(0, wish), Some("limit.groups".into()));
    assert!(net.clients[0].store.chats().unwrap().iter().all(|info| info.uuid != other));
}

/// Somebody with another program: every device looks at each change itself.
#[test]
fn forged_changes_are_refused() {
    let mut net = Net::all(&[ALICE, BOB, CARLA]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    net.bring(0, chat, CARLA);
    let mut roster = net.roster(1, chat);
    for player in &mut roster.players {
        player.role = if player.account == BOB { OWNER } else { MEMBER };
    }
    let commit = net.clients[1].store.forge(&chat, &roster);
    let server = net.chats.get_mut(&name(&chat)).unwrap();
    let entry = json!({"group": server.group, "epoch": server.epoch, "kind": "commit", "id": B64.encode([5; 16])});
    server.epoch += 1;
    let others = [net.id(0), net.id(2)].into();
    net.deliver(1, &name(&chat).into(), &others, entry, &B64.encode(commit).into());
    net.run();
    assert!(net.roster(0, chat).owner() == Some(&ALICE) && net.roster(2, chat).owner() == Some(&ALICE));
    assert_eq!(net.requests.iter().filter(|request| *request == "mls.lost").count(), 2);
    // without him it goes on, in a new group with the same players
    net.leave(chat, BOB, false);
    net.say(0, chat, "ohne ihn");
    net.say(2, chat, "ja");
    assert_eq!(net.seen(0, chat).last(), net.seen(2, chat).last());
    assert!(net.roster(2, chat).players.len() == 2);
}

#[test]
fn links_let_somebody_in() {
    let mut net = Net::all(&[ALICE, BOB, CARLA, DORA]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    let make = |net: &mut Net| {
        let client = &mut net.clients[0];
        let wish = client.courier.link(&client.store, &chat, 5, 99).unwrap();
        assert_eq!(net.result(0, wish), None);
        let (id, code) = net.clients[0].store.links(&chat).unwrap().pop().unwrap();
        let link = Link::parse(&code).unwrap();
        assert_eq!(link.id(), id);
        link
    };
    let link = make(&mut net);
    let act = net.chats[&name(&chat)].acts.last().unwrap()["link"].clone();
    assert_eq!((&act["id"], &act["uses"], &act["until"]), (&json!(name(&link.id())), &json!(5), &json!(99)));
    assert!(link.open(&chat, &B64.decode(act["data"].as_str().unwrap()).unwrap()).unwrap().name == "Baugruppe");
    let join = |net: &mut Net, who: Account, sig: [u8; 64]| {
        net.chats.get_mut(&name(&chat)).unwrap().joins.push((who, B64.encode(sig)));
        net.enter(chat, who);
        net.tidy(1, chat); // Bob may not invite, but he can see that the link is right
    };
    join(&mut net, CARLA, link.join(&chat, &CARLA));
    net.say(2, chat, "da bin ich");
    assert_eq!(net.seen(0, chat).last().unwrap(), "da bin ich");
    assert!(net.roster(0, chat).player(&CARLA).is_some_and(|player| player.role == MEMBER));
    // closed: also the server cannot open it again
    assert_eq!(net.edit(0, chat, Edit::DropLink(link.id())), None);
    join(&mut net, DORA, link.join(&chat, &DORA));
    net.say(0, chat, "ohne Dora");
    assert!(net.roster(0, chat).player(&DORA).is_none() && net.seen(3, chat).is_empty());
}

#[test]
fn a_group_without_its_owner() {
    let mut net = Net::all(&[ALICE, BOB, CARLA]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    net.bring(0, chat, CARLA);
    assert_eq!(net.edit(0, chat, Edit::Assign { account: CARLA, role: MODERATOR }), None);
    net.leave(chat, ALICE, false);
    net.tidy(1, chat);
    assert_eq!(net.chats[&name(&chat)].owner, Some(CARLA));
    assert!(net.roster(1, chat).owner() == Some(&CARLA) && net.roster(2, chat).owner() == Some(&CARLA));
    assert_eq!(net.edit(2, chat, Edit::Assign { account: BOB, role: OWNER }), None);
    assert!(net.roster(2, chat).owner() == Some(&BOB) && net.chats[&name(&chat)].owner == Some(BOB));
}

#[test]
fn another_device_of_a_player() {
    let mut net = Net::all(&[ALICE, BOB]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    net.say(0, chat, "one");
    let new = net.add(BOB);
    net.tell_lists();
    net.connect(new);
    net.run();
    assert!(!net.info(new, chat).ready && net.info(new, chat).roster.is_none());
    net.put(new, chat, words("two"));
    net.run();
    assert_eq!(net.clients[new].courier.problem(&chat), Some(Problem::Outside));
    net.changed(chat);
    net.tidy(0, chat);
    assert_eq!(net.clients[new].courier.problem(&chat), None);
    assert_eq!(net.seen(0, chat).last().unwrap(), "two");
    assert_eq!(net.seen(new, chat), ["two"], "nobody new came, and nothing old");
    assert!(net.info(new, chat).ready);
}

#[test]
fn new_keys_of_a_member() {
    let mut net = Net::all(&[ALICE, BOB, CARLA]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    net.bring(0, chat, CARLA);
    let list = DeviceList::first(CARLA, 2, identity(99).public(), 5, net.lists[&CARLA].devices.clone()).unwrap();
    let data = IdentityData { sig: identity(99).sign_list(&list).unwrap(), list: list.bytes(), blocked: vec![] };
    net.lists.insert(CARLA, list);
    net.changed(chat);
    let alice = &mut net.clients[0];
    alice.trust.check(&CARLA, &data).unwrap();
    alice.courier.trusted(&mut alice.store, &alice.trust, &CARLA).unwrap();
    net.put(0, chat, words("one"));
    net.run();
    let courier = &net.clients[0].courier;
    assert_eq!((courier.problem(&chat), courier.troublemakers(&chat)), (Some(Problem::Changed), &[CARLA][..]));
    assert_eq!(net.edit(0, chat, Edit::Info(info("x"))), Some("chat.keys_changed".into()));
    assert_ne!(net.seen(1, chat).last().unwrap(), "one");
    let alice = &mut net.clients[0];
    alice.trust.accept(&CARLA).unwrap();
    alice.courier.trusted(&mut alice.store, &alice.trust, &CARLA).unwrap();
    net.run();
    assert_eq!(net.seen(1, chat).last().unwrap(), "one");
    // Bob has not seen the new list yet: he asks for it before he writes
    net.put(1, chat, words("two"));
    net.run();
    assert_eq!(net.clients[1].courier.problem(&chat), Some(Problem::NoIdentity));
}

#[test]
fn mentions_and_moderation() {
    let mut net = Net::all(&[ALICE, BOB, CARLA]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    net.bring(0, chat, CARLA);
    let mention = Content::Text(Text { text: "@Bob schau".into(), quote: None, forwarded: false, mentions: vec![BOB], ..Text::default() });
    let hello = net.put(0, chat, mention);
    net.run();
    let shown = |net: &Net, i: usize| net.clients[i].store.message(&chat, &hello).unwrap().unwrap();
    assert!(shown(&net, 1).mentioned && !shown(&net, 2).mentioned && shown(&net, 2).mentions == [BOB]);
    assert!(shown(&net, 2).sender == Some(ALICE));
    assert_eq!((net.info(1, chat).mentions, net.info(2, chat).mentions, net.info(1, chat).unread), (1, 0, 1));
    // everybody has one reaction
    for (i, code) in [(0, 2), (1, 2), (2, 1)] {
        net.put(i, chat, Content::Reaction { target: hello, code });
        net.run();
    }
    assert!(shown(&net, 1).reactions == [Reaction { code: 1, by: vec![CARLA] }, Reaction { code: 2, by: vec![ALICE, BOB] }]);
    // nobody hears who has read what
    net.clients[1].store.read(&chat, true).unwrap();
    assert!(net.clients[1].store.queued().unwrap().is_empty() && net.info(1, chat).mentions == 0);

    let refused = |net: &mut Net, i: usize, content: Content| net.clients[i].store.write(&chat, content).is_err();
    assert!(refused(&mut net, 1, Content::Delete { target: hello }) && refused(&mut net, 1, Content::Pin { target: hello, on: true }));
    assert!(refused(&mut net, 1, Content::Invite { chat, name: "x".into() }));
    assert_eq!(net.edit(0, chat, Edit::Assign { account: BOB, role: MODERATOR }), None);
    net.put(1, chat, Content::Pin { target: hello, on: true });
    net.run();
    assert!(shown(&net, 2).pinned);
    // written while he was allowed to, sent when he was not any more
    net.cut(1);
    net.put(1, chat, Content::Delete { target: hello });
    assert_eq!(net.edit(0, chat, Edit::Assign { account: BOB, role: MEMBER }), None);
    net.connect(1);
    net.run();
    assert!(net.clients[1].store.queued().unwrap().is_empty() && shown(&net, 2).kind == Kind::Text);
    assert_eq!(net.edit(0, chat, Edit::Assign { account: BOB, role: MODERATOR }), None);
    net.put(1, chat, Content::Delete { target: hello });
    net.run();
    for i in 0..3 {
        assert!(shown(&net, i).kind == Kind::Deleted && shown(&net, i).mentions.is_empty() && !shown(&net, i).pinned);
    }
}

/// What launcher and game see of it.
#[test]
fn groups_as_commands() {
    let mut net = Net::all(&[ALICE, BOB]);
    let chat = net.found(0);
    net.bring(0, chat, BOB);
    let ask = |net: &mut Net, i: usize, command: Value| {
        let now = net.now;
        let client = &mut net.clients[i];
        run(&mut client.courier, &mut client.store, &client.trust, &command, now)
    };
    let id = name(&chat);
    let group = ask(&mut net, 1, json!({"do": "group", "uuid": id})).unwrap()["result"].clone();
    assert_eq!((&group["name"], &group["owner"], &group["rights"]), (&json!("Baugruppe"), &json!(name(&ALICE)), &json!(0)));
    assert_eq!(group["players"][1], json!({"uuid": name(&BOB), "role": MEMBER, "joined": true, "under": false}));
    let chats = ask(&mut net, 1, json!({"do": "chats"})).unwrap()["result"].clone();
    let shown = chats.as_array().unwrap().iter().find(|shown| shown["uuid"] == id).unwrap();
    assert_eq!((&shown["group"], &shown["name"], &shown["members"], &shown["gone"]), (&json!(true), &json!("Baugruppe"), &json!(2), &json!(false)));
    for bad in [
        json!({"do": "edit", "uuid": id, "kind": "nothing"}),
        json!({"do": "edit", "uuid": id, "kind": "invite", "who": "Carla"}),
        json!({"do": "edit", "uuid": id, "kind": "assign", "who": name(&BOB), "role": 300}),
        json!({"do": "found", "name": " ", "icon": "circle"}),
        json!({"do": "code", "code": "lumi1x"}),
    ] {
        assert_eq!(ask(&mut net, 0, bad.clone()).unwrap_err(), Error::Invalid, "{bad}");
    }
    let link = Link::create().unwrap();
    let data = B64.encode(link.seal(&chat, &info("Baugruppe")).unwrap());
    let look = ask(&mut net, 1, json!({"do": "code", "code": link.text(), "chat": id, "data": data})).unwrap()["result"].clone();
    assert_eq!((&look["lookup"], &look["info"]["name"]), (&json!(B64.encode(link.lookup())), &json!("Baugruppe")));
    assert_eq!(look["sig"], B64.encode(link.join(&chat, &BOB)));
}
