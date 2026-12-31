//! The players of a group, their roles and everything the server must not know or decide, see `docs/social-e2ee/GROUPS.md`.
//! It is part of the MLS group itself, so every device has the same one, and every device checks each change of it.

use std::collections::HashSet;

use crate::content::{clean, line};
use crate::chat::ServerGroup;
use crate::link;
use crate::wire::Reader;
use crate::{Account, Error, PublicKey, Result};

/// ID of a group, random.
pub type ChatId = [u8; 16];
pub type LinkId = [u8; 16];

pub const MAX_PLAYERS: usize = 100;
pub const MAX_ROLES: usize = 12;
pub const MAX_LINKS: usize = 10;
const MAX_DESCRIPTION: usize = 300;
const MAX_ROLE_NAME: usize = 20;
const MAX_ICON: usize = 24;
/// Bytes of the longest roster there can be.
const MAX_BYTES: usize = 32 * 1024;

pub const OWNER: u8 = 0;
pub const ADMIN: u8 = 1;
pub const MODERATOR: u8 = 2;
pub const MEMBER: u8 = 3;

pub const INVITE: u8 = 1;
pub const KICK: u8 = 2;
pub const ROLES: u8 = 4;
pub const INFO: u8 = 8;
pub const LINKS: u8 = 16;
pub const PIN: u8 = 32;
pub const DELETE: u8 = 64;
pub const ALL: u8 = 127;

/// What a group looks like.
#[derive(Clone, PartialEq, Eq)]
pub struct Info {
    pub name: String,
    pub description: String,
    pub icon: String,
    /// RGB
    pub color: u32,
}

#[derive(Clone, PartialEq, Eq)]
pub struct Role {
    pub id: u8,
    pub rights: u8,
    /// Empty: the first four have names in the language files.
    pub name: String,
    pub icon: String,
    pub color: u32,
}

#[derive(Clone, PartialEq, Eq)]
pub struct Player {
    pub account: Account,
    pub role: u8,
    /// Its devices are in the group; before that it is only invited.
    pub joined: bool,
    /// Signed with the key of a link, for the commit that adds the player.
    pub proof: Option<[u8; 64]>,
}

#[derive(Clone, PartialEq, Eq)]
pub struct LinkKey {
    pub id: LinkId,
    pub key: PublicKey,
}

/// Never holds anything that [`Roster::parse`] would refuse once it was in a group.
#[derive(Clone, PartialEq, Eq)]
pub struct Roster {
    pub chat: ChatId,
    pub info: Info,
    pub roles: Vec<Role>,
    /// In the order in which they were taken in.
    pub players: Vec<Player>,
    pub links: Vec<LinkKey>,
}

fn ensure(right: bool) -> Result<()> {
    if right { Ok(()) } else { Err(Error::Invalid) }
}

fn is_icon(icon: &str) -> bool {
    (1..=MAX_ICON).contains(&icon.len()) && icon.bytes().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b'_')
}

impl Info {
    /// Characters of the longest name.
    pub const MAX_NAME: usize = 32;

    /// Cleans what the player typed.
    pub(crate) fn checked(self) -> Result<Self> {
        let description = if self.description.trim().is_empty() { String::new() } else { clean(&self.description, MAX_DESCRIPTION)? };
        let info = Self { name: line(&self.name, Self::MAX_NAME)?, description, ..self };
        ensure(is_icon(&info.icon) && info.color <= 0xff_ffff)?;
        Ok(info)
    }

    pub(crate) fn write(&self, out: &mut Vec<u8>) {
        short(out, &self.name);
        out.extend_from_slice(&(self.description.len() as u16).to_be_bytes());
        out.extend_from_slice(self.description.as_bytes());
        short(out, &self.icon);
        out.extend_from_slice(&self.color.to_be_bytes());
    }

    pub(crate) fn read(reader: &mut Reader) -> Result<Self> {
        let name = short_text(reader)?;
        let n = usize::from(u16::from_be_bytes(reader.take()?));
        let info = Self { name, description: reader.text(n)?, icon: short_text(reader)?, color: reader.u32()? };
        // only what a client of ours writes: nobody gets a name that looks like something else
        ensure(info.clone().checked()? == info)?;
        Ok(info)
    }
}

