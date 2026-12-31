//! Who may change what in a group, and the formats of `docs/social-e2ee/GROUPS.md`. Without any database.

use super::{ALICE, BOB};
use crate::roster::{ADMIN, ALL, DELETE, INFO, INVITE, KICK, LINKS, MEMBER, MODERATOR, OWNER, PIN, ROLES};
use crate::*;

const CHAT: ChatId = [9; 16];
const CARLA: Account = [0xc0; 16];
const DORA: Account = [0xd0; 16];
const EVE: Account = [0xe0; 16];

fn info(name: &str) -> Info {
    Info { name: name.into(), description: "Wir bauen".into(), icon: "sword".into(), color: 0x12_3456 }
}

fn player(account: Account, role: u8) -> Player {
    Player { account, role, joined: true, proof: None }
}

/// Alice owns it, Bob is an administrator, Carla a moderator, Dora a member, Eve is invited.
fn group() -> Roster {
    let mut roster = Roster::new(CHAT, info("Bau"), ALICE).unwrap();
    roster.players.extend([player(BOB, ADMIN), player(CARLA, MODERATOR), player(DORA, MEMBER)]);
    roster.players.push(Player { joined: false, ..player(EVE, MEMBER) });
    roster
}

fn may(by: Account, change: impl FnOnce(&mut Roster)) -> bool {
    let old = group();
    let mut new = old.clone();
    change(&mut new);
    assert!(new != old, "something has to be different");
    old.check(&new, &by).is_ok()
}

fn role(roster: &mut Roster, account: Account) -> &mut u8 {
    &mut roster.players.iter_mut().find(|player| player.account == account).unwrap().role
}

/// Alice, Bob, Carla, Dora, Eve.
fn who(change: impl Fn(&mut Roster)) -> [bool; 5] {
    [ALICE, BOB, CARLA, DORA, EVE].map(|by| may(by, &change))
}

#[test]
fn everybody_may_only_do_what_the_role_says() {
    let (yes, no) = (true, false);
    assert_eq!(who(|r| r.info.name = "Neu".into()), [yes, yes, no, no, no]);
    assert_eq!(who(|r| r.info.color = 1), [yes, yes, no, no, no]);
    // players
    let new = |joined| Player { joined, ..player([7; 16], MEMBER) };
    assert_eq!(who(|r| r.players.push(new(false))), [yes, yes, yes, no, no]);
    assert_eq!(who(|r| r.players.push(new(true))), [no; 5], "nobody comes in without having been asked");
    assert_eq!(who(|r| r.players.push(Player { role: MODERATOR, ..new(false) })), [no; 5]);
    assert_eq!(who(|r| r.players.insert(1, new(false))), [no; 5], "the order says who inherits the group");
    assert_eq!(who(|r| r.players.swap(2, 3)), [no; 5]);
    assert_eq!(who(|r| r.players[4].joined = true), [yes, yes, yes, yes, no]);
    assert_eq!(who(|r| r.players[3].joined = false), [no; 5]);
    // whoever leaves is taken out by another one, whoever that is
    assert_eq!(who(|r| drop(r.players.remove(3))), [yes, yes, yes, no, no]);
    // roles of players
    assert_eq!(who(|r| *role(r, DORA) = MODERATOR), [yes, yes, no, no, no]);
    assert_eq!(who(|r| *role(r, DORA) = ADMIN), [yes, no, no, no, no], "not more than under the own one");
    assert_eq!(who(|r| *role(r, BOB) = MEMBER), [yes, no, no, no, no]);
    assert_eq!(who(|r| *role(r, CARLA) = MEMBER), [yes, yes, no, no, no]);
    // roles
    let own = |rights| Role { id: 4, rights, name: "Architekt".into(), icon: "bow".into(), color: 5 };
    assert_eq!(who(|r| r.roles.push(own(INFO | PIN))), [yes, yes, no, no, no]);
    assert_eq!(who(|r| r.roles.push(own(ALL))), [yes, no, no, no, no]);
    assert_eq!(who(|r| r.roles[2].rights = INVITE | INFO), [yes, yes, no, no, no]);
    assert_eq!(who(|r| r.roles[1].rights = ALL & !KICK), [yes, no, no, no, no]);
    // links
    let link = LinkKey { id: [1; 16], key: [2; 32] };
    assert_eq!(who(|r| r.links.push(link.clone())), [yes, yes, no, no, no]);
    assert!([LINKS, DELETE, ROLES].iter().all(|right| group().rights(&BOB) & right != 0));
    // another group
    assert_eq!(who(|r| r.chat = [8; 16]), [no; 5]);
}