impl Role {
    fn checked(self) -> Result<Self> {
        let name = if self.id <= MEMBER && self.name.trim().is_empty() { String::new() } else { line(&self.name, MAX_ROLE_NAME)? };
        let rights = self.rights & ALL;
        ensure(is_icon(&self.icon) && self.color <= 0xff_ffff && rights == self.rights && (self.id != OWNER || rights == ALL))?;
        Ok(Self { name, ..self })
    }
}

/// Something the player wants to change in a group. Goes into a commit, together with what the server has to know of it.
#[derive(Clone, PartialEq, Eq)]
pub enum Edit {
    Info(Info),
    Invite(Account),
    /// [`OWNER`]: the group is handed over.
    Assign { account: Account, role: u8 },
    /// With [`Roster::free_role`] a new one.
    SaveRole { id: u8, rights: u8, name: String, icon: String, color: u32 },
    DropRole(u8),
    AddLink(LinkKey),
    DropLink(LinkId),
}

impl Roster {
    /// A group of one player.
    pub fn new(chat: ChatId, info: Info, owner: Account) -> Result<Self> {
        let role = |id, rights, icon: &str, color| Role { id, rights, name: String::new(), icon: icon.into(), color };
        let roles = vec![
            role(OWNER, ALL, "crown", 0xf5_b342),
            role(ADMIN, ALL, "shield", 0xe0_5d5d),
            role(MODERATOR, INVITE | KICK | PIN | DELETE, "star", 0x3d_a5f4),
            role(MEMBER, 0, "circle", 0x98_a1ad),
        ];
        let players = vec![Player { account: owner, role: OWNER, joined: true, proof: None }];
        Self { chat, info: info.checked()?, roles, players, links: vec![] }.checked()
    }

    pub fn player(&self, account: &Account) -> Option<&Player> {
        self.players.iter().find(|player| player.account == *account)
    }

    /// A player whose devices may be in the group.
    pub(crate) fn has(&self, account: &Account) -> bool {
        self.player(account).is_some_and(|player| player.joined)
    }

    fn role(&self, id: u8) -> Option<&Role> {
        self.roles.iter().find(|role| role.id == id)
    }

    fn of_role(&self, id: u8) -> u8 {
        self.role(id).map_or(0, |role| role.rights)
    }

    /// What a player may do.
    pub fn rights(&self, account: &Account) -> u8 {
        self.player(account).filter(|player| player.joined).map_or(0, |player| self.of_role(player.role))
    }

    pub fn owner(&self) -> Option<&Account> {
        self.players.iter().find(|player| player.role == OWNER).map(|player| &player.account)
    }

    /// Who owns the group after its owner is gone: the first one with the most rights.
    fn heir(&self, stay: impl Fn(&Account) -> bool) -> Option<Account> {
        let mut best: Option<(u32, Account)> = None;
        for player in self.players.iter().filter(|player| player.joined && player.role != OWNER && stay(&player.account)) {
            let rights = self.of_role(player.role).count_ones();
            if best.is_none_or(|(most, _)| rights > most) {
                best = Some((rights, player.account));
            }
        }
        best.map(|(_, account)| account)
    }

    /// Whether `by` may turn this roster into `new`. Every device decides that for itself and all come to the same result:
    /// nothing in here depends on a clock or on the server.
    pub(crate) fn check(&self, new: &Self, by: &Account) -> Result<()> {
        let author = self.player(by).filter(|player| player.joined).ok_or(Error::Invalid)?;
        let mine = self.of_role(author.role);
        let owner = author.role == OWNER;
        let may = |right: u8| mine & right != 0;
        // really less than the own rights: equals cannot do anything to each other
        let under = |rights: u8| self.over(author.role, rights);
        ensure(self.chat == new.chat && new.has(by) && (self.info == new.info || may(INFO)))?;

        for old in &self.roles {
            match new.role(old.id) {
                Some(now) if now == old => {}
                Some(now) => ensure(may(ROLES) && under(old.rights) && under(now.rights))?,
                None => ensure(may(ROLES) && under(old.rights))?,
            }
        }
        for now in new.roles.iter().filter(|now| self.role(now.id).is_none()) {
            ensure(may(ROLES) && under(now.rights))?;
        }

        // who came later stays behind who came earlier: the order says who inherits the group
        let place = |player: &Player| self.players.iter().position(|old| old.account == player.account).unwrap_or(usize::MAX);
        ensure(new.players.iter().map(place).is_sorted())?;
        let gone = self.owner().is_none_or(|owner| new.player(owner).is_none());
        for now in &new.players {
            let Some(old) = self.player(&now.account) else {
                ensure(now.role == MEMBER)?;
                match &now.proof {
                    Some(proof) => ensure(self.links.iter().any(|l| link::joins(&l.key, &self.chat, &now.account, proof)))?,
                    None => ensure(may(INVITE) && !now.joined)?,
                }
                continue;
            };
            ensure(now.joined || !old.joined)?;
            if now.role == old.role {
                continue;
            }
            ensure(if now.role == OWNER {
                owner || gone && self.heir(|account| new.player(account).is_some()) == Some(now.account)
            } else if old.role == OWNER {
                owner
            } else {
                let dropped = new.role(old.role).is_none() && now.role == MEMBER;
                dropped || may(ROLES) && under(self.of_role(old.role)) && under(new.of_role(now.role))
            })?;
        }
        ensure(may(LINKS) || new.links.iter().all(|link| self.links.contains(link)))
    }