#[test]
fn the_owner_decides_who_follows() {
    let give = |to: Account| {
        move |r: &mut Roster| {
            *role(r, ALICE) = ADMIN;
            *role(r, to) = OWNER;
        }
    };
    assert_eq!(who(give(CARLA)), [true, false, false, false, false]);
    // without the owner nobody chooses: the first one with the most rights
    let gone = |to: Account| {
        move |r: &mut Roster| {
            r.players.remove(0);
            *role(r, to) = OWNER;
        }
    };
    assert_eq!(who(gone(BOB)), [false, true, true, true, false]);
    assert_eq!(who(gone(CARLA)), [false; 5]);
    assert_eq!(who(gone(DORA)), [false; 5]);
    // as long as the owner is there nobody takes it
    assert_eq!(who(|r| *role(r, ALICE) = MEMBER), [true, false, false, false, false]);
    let all = [ALICE, BOB, CARLA, DORA];
    let left = |players: &[Account]| {
        let server = ServerGroup { players: players.to_vec(), invited: vec![EVE], ..ServerGroup::default() };
        group().tidied(&server, |_| true)
    };
    assert!(left(&all).owner() == Some(&ALICE) && left(&all) == group());
    assert!(left(&[BOB, CARLA, DORA]).owner() == Some(&BOB));
    let last = left(&[DORA]);
    assert!(last.owner() == Some(&DORA) && last.players.len() == 2 && group().check(&last, &DORA).is_ok());
}

#[test]
fn wishes_of_the_player() {
    let edit = |by: Account, edit: Edit| group().edited(&by, &edit);
    assert!(edit(DORA, Edit::Info(info("x"))).is_err());
    assert!(edit(ALICE, Edit::Info(info(" \u{202e}Neu§4 \n Bau "))).unwrap().info.name == "Neu Bau");
    assert!(edit(ALICE, Edit::Info(info(" "))).is_err());
    assert!(edit(ALICE, Edit::Info(Info { icon: "../x".into(), ..info("x") })).is_err());
    assert!(edit(CARLA, Edit::Invite([7; 16])).unwrap().players.last().is_some_and(|p| p.account == [7; 16] && !p.joined));
    assert!(edit(CARLA, Edit::Invite(DORA)).is_err());
    // a second time it is already like that
    assert!(edit(CARLA, Edit::Invite(EVE)).unwrap() == group());
    assert!(edit(ALICE, Edit::Assign { account: ALICE, role: MEMBER }).is_err());
    assert!(edit(ALICE, Edit::Assign { account: EVE, role: OWNER }).is_err(), "not to somebody who is not there");
    let given = edit(ALICE, Edit::Assign { account: DORA, role: OWNER }).unwrap();
    assert!(given.owner() == Some(&DORA) && given.player(&ALICE).unwrap().role == ADMIN);
    let save = |id, rights, name: &str| Edit::SaveRole { id, rights, name: name.into(), icon: "bow".into(), color: 1 };
    assert_eq!(group().free_role(), Some(4));
    let with = edit(BOB, save(4, INVITE, "Architekt")).unwrap();
    assert!(with.roles.len() == 5 && with.free_role() == Some(5));
    assert!(edit(BOB, save(4, INVITE, " ")).is_err() && edit(ALICE, save(MODERATOR, INVITE, "")).is_ok());
    assert!(edit(ALICE, save(OWNER, INVITE, "")).is_err() && edit(ALICE, save(4, 128, "x")).is_err());
    let mut with = with.edited(&ALICE, &Edit::Assign { account: DORA, role: 4 }).unwrap();
    assert_eq!(with.rights(&DORA), INVITE);
    let without = with.edited(&BOB, &Edit::DropRole(4)).unwrap();
    assert!(without == group());
    assert!(with.edited(&BOB, &Edit::DropRole(MEMBER)).is_err());
    while let Some(id) = with.free_role() {
        with = with.edited(&ALICE, &save(id, 0, "x")).unwrap();
    }
    assert!(with.roles.len() == MAX_ROLES && with.edited(&ALICE, &save(200, 0, "x")).is_err());
    assert!(group().above(&BOB, &CARLA) && !group().above(&CARLA, &BOB) && !group().above(&BOB, &BOB) && !group().above(&BOB, &ALICE));
}

#[test]
fn links() {
    let link = Link::create().unwrap();
    let code = link.text();
    assert!(code.starts_with("lumi1") && code.len() < 45, "{code}");
    assert!(Link::parse(&format!(" {} ", code.to_uppercase())).unwrap().id() == link.id());
    let mut typo = code.clone().into_bytes();
    typo[10] = if typo[10] == b'q' { b'p' } else { b'q' };
    assert!(Link::parse(std::str::from_utf8(&typo).unwrap()).is_err() && Link::parse("lumi1").is_err() && Link::parse("").is_err());
    // the server knows only the hash of what asks for it
    assert!(link.id() != link.lookup()[..16] && link.lookup() != link.key().key);

    let sealed = link.seal(&CHAT, &info("Geheim")).unwrap();
    assert!(!sealed.windows(6).any(|part| part == b"Geheim"));
    assert!(link.open(&CHAT, &sealed).unwrap() == info("Geheim"));
    assert!(link.open(&[8; 16], &sealed).is_err() && Link::create().unwrap().open(&CHAT, &sealed).is_err());
    let longest = Info { name: "\u{1f600}".repeat(32), description: "\u{1f600}".repeat(300), ..info("x") };
    assert!(link.seal(&CHAT, &longest).unwrap().len() <= MAX_PREVIEW);

    let old = group().edited(&BOB, &Edit::AddLink(link.key())).unwrap();
    let new = |who: Account, proof: [u8; 64]| {
        let mut new = old.clone();
        new.players.push(Player { proof: Some(proof), ..player(who, MEMBER) });
        old.check(&new, &DORA).is_ok()
    };
    let who = [7; 16];
    assert!(new(who, link.join(&CHAT, &who)));
    assert!(!new(who, link.join(&CHAT, &BOB)), "of somebody else");
    assert!(!new(who, link.join(&[8; 16], &who)), "for another group");
    assert!(!new(who, Link::create().unwrap().join(&CHAT, &who)), "with a link nobody made");
    let closed = old.edited(&BOB, &Edit::DropLink(link.id())).unwrap();
    assert!(closed == group());
    let mut server = ServerGroup {
        players: vec![ALICE, BOB, CARLA, DORA, who],
        invited: vec![EVE],
        joins: vec![(who, link.join(&CHAT, &who))],
        links: Some(vec![link.id()]),
        ..ServerGroup::default()
    };
    assert!(old.tidied(&server, |_| true).player(&who).is_some_and(|player| player.joined));
    assert!(old.tidied(&server, |account| *account != who).player(&who).is_none(), "nobody without a device");
    assert!(closed.tidied(&server, |_| true).player(&who).is_none());
    // it ended, also for somebody who may not make any: the last one who came with it still comes in
    server.links = Some(vec![]);
    let ended = old.tidied(&server, |_| true);
    assert!(ended.links.is_empty() && ended.has(&who) && old.check(&ended, &DORA).is_ok());
    server.links = None;
    assert!(old.tidied(&server, |_| true).links == old.links);
}

#[test]
fn only_one_way_to_write_it() {
    let link = Link::create().unwrap();
    let mut roster = group().edited(&ALICE, &Edit::AddLink(link.key())).unwrap();
    roster.players.push(Player { proof: Some(link.join(&CHAT, &[7; 16])), ..player([7; 16], MEMBER) });
    let bytes = roster.bytes();
    assert!(Roster::parse(&bytes).unwrap() == roster);
    for end in 0..bytes.len() {
        assert!(Roster::parse(&bytes[..end]).is_err());
    }
    assert!(Roster::parse(&[&bytes[..], &[0]].concat()).is_err());
    for at in 0..bytes.len() {
        for bit in 0..8 {
            let mut other = bytes.clone();
            other[at] ^= 1 << bit;
            if let Ok(read) = Roster::parse(&other) {
                assert!(read.bytes() == other, "byte {at}");
            }
        }
    }
    let broken: [fn(&mut Roster); 7] = [
        |r| r.players.push(r.players[0].clone()),
        |r| r.players[1].role = OWNER,
        |r| r.players[0].role = ADMIN,
        |r| r.players[1].role = 77,
        |r| drop(r.roles.remove(3)),
        |r| r.links.push(r.links[0].clone()),
        |r| r.players.extend((0..100u8).map(|n| player([n; 16], MEMBER))),
    ];
    for (i, change) in broken.iter().enumerate() {
        let mut other = roster.clone();
        change(&mut other);
        assert!(Roster::parse(&other.bytes()).is_err(), "{i}");
    }
}