    /// ID for a new role.
    pub fn free_role(&self) -> Option<u8> {
        (MEMBER + 1..=u8::MAX).find(|id| self.role(*id).is_none()).filter(|_| self.roles.len() < MAX_ROLES)
    }

    /// Whether a player is above another one: may remove it, and change its role within the own rights.
    pub fn above(&self, by: &Account, other: &Account) -> bool {
        let (Some(author), Some(player)) = (self.player(by).filter(|player| player.joined), self.player(other)) else { return false };
        author.account != player.account && player.role != OWNER && self.over(author.role, self.of_role(player.role))
    }

    /// Whether players of the first role may hand out these rights.
    pub fn over(&self, role: u8, rights: u8) -> bool {
        let mine = self.of_role(role);
        role == OWNER || rights != mine && rights & !mine == 0
    }

    /// This roster with a change of the player `by`, the same one if it is already like that. `Invalid` if it is not allowed.
    pub(crate) fn edited(&self, by: &Account, edit: &Edit) -> Result<Self> {
        let mut new = self.clone();
        match edit {
            Edit::Info(info) => new.info = info.clone().checked()?,
            Edit::Invite(account) => {
                ensure(!self.has(account))?;
                if self.player(account).is_none() {
                    new.players.push(Player { account: *account, role: MEMBER, joined: false, proof: None });
                }
            }
            Edit::Assign { account, role } => {
                ensure(account != by && self.role(*role).is_some() && (*role != OWNER || self.has(account)))?;
                for player in &mut new.players {
                    if player.account == *account {
                        player.role = *role;
                    } else if *role == OWNER && player.role == OWNER {
                        player.role = ADMIN;
                    }
                }
            }
            Edit::SaveRole { id, rights, name, icon, color } => {
                let role = Role { id: *id, rights: *rights, name: name.clone(), icon: icon.clone(), color: *color }.checked()?;
                match new.roles.iter_mut().find(|old| old.id == *id) {
                    Some(old) => *old = role,
                    None => {
                        new.roles.push(role);
                        new.roles.sort_by_key(|role| role.id);
                    }
                }
            }
            Edit::DropRole(id) => {
                ensure(*id > MEMBER)?;
                new.roles.retain(|role| role.id != *id);
                new.players.iter_mut().filter(|player| player.role == *id).for_each(|player| player.role = MEMBER);
            }
            Edit::AddLink(link) if self.links.contains(link) => {}
            Edit::AddLink(link) => new.links.push(link.clone()),
            Edit::DropLink(id) => new.links.retain(|link| link.id != *id),
        }
        let new = new.checked()?;
        self.check(&new, by)?;
        Ok(new)
    }

    /// This roster after what the server says: who is not there any more goes, and whoever used a link or accepted an
    /// invitation comes in once `ready` says that there are devices of that player. Links that ended make room for others.
    pub(crate) fn tidied(&self, server: &ServerGroup, ready: impl Fn(&Account) -> bool) -> Self {
        let ServerGroup { players, invited, joins, links, .. } = server;
        let mut new = self.clone();
        new.links.retain(|link| links.as_ref().is_none_or(|links| links.contains(&link.id)));
        new.players.iter_mut().for_each(|player| player.proof = None);
        new.players.retain(|player| players.contains(&player.account) || !player.joined && invited.contains(&player.account));
        for player in &mut new.players {
            player.joined |= players.contains(&player.account) && ready(&player.account);
        }
        for (account, proof) in joins {
            let right = || self.links.iter().any(|link| link::joins(&link.key, &self.chat, account, proof));
            if new.players.len() < MAX_PLAYERS && new.player(account).is_none() && players.contains(account) && ready(account) && right() {
                new.players.push(Player { account: *account, role: MEMBER, joined: true, proof: Some(*proof) });
            }
        }
        if new.owner().is_none() {
            let heir = self.heir(|account| new.player(account).is_some());
            new.players.iter_mut().filter(|player| Some(player.account) == heir).for_each(|player| player.role = OWNER);
        }
        new
    }

    fn checked(self) -> Result<Self> {
        Self::parse(&self.bytes())
    }

    pub(crate) fn bytes(&self) -> Vec<u8> {
        let mut out = vec![1];
        out.extend_from_slice(&self.chat);
        self.info.write(&mut out);
        out.push(self.roles.len() as u8);
        for role in &self.roles {
            out.extend_from_slice(&[role.id, role.rights]);
            short(&mut out, &role.name);
            short(&mut out, &role.icon);
            out.extend_from_slice(&role.color.to_be_bytes());
        }
        out.push(self.players.len() as u8);
        for player in &self.players {
            out.extend_from_slice(&player.account);
            out.extend_from_slice(&[player.role, u8::from(player.joined), u8::from(player.proof.is_some())]);
            out.extend_from_slice(player.proof.as_ref().map_or(&[], |proof| proof.as_slice()));
        }
        out.push(self.links.len() as u8);
        for link in &self.links {
            out.extend_from_slice(&link.id);
            out.extend_from_slice(&link.key);
        }
        out
    }

    /// Accepts exactly what [`bytes`](Self::bytes) writes.
    pub(crate) fn parse(bytes: &[u8]) -> Result<Self> {
        ensure(bytes.len() <= MAX_BYTES)?;
        let mut reader = Reader(bytes);
        ensure(reader.u8()? == 1)?;
        let chat = reader.take()?;
        let info = Info::read(&mut reader)?;
        let count = usize::from(reader.u8()?);
        ensure(count <= MAX_ROLES)?;
        let mut roles: Vec<Role> = Vec::with_capacity(count);
        for _ in 0..count {
            let role = Role {
                id: reader.u8()?,
                rights: reader.u8()?,
                name: short_text(&mut reader)?,
                icon: short_text(&mut reader)?,
                color: reader.u32()?,
            };
            ensure(roles.last().is_none_or(|last| last.id < role.id) && role.clone().checked()? == role)?;
            roles.push(role);
        }
        ensure((OWNER..=MEMBER).all(|id| roles.get(usize::from(id)).is_some_and(|role| role.id == id)))?;
        let count = usize::from(reader.u8()?);
        ensure((1..=MAX_PLAYERS).contains(&count))?;
        let mut players: Vec<Player> = Vec::with_capacity(count);
        for _ in 0..count {
            let account = reader.take()?;
            let role = reader.u8()?;
            let joined = reader.flag()?;
            let proof = if reader.flag()? { Some(reader.take()?) } else { None };
            ensure(roles.iter().any(|known| known.id == role))?;
            players.push(Player { account, role, joined, proof });
        }
        ensure(players.iter().map(|player| player.account).collect::<HashSet<_>>().len() == count)?;
        let mut owners = players.iter().filter(|player| player.role == OWNER);
        ensure(owners.next().is_some_and(|owner| owner.joined) && owners.next().is_none())?;
        let count = usize::from(reader.u8()?);
        ensure(count <= MAX_LINKS)?;
        let mut links: Vec<LinkKey> = Vec::with_capacity(count);
        for _ in 0..count {
            let link = LinkKey { id: reader.take()?, key: reader.take()? };
            ensure(links.iter().all(|other| other.id != link.id))?;
            links.push(link);
        }
        reader.end()?;
        Ok(Self { chat, info, roles, players, links })
    }
}

fn short(out: &mut Vec<u8>, text: &str) {
    out.push(text.len() as u8);
    out.extend_from_slice(text.as_bytes());
}

fn short_text(reader: &mut Reader) -> Result<String> {
    let n = usize::from(reader.u8()?);
    reader.text(n)
}
