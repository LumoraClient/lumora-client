//! Chats: an MLS group of all devices of both players, or of all players of a group, see `docs/social-e2ee/CHAT.md` and
//! `GROUPS.md`. A chat goes by the UUID of the other player or by the ID of the group; both are called `partner` here.
//!
//! The server decides only on the order. Who belongs to a group follows from the device lists the player accepted and, with
//! more than two players, from the roster in the group itself. Every member of the tree is checked against them.

use std::collections::{BTreeSet, HashMap};

use openmls::prelude::{tls_codec::DeserializeBytes, *};
use openmls_sqlite_storage::SqliteStorageProvider;
use rusqlite::{Connection, OptionalExtension};
use serde::Serialize;

use crate::content::{Content, MessageId, Parsed, Text};
use crate::frank::{self, Commitment, Proof};
use crate::history::{self, Author, ChatInfo, Delivery, Event, Evidence, Held, Hex, Kind, Message, What, WAITING};
use crate::package::{credential, key_package, SUITE};
use crate::roster::{ChatId, Edit, Info, LinkId, Roster, MAX_PLAYERS};
use crate::store::{capabilities, signer, Provider, ROSTER};
use crate::wire::{now_ms, random};
use crate::{db, device_id, Account, DeviceId, DeviceInfo, DeviceList, Error, Result, Store, MAX_DEVICES, MAX_KEY_PACKAGE};

pub type GroupId = [u8; 32];

/// Devices in a chat of two players, and in a group.
pub const MAX_MEMBERS: usize = 2 * MAX_DEVICES;
pub const MAX_GROUP_MEMBERS: usize = MAX_PLAYERS * MAX_DEVICES;
/// Bytes of an encrypted message, and of a commit or welcome.
pub const MAX_MESSAGE: usize = 20 * 1024;
pub const MAX_HANDSHAKE: usize = 32 * 1024;
/// The same in a group: everybody new gets the whole tree.
pub const MAX_GROUP_HANDSHAKE: usize = 256 * 1024;
/// Everything is filled up to a multiple of this, so a reaction looks like a short text.
const PADDING: usize = 512;
/// New keys after so many own messages, or after this time.
const RENEW_MESSAGES: i64 = 100;
const RENEW_MS: i64 = 7 * 24 * 60 * 60 * 1000;
/// What may wait to be sent in one chat.
const MAX_OUTBOX: i64 = 200;
/// New messages that are given back for notifications.
const MAX_NEW: usize = 50;

/// What the server says about the group of a chat.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ServerGroup {
    pub group: Option<GroupId>,
    pub epoch: u64,
    pub members: Vec<DeviceId>,
    /// Devices of the players that are not members and have packages.
    pub missing: Vec<DeviceId>,
    /// Only of a group: who is in it, who is invited, and who came with a link and is not in the roster yet.
    pub players: Vec<Account>,
    pub invited: Vec<Account>,
    pub joins: Vec<(Account, [u8; 64])>,
    /// The links that still count, or are needed for one of `joins`. `None`: the server does not say.
    pub links: Option<Vec<LinkId>>,
}

/// What has to be done before the next message.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Step {
    Ready,
    /// Entries of the server are still missing, or the answer to our own commit.
    Wait,
    /// The partner has no device that could read it.
    Alone,
    /// Another member has to let this device into the group first.
    Outside,
    /// A new group or a commit, with a package of each of these devices.
    Change { claim: Vec<DeviceId> },
}

/// A new group or a commit for the server.
#[derive(Clone, PartialEq, Eq)]
pub struct Change {
    pub id: MessageId,
    pub group: GroupId,
    /// Of the group the commit is for; a new group begins with 1.
    pub epoch: u64,
    /// Not there: a new group.
    pub commit: Option<Vec<u8>>,
    pub welcome: Option<Vec<u8>>,
    pub add: Vec<DeviceId>,
    pub remove: Vec<DeviceId>,
    /// What the player wanted is in it, or only what was necessary before that.
    pub edited: bool,
    /// The roster before and after it.
    pub rosters: Option<(Roster, Roster)>,
}

/// An encrypted message for the server.
#[derive(Clone, PartialEq, Eq)]
pub struct Sealed {
    pub id: MessageId,
    pub group: GroupId,
    pub epoch: u64,
    pub data: Vec<u8>,
    /// What the server confirms, so that a report can be proven.
    pub commitment: Commitment,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EntryKind {
    Message,
    Commit,
    Welcome,
}

/// What the server hands over, in its order. Without `data` it is one of this device.
#[derive(Clone, PartialEq, Eq)]
pub struct Entry {
    pub n: u64,
    pub partner: Account,
    /// The partner is a group.
    pub grouped: bool,
    pub group: GroupId,
    pub kind: EntryKind,
    pub id: MessageId,
    pub at: u64,
    pub data: Option<Vec<u8>>,
    /// Of a message.
    pub proof: Option<Proof>,
}

#[derive(Default, Serialize)]
pub struct Received {
    /// Everything up to this is stored: the server may delete it.
    #[serde(skip)]
    pub ack: u64,
    /// Chats that look different now.
    #[serde(skip)]
    pub chats: BTreeSet<Account>,
    /// Groups this device cannot use any more.
    #[serde(skip)]
    pub lost: Vec<(Account, bool, GroupId)>,
    /// Players with a device in no accepted list: maybe there is a newer one.
    #[serde(skip)]
    pub unknown: BTreeSet<Account>,
    /// New messages of partners, for notifications.
    pub new: Vec<Message>,
}

/// Chats with something to send.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Queued {
    pub partner: Account,
    pub grouped: bool,
    /// Nothing the player wrote: not worth a change of the group.
    pub only_receipts: bool,
}

/// The accepted lists of all players of a chat.
#[derive(Clone, Copy)]
pub struct Lists<'a> {
    pub mine: &'a DeviceList,
    pub others: &'a [DeviceList],
}

impl Lists<'_> {
    fn all(&self) -> impl Iterator<Item = &DeviceList> {
        std::iter::once(self.mine).chain(self.others)
    }

    fn has(&self, member: &Peer) -> bool {
        self.all().any(|list| listed(list, &member.account, &member.key))
    }

    fn devices(&self) -> impl Iterator<Item = (Account, DeviceId)> + '_ {
        self.all().flat_map(|list| list.devices.iter().map(|device| (list.account, device.id)))
    }

    fn of_others(&self, id: &DeviceId) -> bool {
        self.others.iter().any(|list| list.device(id).is_some())
    }
}

fn listed(list: &DeviceList, account: &Account, key: &[u8]) -> bool {
    list.account == *account && list.devices.iter().any(|device| device.key == key)
}

/// A leaf of the tree whose credential fits its key.
struct Peer {
    index: LeafNodeIndex,
    account: Account,
    id: DeviceId,
    key: Vec<u8>,
}

impl Peer {
    fn new(member: Member) -> Result<Self> {
        let content = BasicCredential::try_from(member.credential).map_err(|_| Error::Invalid)?;
        let key = member.signature_key.as_slice().try_into().map_err(|_| Error::Invalid)?;
        let id = device_id(&key);
        let account = content.identity().get(1..17).and_then(|account| account.try_into().ok()).ok_or(Error::Invalid)?;
        if content.identity() != credential(&account, &id) {
            return Err(Error::Invalid);
        }
        Ok(Self { index: member.index, account, id, key: member.signature_key })
    }
}

/// Only these two players, or those of the roster.
fn peers(members: impl Iterator<Item = Member>, me: &Account, partner: &Account, roster: Option<&Roster>) -> Result<Vec<Peer>> {
    let peers = members.map(Peer::new).collect::<Result<Vec<_>>>()?;
    let right = match roster {
        None => peers.len() <= MAX_MEMBERS && peers.iter().all(|peer| peer.account == *me || peer.account == *partner),
        Some(roster) => {
            let joined: BTreeSet<_> = roster.players.iter().filter(|player| player.joined).map(|player| &player.account).collect();
            peers.len() <= MAX_GROUP_MEMBERS && peers.iter().all(|peer| joined.contains(&peer.account))
        }
    };
    if right { Ok(peers) } else { Err(Error::Invalid) }
}

/// Nothing in the group we do not know: in a chat of two nothing at all, else the roster of exactly this chat.
fn roster_of(suite: Ciphersuite, extensions: &Extensions<GroupContext>, partner: &Account, grouped: bool) -> Result<Option<Roster>> {
    let mut all = extensions.iter();
    match (grouped, all.next(), all.next(), all.next()) {
        _ if suite != SUITE => Err(Error::Invalid),
        (false, None, ..) => Ok(None),
        (true, Some(Extension::RequiredCapabilities(needed)), Some(Extension::Unknown(ROSTER, data)), None) if *needed == required() => {
            let roster = Roster::parse(&data.0)?;
            if roster.chat == *partner { Ok(Some(roster)) } else { Err(Error::Invalid) }
        }
        _ => Err(Error::Invalid),
    }
}

/// The roster of a group that was checked when it came here.
fn own_roster(group: &MlsGroup, partner: &Account, grouped: bool) -> Result<Option<Roster>> {
    roster_of(group.ciphersuite(), group.extensions(), partner, grouped).map_err(|_| Error::Corrupt)
}

/// Every device in a group has to know rosters. Without this the roster could not be changed (RFC 9420, 12.1.7).
fn required() -> RequiredCapabilitiesExtension {
    RequiredCapabilitiesExtension::new(&[ExtensionType::Unknown(ROSTER)], &[], &[])
}

fn extension(roster: &Roster) -> Result<Extensions<GroupContext>> {
    let roster = Extension::Unknown(ROSTER, UnknownExtension(roster.bytes()));
    Extensions::from_vec(vec![Extension::RequiredCapabilities(required()), roster]).map_err(|_| Error::Invalid)
}

fn join_config() -> MlsGroupJoinConfig {
    MlsGroupJoinConfig::builder()
        .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
        .padding_size(PADDING)
        .max_past_epochs(0)
        .sender_ratchet_configuration(SenderRatchetConfiguration::new(0, 1000))
        .use_ratchet_tree_extension(true)
        .build()
}

struct Row {
    grouped: bool,
    /// The last one known, also of a group this device cannot use any more.
    roster: Option<Roster>,
    /// The player left the group or was removed.
    gone: bool,
    group: Option<GroupId>,
    next: Option<GroupId>,
    pending: Option<MessageId>,
    sent: i64,
    renewed: i64,
}

fn row(db: &Connection, partner: &Account) -> Result<Row> {
    let row = db
        .query_row(
            "SELECT group_id, next_id, pending, sent, renewed, grouped, gone, roster FROM lumora_chats WHERE partner = ?1",
            [partner.as_slice()],
            |row| {
                let chat = Row {
                    grouped: row.get(5)?,
                    roster: None,
                    gone: row.get(6)?,
                    group: row.get(0)?,
                    next: row.get(1)?,
                    pending: row.get(2)?,
                    sent: row.get(3)?,
                    renewed: row.get(4)?,
                };
                Ok((chat, row.get::<_, Option<Vec<u8>>>(7)?))
            },
        )
        .optional()?;
    let Some((chat, roster)) = row else {
        return Ok(Row { grouped: false, roster: None, gone: false, group: None, next: None, pending: None, sent: 0, renewed: 0 });
    };
    let roster = roster.map(|bytes| Roster::parse(&bytes).map_err(|_| Error::Corrupt)).transpose()?;
    Ok(Row { roster, ..chat })
}

impl Row {
    /// What a player may do here now.
    fn author(&self, account: Account, me: &Account) -> Author {
        let rights = self.grouped.then(|| self.roster.as_ref().map_or(0, |roster| roster.rights(&account)));
        Author { account, mine: account == *me, rights }
    }
}

fn save_roster(db: &Connection, partner: &Account, roster: &Roster) -> Result<()> {
    db.execute("UPDATE lumora_chats SET roster = ?2, gone = 0 WHERE partner = ?1", (partner.as_slice(), roster.bytes()))?;
    Ok(())
}

fn mls_id(id: &GroupId) -> openmls::prelude::GroupId {
    openmls::prelude::GroupId::from_slice(id)
}

fn drop_group(provider: &Provider, id: Option<GroupId>) -> Result<()> {
    if let Some(mut group) = id.map(|id| MlsGroup::load(provider.storage(), &mls_id(&id))).transpose()?.flatten() {
        group.delete(provider.storage())?;
    }
    Ok(())
}

impl Store {
    /// Begins a new group. It counts once the server has it, see [`chat_change`](Self::chat_change).
    pub fn found(&mut self, info: Info) -> Result<ChatId> {
        let chat: ChatId = random()?;
        let roster = Roster::new(chat, info, self.device.account)?;
        let tx = db::begin(&mut self.db)?;
        history::chat(&tx, &chat, true)?;
        save_roster(&tx, &chat, &roster)?;
        tx.commit()?;
        Ok(chat)
    }

    /// All groups the player is in, by the server. Of the others only what was written stays, and nothing of one the server
    /// never heard of.
    pub fn groups_are(&mut self, there: &[ChatId]) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        for chat in there {
            match history::chat(&tx, chat, true) {
                // the ID of a player: such a group cannot be used here
                Ok(()) | Err(Error::Invalid) => {}
                Err(error) => return Err(error),
            }
        }
        let known: Vec<(ChatId, bool)> = tx
            .prepare(
                "SELECT partner, group_id IS NULL AND NOT EXISTS (SELECT 1 FROM lumora_messages m WHERE m.partner = c.partner)
                 FROM lumora_chats c WHERE grouped = 1",
            )?
            .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))?
            .collect::<rusqlite::Result<_>>()?;
        let provider = Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&*tx) };
        for (chat, empty) in known.into_iter().filter(|(chat, _)| !there.contains(chat)) {
            take_back(&tx, &provider, &chat)?;
            drop_group(&provider, row(&tx, &chat)?.group)?;
            tx.execute("UPDATE lumora_chats SET group_id = NULL, gone = 1 WHERE partner = ?1", [chat.as_slice()])?;
            tx.execute("DELETE FROM lumora_outbox WHERE partner = ?1", [chat.as_slice()])?;
            tx.execute("DELETE FROM lumora_links WHERE partner = ?1", [chat.as_slice()])?;
            if empty {
                tx.execute("DELETE FROM lumora_chats WHERE partner = ?1", [chat.as_slice()])?;
            }
        }
        Ok(tx.commit()?)
    }

    /// A commit as another program could make it, with a roster that nobody has checked. The store forgets it at once.
    #[cfg(test)]
    pub(crate) fn forge(&mut self, chat: &ChatId, roster: &Roster) -> Vec<u8> {
        let tx = db::begin(&mut self.db).unwrap();
        let provider = Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&*tx) };
        let id = row(&tx, chat).unwrap().group.unwrap();
        let mut group = MlsGroup::load(provider.storage(), &mls_id(&id)).unwrap().unwrap();
        let signer = signer(&tx, &self.device).unwrap();
        let builder = group.commit_builder().force_self_update(true).propose_group_context_extensions(extension(roster).unwrap()).unwrap();
        let builder = builder.load_psks(provider.storage()).unwrap();
        let bundle = builder.build(provider.rand(), provider.crypto(), &signer, |_| true).unwrap().stage_commit(&provider).unwrap();
        bundle.into_contents().0.to_bytes().unwrap()
    }

    /// The last roster known of a group.
    pub fn roster(&self, chat: &ChatId) -> Result<Option<Roster>> {
        Ok(row(&self.db, chat)?.roster)
    }

    pub(crate) fn save_link(&mut self, chat: &ChatId, id: &LinkId, code: &str) -> Result<()> {
        self.db.execute("INSERT OR REPLACE INTO lumora_links (partner, id, code) VALUES (?1, ?2, ?3)", (chat.as_slice(), id.as_slice(), code))?;
        Ok(())
    }

    /// The codes of the links this device made.
    pub(crate) fn links(&self, chat: &ChatId) -> Result<Vec<(LinkId, String)>> {
        Ok(self
            .db
            .prepare_cached("SELECT id, code FROM lumora_links WHERE partner = ?1")?
            .query_map([chat.as_slice()], |row| Ok((row.get(0)?, row.get(1)?)))?
            .collect::<rusqlite::Result<_>>()?)
    }

    /// Whether the player may do this in a group as the server describes it. A change that is already made is allowed.
    pub(crate) fn allows(&self, chat: &ChatId, server: &ServerGroup, edit: &Edit) -> Result<bool> {
        let Some(roster) = row(&self.db, chat)?.roster else { return Ok(false) };
        let roster = roster.tidied(server, |_| true);
        Ok(roster.edited(&self.device.account, edit).is_ok())
    }

    pub(crate) fn grouped(&self, partner: &Account) -> Result<bool> {
        let grouped = self.db.query_row("SELECT grouped FROM lumora_chats WHERE partner = ?1", [partner.as_slice()], |row| row.get(0));
        Ok(grouped.optional()?.unwrap_or(false))
    }

    /// What the group of a chat needs before something can be sent or, with `edit`, changed.
    pub fn chat_step(&self, partner: &Account, lists: Lists, server: &ServerGroup, edit: bool) -> Result<Step> {
        let provider = Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&self.db) };
        Ok(plan(&self.db, &provider, &self.device, partner, lists, server, edit)?.step())
    }

    /// Makes what [`chat_step`](Self::chat_step) asked for out of the packages that could be claimed. `None`: with these
    /// there is nothing to change, the message can go out. `Invalid`: the player may not do what `edit` says.
    ///
    /// The change counts once its own entry comes back from the server; [`refused`](Self::refused) takes it back.
    pub fn chat_change(
        &mut self,
        partner: &Account,
        lists: Lists,
        server: &ServerGroup,
        packages: &[Vec<u8>],
        edit: Option<&Edit>,
    ) -> Result<Option<Change>> {
        let tx = db::begin(&mut self.db)?;
        let provider = Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&*tx) };
        let plan = plan(&tx, &provider, &self.device, partner, lists, server, edit.is_some())?;
        let (remove, stay, wanted, renew, group) = match plan {
            Plan::New { add } => (vec![], BTreeSet::new(), add, true, None),
            Plan::Commit { group, remove, stay, add, renew } => (remove, stay, add, renew, Some(group)),
            Plan::Ready | Plan::Alone | Plan::Outside | Plan::Wait => return Err(Error::Invalid),
        };
        let new = group.is_none();
        let edit = edit.filter(|_| !new);
        let mut added: Vec<(DeviceId, Account, KeyPackage)> = vec![];
        for bytes in packages.iter().filter(|bytes| bytes.len() <= MAX_KEY_PACKAGE) {
            // a package that is not right is left out, like a device without one
            let checked = lists.all().find_map(|list| Some((list.account, key_package(bytes, list, &[]).ok()?)));
            if let Some((account, (package, info))) = checked {
                let id = info.device.id;
                if wanted.contains(&id) && added.iter().all(|(other, ..)| *other != id) {
                    added.push((id, account, package));
                }
            }
        }
        let chat = row(&tx, partner)?;
        let known = match &group {
            Some(group) => own_roster(group, partner, chat.grouped)?,
            None => chat.roster.clone(),
        };
        let mut rosters = None;
        if let Some(old) = known.filter(|_| chat.grouped) {
            let me = &self.device.account;
            let ready = |account: &Account| account == me || stay.contains(account) || added.iter().any(|(_, other, _)| other == account);
            let mut next = old.tidied(server, ready);
            if let Some(edit) = edit {
                next = next.edited(me, edit)?;
            }
            // the others look at both together
            old.check(&next, me)?;
            rosters = Some((old, next));
        }
        let other_roster = rosters.as_ref().filter(|(old, next)| old != next).map(|(_, next)| next);
        let signer = signer(&tx, &self.device)?;
        let id: MessageId = random()?;
        if new && !chat.grouped && !added.iter().any(|(id, ..)| lists.of_others(id)) {
            return Err(Error::NotTrusted);
        }
        if !new && remove.is_empty() && added.is_empty() && !renew && other_roster.is_none() {
            return Ok(None);
        }
        let mut group = match group {
            Some(group) => *group,
            None => {
                let extensions = rosters.as_ref().map(|(_, next)| extension(next)).transpose()?;
                let config = MlsGroupCreateConfig::builder()
                    .with_group_context_extensions(extensions.unwrap_or_default())
                    .ciphersuite(SUITE)
                    .capabilities(capabilities())
                    .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
                    .padding_size(PADDING)
                    .max_past_epochs(0)
                    .sender_ratchet_configuration(SenderRatchetConfiguration::new(0, 1000))
                    .use_ratchet_tree_extension(true)
                    .build();
                let owner = CredentialWithKey {
                    credential: BasicCredential::new(credential(&self.device.account, &self.device.id)).into(),
                    signature_key: signer.public().into(),
                };
                drop_group(&provider, row(&tx, partner)?.next)?;
                MlsGroup::new_with_group_id(&provider, &signer, &config, mls_id(&random()?), owner).map_err(|_| Error::Io)?
            }
        };
        let group_id: GroupId = group.group_id().as_slice().try_into().map_err(|_| Error::Corrupt)?;
        let epoch = group.epoch().as_u64();
        let (add, key_packages): (Vec<_>, Vec<_>) = added.into_iter().map(|(id, _, package)| (id, package)).unzip();
        let mut builder = group
            .commit_builder()
            .force_self_update(true)
            .propose_removals(remove.iter().map(|peer| peer.index))
            .propose_adds(key_packages);
        if let Some(next) = other_roster.filter(|_| !new) {
            builder = builder.propose_group_context_extensions(extension(next)?).map_err(|_| Error::Invalid)?;
        }
        let bundle = builder
            .load_psks(provider.storage())
            .map_err(|_| Error::Io)?
            .build(provider.rand(), provider.crypto(), &signer, |_| true)
            .map_err(|_| Error::Invalid)?
            .stage_commit(&provider)
            .map_err(|_| Error::Io)?;
        let welcome = bundle.to_welcome_msg().map(|welcome| welcome.to_bytes()).transpose().map_err(|_| Error::Invalid)?;
        let commit = bundle.into_commit().to_bytes().map_err(|_| Error::Invalid)?;
        let max = if chat.grouped { MAX_GROUP_HANDSHAKE } else { MAX_HANDSHAKE };
        if commit.len() > max || welcome.as_ref().is_some_and(|welcome| welcome.len() > max) {
            return Err(Error::Invalid);
        }
        history::chat(&tx, partner, chat.grouped)?;
        if new {
            // nobody else is in it yet, so nobody has to agree
            group.merge_pending_commit(&provider).map_err(|_| Error::Io)?;
            tx.execute("UPDATE lumora_chats SET next_id = ?2 WHERE partner = ?1", (partner.as_slice(), group_id.as_slice()))?;
        }
        tx.execute("UPDATE lumora_chats SET pending = ?2 WHERE partner = ?1", (partner.as_slice(), id.as_slice()))?;
        tx.commit()?;
        Ok(Some(Change {
            id,
            group: group_id,
            epoch: if new { 1 } else { epoch },
            commit: (!new).then_some(commit),
            welcome,
            add,
            remove: remove.iter().map(|peer| peer.id).collect(),
            edited: edit.is_some(),
            rosters,
        }))
    }

    /// The server did not take this change, or does not have it: everything is as before it.
    pub fn refused(&mut self, partner: &Account, id: &MessageId) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        let provider = Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&*tx) };
        if row(&tx, partner)?.pending.as_ref() == Some(id) {
            take_back(&tx, &provider, partner)?;
        }
        Ok(tx.commit()?)
    }

    /// The changes whose answer is missing. After everything of the server was received, it never got them.
    pub fn unanswered(&self) -> Result<Vec<(Account, MessageId)>> {
        Ok(self
            .db
            .prepare("SELECT partner, pending FROM lumora_chats WHERE pending IS NOT NULL")?
            .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))?
            .collect::<rusqlite::Result<_>>()?)
    }

    /// Puts something the player wrote or did into the queue. A text is in the history from now on, everything else once
    /// the server has it.
    pub fn write(&mut self, partner: &Account, content: Content) -> Result<MessageId> {
        let content = content.checked()?;
        if *partner == self.device.account {
            return Err(Error::Invalid);
        }
        let tx = db::begin(&mut self.db)?;
        let chat = row(&tx, partner)?;
        if chat.gone {
            return Err(Error::Invalid);
        }
        history::chat(&tx, partner, chat.grouped)?;
        let author = chat.author(self.device.account, &self.device.account);
        history::check_target(&tx, partner, &author, &content)?;
        let id = random()?;
        queue(&tx, partner, &author, &id, &content)?;
        tx.commit()?;
        Ok(id)
    }

    /// Sends a text again that could not be sent.
    pub fn retry(&mut self, partner: &Account, id: &MessageId) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        let failed = history::written(&tx, partner, id, "mine = 1 AND state = 2")?.ok_or(Error::Invalid)?;
        let chat = row(&tx, partner)?;
        if chat.gone {
            return Err(Error::Invalid);
        }
        tx.execute("DELETE FROM lumora_messages WHERE partner = ?1 AND id = ?2", (partner.as_slice(), id.as_slice()))?;
        let author = chat.author(self.device.account, &self.device.account);
        queue(&tx, partner, &author, id, &Content::Text(failed))?;
        Ok(tx.commit()?)
    }

    /// Chats with something to send, the longest waiting first.
    pub fn queued(&self) -> Result<Vec<Queued>> {
        Ok(self
            .db
            .prepare_cached(
                "SELECT partner, min(receipt), (SELECT grouped FROM lumora_chats c WHERE c.partner = o.partner)
                 FROM lumora_outbox o GROUP BY partner ORDER BY min(n)",
            )?
            .query_map([], |row| Ok(Queued { partner: row.get(0)?, only_receipts: row.get(1)?, grouped: row.get(2)? }))?
            .collect::<rusqlite::Result<_>>()?)
    }

    /// The next message of a chat, encrypted. The same bytes again until its own entry comes back, as long as the group is
    /// the same. Refuses while a device is in the group that is in no accepted list.
    pub fn seal(&mut self, partner: &Account, lists: Lists) -> Result<Option<Sealed>> {
        let me = self.device.account;
        let tx = db::begin(&mut self.db)?;
        let next: Option<(i64, MessageId, Vec<u8>, Option<GroupId>, Option<i64>, Option<Vec<u8>>)> = tx
            .query_row(
                "SELECT n, id, content, group_id, epoch, data FROM lumora_outbox WHERE partner = ?1 ORDER BY n LIMIT 1",
                [partner.as_slice()],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?, row.get(5)?)),
            )
            .optional()?;
        let Some((n, id, content, old_group, old_epoch, old_data)) = next else { return Ok(None) };
        let chat = row(&tx, partner)?;
        check_lists(&self.device, partner, lists, chat.grouped)?;
        let group_id = chat.group.filter(|_| chat.pending.is_none()).ok_or(Error::Invalid)?;
        let provider = Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&*tx) };
        let mut group = MlsGroup::load(provider.storage(), &mls_id(&group_id))?.ok_or(Error::Corrupt)?;
        let roster = own_roster(&group, partner, chat.grouped)?;
        if !peers(group.members(), &me, partner, roster.as_ref())?.iter().all(|peer| lists.has(peer)) {
            return Err(Error::NotTrusted);
        }
        let epoch = group.epoch().as_u64();
        let commitment = frank::commitment(&content)?;
        if let Some(data) = old_data.filter(|_| old_group == Some(group_id) && old_epoch == Some(epoch as i64)) {
            return Ok(Some(Sealed { id, group: group_id, epoch, data, commitment }));
        }
        let signer = signer(&tx, &self.device)?;
        let data = group.create_message(&provider, &signer, &content).map_err(|_| Error::Io)?.to_bytes().map_err(|_| Error::Invalid)?;
        if data.len() > MAX_MESSAGE {
            return Err(Error::Invalid);
        }
        tx.execute("UPDATE lumora_outbox SET group_id = ?2, epoch = ?3, data = ?4 WHERE n = ?1", (n, group_id.as_slice(), epoch as i64, &data))?;
        tx.execute("UPDATE lumora_chats SET sent = sent + 1 WHERE partner = ?1", [partner.as_slice()])?;
        tx.commit()?;
        Ok(Some(Sealed { id, group: group_id, epoch, data, commitment }))
    }

    /// The server refuses this message for good. A text stays in the history as failed.
    pub fn failed(&mut self, id: &MessageId) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        tx.execute(
            "UPDATE lumora_messages SET state = 2 WHERE state = 0 AND mine = 1 AND id = ?1
             AND partner = (SELECT partner FROM lumora_outbox WHERE id = ?1)",
            [id.as_slice()],
        )?;
        tx.execute("DELETE FROM lumora_outbox WHERE id = ?1", [id.as_slice()])?;
        Ok(tx.commit()?)
    }

    /// The same for everything that waits in a chat: the player may not write there. Whether anything but receipts did.
    pub(crate) fn fail_all(&mut self, partner: &Account) -> Result<bool> {
        let tx = db::begin(&mut self.db)?;
        // an invitation (kind 7) is a message nobody wrote
        let written = tx.query_row(
            "SELECT count(*) > 0 FROM lumora_outbox WHERE partner = ?1 AND receipt = 0 AND substr(content, 2, 1) <> x'07'",
            [partner.as_slice()],
            |row| row.get(0),
        )?;
        tx.execute("UPDATE lumora_messages SET state = 2 WHERE partner = ?1 AND mine = 1 AND state = 0", [partner.as_slice()])?;
        tx.execute("DELETE FROM lumora_outbox WHERE partner = ?1", [partner.as_slice()])?;
        tx.commit()?;
        Ok(written)
    }

    /// The next message needs a new group.
    pub(crate) fn abandon(&mut self, partner: &Account) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        let provider = Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&*tx) };
        take_back(&tx, &provider, partner)?;
        drop_group(&provider, row(&tx, partner)?.group)?;
        tx.execute("UPDATE lumora_chats SET group_id = NULL WHERE partner = ?1", [partner.as_slice()])?;
        Ok(tx.commit()?)
    }

    /// Works through what the server handed over: all of it is stored when this returns, or nothing. `lists` gives the
    /// accepted devices of a player.
    pub fn receive(&mut self, entries: &[Entry], lists: &dyn Fn(&Account) -> Option<DeviceList>) -> Result<Received> {
        let tx = db::begin(&mut self.db)?;
        let mut last: u64 = tx.query_row("SELECT last FROM lumora_sync", [], |row| row.get::<_, i64>(0))? as u64;
        let mut work = Work {
            db: &tx,
            provider: Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&*tx) },
            me: self.device.account,
            groups: HashMap::new(),
            known: HashMap::new(),
            lists,
            out: Received::default(),
            new: vec![],
        };
        for entry in entries {
            // again after a lost connection, or a number no server of ours gives
            if entry.n <= last || entry.n >= WAITING as u64 || entry.partner == work.me {
                continue;
            }
            last = entry.n;
            tx.execute_batch("SAVEPOINT entry")?;
            match work.entry(entry) {
                Ok(()) => {}
                // the disk, not the entry: the server keeps it until next time
                Err(error @ (Error::Io | Error::Locked | Error::Corrupt | Error::Unavailable | Error::Newer)) => return Err(error),
                Err(Error::Invalid | Error::NotTrusted) => {
                    tx.execute_batch("ROLLBACK TO entry")?;
                    work.groups.remove(&entry.partner);
                    work.useless(entry)?;
                }
            }
            tx.execute_batch("RELEASE entry")?;
            work.out.chats.insert(entry.partner);
        }
        let (mut out, new) = (work.out, work.new);
        for (partner, id) in new.iter().rev().take(MAX_NEW).rev() {
            out.new.extend(history::one(&tx, partner, id)?.filter(|message| message.kind != Kind::Deleted));
        }
        tx.execute("UPDATE lumora_sync SET last = ?1", [last as i64])?;
        tx.commit()?;
        out.ack = last;
        Ok(out)
    }

    /// Shows what was held back and comes from devices that are accepted now. Gives back the chats that changed.
    pub fn review(&mut self, lists: &dyn Fn(&Account) -> Option<DeviceList>) -> Result<BTreeSet<Account>> {
        let mut out = BTreeSet::new();
        let tx = db::begin(&mut self.db)?;
        for held in history::held(&tx)? {
            if lists(&held.account).is_some_and(|list| listed(&list, &held.account, &held.key)) {
                if let Parsed::Known(id, content) = Content::parse(&held.content)? {
                    let author = row(&tx, &held.partner)?.author(held.account, &self.device.account);
                    history::apply(&tx, &held.partner, &author, held.n, held.at, &id, &content, Delivery::Sent)?;
                    history::prove(&tx, &held.partner, &author, held.at, &id, &content, &held.content, &held.stamp)?;
                }
                history::release(&tx, held.n)?;
                out.insert(held.partner);
            }
        }
        tx.commit()?;
        Ok(out)
    }

    pub fn chats(&self) -> Result<Vec<ChatInfo>> {
        history::chats(&self.db)
    }

    /// What the moderation needs to see that these messages were written like this, in the order they were sent. `Invalid` if one
    /// of them is not here any more.
    pub fn evidence(&self, partner: &Account, ids: &[MessageId]) -> Result<Vec<Evidence>> {
        let mut out = ids.iter().map(|id| history::evidence(&self.db, partner, id)?.ok_or(Error::Invalid)).collect::<Result<Vec<_>>>()?;
        out.sort_by_key(|one| one.at);
        Ok(out)
    }

    /// All about a text, to write it somewhere else.
    pub fn written(&self, partner: &Account, id: &MessageId) -> Result<Text> {
        history::written(&self.db, partner, id, "state < 2")?.ok_or(Error::Invalid)
    }

    /// The files of an own message that are with no other one.
    pub fn only_here(&self, partner: &Account, id: &MessageId) -> Result<Vec<[u8; 16]>> {
        let text = history::written(&self.db, partner, id, "mine")?.unwrap_or_default();
        let mut files: Vec<_> = text.files.iter().map(|file| file.id).collect();
        for at in (0..files.len()).rev() {
            if history::elsewhere(&self.db, partner, id, &files[at])? {
                files.remove(at);
            }
        }
        Ok(files)
    }

    /// Up to 100 messages before this place in the order, the oldest first.
    pub fn messages(&self, partner: &Account, before: i64, max: usize) -> Result<Vec<Message>> {
        history::page(&self.db, partner, before, max)
    }

    pub fn message(&self, partner: &Account, id: &MessageId) -> Result<Option<Message>> {
        history::one(&self.db, partner, id)
    }

    pub fn pins(&self, partner: &Account) -> Result<Vec<Message>> {
        history::pins(&self.db, partner)
    }

    pub fn search(&self, partner: Option<&Account>, text: &str, before: i64, max: usize) -> Result<Vec<Message>> {
        history::search(&self.db, partner, text, before, max)
    }

    /// The player has seen everything of a chat. `tell`: the partner may know.
    pub fn read(&mut self, partner: &Account, tell: bool) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        let chat = row(&tx, partner)?;
        if let Some(target) = history::read(&tx, partner, tell && !chat.grouped)? {
            // only the last one counts; what is encrypted already may be on its way
            tx.execute("DELETE FROM lumora_outbox WHERE partner = ?1 AND receipt = 1 AND data IS NULL", [partner.as_slice()])?;
            let author = chat.author(self.device.account, &self.device.account);
            queue(&tx, partner, &author, &random()?, &Content::Read { target })?;
        }
        Ok(tx.commit()?)
    }

    /// Removes a message from this device only.
    pub fn forget_message(&mut self, partner: &Account, id: &MessageId) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        let key = (partner.as_slice(), id.as_slice());
        let sending: bool =
            tx.query_row("SELECT count(*) > 0 FROM lumora_outbox WHERE partner = ?1 AND id = ?2 AND data IS NOT NULL", key, |row| row.get(0))?;
        if sending {
            return Err(Error::Invalid);
        }
        for table in ["lumora_outbox", "lumora_reactions", "lumora_messages"] {
            tx.execute(&format!("DELETE FROM {table} WHERE partner = ?1 AND id = ?2"), key)?;
        }
        Ok(tx.commit()?)
    }

    /// Removes all messages of a chat from this device only, and everything of a group the player is not in any more.
    pub fn forget_chat(&mut self, partner: &Account) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        history::clear(&tx, partner)?;
        tx.execute("DELETE FROM lumora_chats WHERE partner = ?1 AND gone = 1", [partner.as_slice()])?;
        Ok(tx.commit()?)
    }
}

fn queue(db: &Connection, partner: &Account, author: &Author, id: &MessageId, content: &Content) -> Result<()> {
    let waiting: i64 = db.query_row("SELECT count(*) FROM lumora_outbox WHERE partner = ?1", [partner.as_slice()], |row| row.get(0))?;
    if waiting >= MAX_OUTBOX {
        return Err(Error::Invalid);
    }
    db.execute(
        "INSERT INTO lumora_outbox (partner, id, receipt, content) VALUES (?1, ?2, ?3, ?4)",
        (partner.as_slice(), id.as_slice(), matches!(content, Content::Read { .. }), content.bytes(id)?),
    )?;
    if let Content::Text(_) = content {
        let n = WAITING + db.last_insert_rowid();
        history::apply(db, partner, author, n, now_ms() as i64, id, content, Delivery::Waiting)?;
    }
    Ok(())
}

/// Forgets the own change that is not decided.
fn take_back(db: &Connection, provider: &Provider, partner: &Account) -> Result<()> {
    let chat = row(db, partner)?;
    if chat.next.is_some() {
        drop_group(provider, chat.next)?;
    } else if let (Some(_), Some(id)) = (chat.pending, chat.group) {
        if let Some(mut group) = MlsGroup::load(provider.storage(), &mls_id(&id))? {
            group.clear_pending_commit(provider.storage())?;
        }
    }
    db.execute("UPDATE lumora_chats SET pending = NULL, next_id = NULL WHERE partner = ?1", [partner.as_slice()])?;
    Ok(())
}

enum Plan {
    Ready,
    Wait,
    Alone,
    Outside,
    New { add: Vec<DeviceId> },
    /// `stay`: the players whose devices stay in it.
    Commit { group: Box<MlsGroup>, remove: Vec<Peer>, stay: BTreeSet<Account>, add: Vec<DeviceId>, renew: bool },
}

impl Plan {
    fn step(self) -> Step {
        match self {
            Plan::Ready => Step::Ready,
            Plan::Wait => Step::Wait,
            Plan::Alone => Step::Alone,
            Plan::Outside => Step::Outside,
            Plan::New { add } | Plan::Commit { add, .. } => Step::Change { claim: add },
        }
    }
}

fn check_lists(device: &DeviceInfo, partner: &Account, lists: Lists, grouped: bool) -> Result<()> {
    let two = *partner != device.account && matches!(lists.others, [other] if other.account == *partner);
    let right = (grouped || two) && listed(lists.mine, &device.account, &device.public);
    if right { Ok(()) } else { Err(Error::NotTrusted) }
}

fn plan(
    db: &Connection,
    provider: &Provider,
    device: &DeviceInfo,
    partner: &Account,
    lists: Lists,
    server: &ServerGroup,
    edit: bool,
) -> Result<Plan> {
    let chat = row(db, partner)?;
    check_lists(device, partner, lists, chat.grouped)?;
    if chat.pending.is_some() {
        return Ok(Plan::Wait);
    }
    if chat.grouped && (chat.gone || !server.players.contains(&device.account)) {
        return Ok(Plan::Outside);
    }
    let missing = |id: &DeviceId| *id != device.id && server.missing.contains(id);
    let same = chat.group.filter(|id| Some(*id) == server.group && server.members.contains(&device.id));
    let Some(group) = same.map(|id| MlsGroup::load(provider.storage(), &mls_id(&id))).transpose()?.flatten() else {
        // the devices the server counts as members get a package too: it is a new group for them as well
        let mut add: Vec<_> = lists.devices().filter(|(_, id)| *id != device.id && (missing(id) || server.members.contains(id))).collect();
        if chat.grouped {
            // as long as one is left that has the group, that one lets this device in
            let Some(roster) = chat.roster.filter(|_| server.members.is_empty()) else { return Ok(Plan::Outside) };
            let next = roster.tidied(server, |_| true);
            if !next.has(&device.account) {
                return Ok(Plan::Outside);
            }
            add.retain(|(account, _)| next.has(account));
        } else if !add.iter().any(|(_, id)| lists.of_others(id)) {
            return Ok(Plan::Alone);
        }
        return Ok(Plan::New { add: add.into_iter().map(|(_, id)| id).collect() });
    };
    if group.epoch().as_u64() != server.epoch {
        return Ok(Plan::Wait);
    }
    let roster = own_roster(&group, partner, chat.grouped)?;
    let still: BTreeSet<_> = server.members.iter().collect();
    let (mut stay, mut remove): (Vec<Peer>, Vec<Peer>) = peers(group.members(), &device.account, partner, roster.as_ref())?
        .into_iter()
        .partition(|peer| peer.id == device.id || still.contains(&peer.id) && lists.has(peer));
    let inside: BTreeSet<_> = stay.iter().map(|peer| peer.id).collect();
    let mut add: Vec<_> = lists.devices().filter(|(_, id)| missing(id) && !inside.contains(id)).collect();
    let mut other = false;
    if let Some(roster) = roster {
        let ready: BTreeSet<_> = stay.iter().map(|peer| peer.account).chain(add.iter().map(|(account, _)| *account)).collect();
        let next = roster.tidied(server, |account| ready.contains(account));
        add.retain(|(account, _)| next.has(account));
        let gone;
        (stay, gone) = stay.into_iter().partition(|peer| next.has(&peer.account));
        remove.extend(gone);
        other = next != roster;
    } else if !stay.iter().any(|peer| peer.account == *partner) && !add.iter().any(|(_, id)| lists.of_others(id)) {
        return Ok(Plan::Alone);
    }
    let now = now_ms() as i64;
    // a time in the future: the clock was changed
    let renew = chat.sent >= RENEW_MESSAGES || !(chat.renewed..chat.renewed.saturating_add(RENEW_MS)).contains(&now);
    if remove.is_empty() && add.is_empty() && !renew && !other && !edit {
        return Ok(Plan::Ready);
    }
    let stay = stay.into_iter().map(|peer| peer.account).collect();
    Ok(Plan::Commit { group: Box::new(group), remove, stay, add: add.into_iter().map(|(_, id)| id).collect(), renew })
}

/// The entries of one call.
struct Work<'a> {
    db: &'a Connection,
    provider: Provider<'a>,
    me: Account,
    /// Read once: with many messages that is most of the work.
    groups: HashMap<Account, MlsGroup>,
    known: HashMap<Account, Option<DeviceList>>,
    lists: &'a dyn Fn(&Account) -> Option<DeviceList>,
    out: Received,
    new: Vec<(Account, MessageId)>,
}

impl Work<'_> {
    fn entry(&mut self, entry: &Entry) -> Result<()> {
        history::chat(self.db, &entry.partner, entry.grouped)?;
        match (entry.kind, &entry.data) {
            (EntryKind::Message, None) => self.sent(entry),
            (EntryKind::Commit, None) => self.committed(entry),
            (EntryKind::Welcome, None) => self.created(entry),
            (EntryKind::Message, Some(data)) => self.message(entry, data),
            (EntryKind::Commit, Some(data)) => self.commit(entry, data),
            (EntryKind::Welcome, Some(data)) => self.welcome(entry, data),
        }
    }

    /// What is left of an entry that is not right.
    fn useless(&mut self, entry: &Entry) -> Result<()> {
        if history::chat(self.db, &entry.partner, entry.grouped).is_err() {
            // a group with the ID of a player or the other way round: no server of ours does that
            return Ok(());
        }
        if entry.kind == EntryKind::Message {
            // the server counts this device as a member of a group it does not have. It may have heard that before: it does
            // not take it from an invisible player
            let lost = (entry.partner, entry.grouped, entry.group);
            if row(self.db, &entry.partner)?.group != Some(entry.group) && !self.out.lost.contains(&lost) {
                self.out.lost.push(lost);
            }
            return history::note(self.db, &entry.partner, entry.n as i64, entry.at as i64, &entry.id, false, Kind::Unreadable);
        }
        // without this step nothing after it can be read
        self.leave(entry, true)
    }

    /// The group of the chat is of no use any more.
    fn leave(&mut self, entry: &Entry, tell: bool) -> Result<()> {
        let partner = &entry.partner;
        self.groups.remove(partner);
        take_back(self.db, &self.provider, partner)?;
        drop_group(&self.provider, row(self.db, partner)?.group)?;
        self.db.execute("UPDATE lumora_chats SET group_id = NULL WHERE partner = ?1", [partner.as_slice()])?;
        if tell {
            self.out.lost.push((*partner, entry.grouped, entry.group));
        }
        Ok(())
    }

    /// An own message arrived: only now it has its place.
    fn sent(&mut self, entry: &Entry) -> Result<()> {
        let (partner, n, at) = (&entry.partner, entry.n as i64, entry.at as i64);
        let content: Option<Vec<u8>> = self
            .db
            .query_row("SELECT content FROM lumora_outbox WHERE partner = ?1 AND id = ?2", (partner.as_slice(), entry.id.as_slice()), |row| {
                row.get(0)
            })
            .optional()?;
        let Some(raw) = content else { return Ok(()) };
        self.db.execute("DELETE FROM lumora_outbox WHERE id = ?1", [entry.id.as_slice()])?;
        let Parsed::Known(id, content) = Content::parse(&raw)? else { return Err(Error::Corrupt) };
        let author = row(self.db, partner)?.author(self.me, &self.me);
        if let Content::Text(_) = content {
            self.db.execute(
                "UPDATE lumora_messages SET n = ?3, at = ?4, state = 1 WHERE partner = ?1 AND id = ?2",
                (partner.as_slice(), id.as_slice(), n, at),
            )?;
        } else {
            history::apply(self.db, partner, &author, n, at, &id, &content, Delivery::Sent)?;
        }
        // it is on its way in any case: without a proof this one cannot be shown to the moderation
        if let Ok(stamp) = frank::confirmed(&raw, entry.proof.as_ref()) {
            history::prove(self.db, partner, &author, at, &id, &content, &raw, &stamp)?;
        }
        Ok(())
    }

    fn renewed(&self, partner: &Account) -> Result<()> {
        self.db.execute(
            "UPDATE lumora_chats SET pending = NULL, sent = 0, renewed = ?2 WHERE partner = ?1",
            (partner.as_slice(), now_ms() as i64),
        )?;
        Ok(())
    }

    fn committed(&mut self, entry: &Entry) -> Result<()> {
        let chat = row(self.db, &entry.partner)?;
        if chat.pending != Some(entry.id) || chat.next.is_some() || chat.group != Some(entry.group) {
            return Err(Error::Invalid);
        }
        let mut group = self.group(entry)?;
        group.merge_pending_commit(&self.provider).map_err(|_| Error::Io)?;
        if let Some(new) = own_roster(&group, &entry.partner, entry.grouped)? {
            self.changed(entry, &chat, &self.me, &new)?;
        }
        self.groups.insert(entry.partner, group);
        self.renewed(&entry.partner)
    }

    /// The group has another roster now: it is kept, and the history says what is different.
    fn changed(&self, entry: &Entry, chat: &Row, by: &Account, new: &Roster) -> Result<()> {
        let events = chat.roster.as_ref().map_or(vec![], |old| history::events(old, new));
        save_roster(self.db, &entry.partner, new)?;
        history::event(self.db, &entry.partner, &chat.author(*by, &self.me), entry.n as i64, entry.at as i64, &entry.id, &events)
    }

    fn created(&mut self, entry: &Entry) -> Result<()> {
        let chat = row(self.db, &entry.partner)?;
        if chat.pending != Some(entry.id) || chat.next != Some(entry.group) {
            return Err(Error::Invalid);
        }
        self.groups.remove(&entry.partner);
        drop_group(&self.provider, chat.group)?;
        self.db.execute(
            "UPDATE lumora_chats SET group_id = next_id, next_id = NULL WHERE partner = ?1",
            [entry.partner.as_slice()],
        )?;
        if entry.grouped {
            let group = MlsGroup::load(self.provider.storage(), &mls_id(&entry.group))?.ok_or(Error::Corrupt)?;
            let new = own_roster(&group, &entry.partner, true)?.ok_or(Error::Corrupt)?;
            self.groups.insert(entry.partner, group);
            let first = chat.group.is_none() && history::page(self.db, &entry.partner, i64::MAX, 1)?.is_empty();
            if first && new.players.len() == 1 {
                save_roster(self.db, &entry.partner, &new)?;
                let created = Event { what: What::Created, who: vec![], text: Some(new.info.name.clone()) };
                let author = chat.author(self.me, &self.me);
                history::event(self.db, &entry.partner, &author, entry.n as i64, entry.at as i64, &entry.id, &[created])?;
            } else {
                self.changed(entry, &chat, &self.me, &new)?;
            }
        }
        self.renewed(&entry.partner)
    }

    /// The group of the chat, if this entry is for it. Whoever takes it puts it back.
    fn group(&mut self, entry: &Entry) -> Result<MlsGroup> {
        if row(self.db, &entry.partner)?.group != Some(entry.group) {
            return Err(Error::Invalid);
        }
        match self.groups.remove(&entry.partner) {
            Some(group) => Ok(group),
            None => MlsGroup::load(self.provider.storage(), &mls_id(&entry.group))?.ok_or(Error::Invalid),
        }
    }

    /// Checks everything of MLS; only what a member encrypted gets here.
    fn open(&self, group: &mut MlsGroup, data: &[u8], max: usize) -> Result<(Peer, ProcessedMessageContent)> {
        if data.len() > max {
            return Err(Error::Invalid);
        }
        let message = MlsMessageIn::tls_deserialize_exact_bytes(data).map_err(|_| Error::Invalid)?;
        let MlsMessageBodyIn::PrivateMessage(message) = message.extract() else { return Err(Error::Invalid) };
        // a device that was off for long is still a member: only packages have an end
        let processed = group
            .process_message_with_lifetime_policy(&self.provider, message, LeafNodeLifetimePolicy::Skip)
            .map_err(|error| if let ProcessMessageError::StorageError(error) = error { error.into() } else { Error::Invalid })?;
        let Sender::Member(index) = processed.sender() else { return Err(Error::Invalid) };
        let sender = Peer::new(group.member_at(*index).ok_or(Error::Invalid)?)?;
        Ok((sender, processed.into_content()))
    }

    fn message(&mut self, entry: &Entry, data: &[u8]) -> Result<()> {
        let mut group = self.group(entry)?;
        let (sender, content) = self.open(&mut group, data, MAX_MESSAGE)?;
        self.groups.insert(entry.partner, group);
        let ProcessedMessageContent::ApplicationMessage(message) = content else { return Err(Error::Invalid) };
        let (partner, n, at, mine) = (&entry.partner, entry.n as i64, entry.at as i64, sender.account == self.me);
        let raw = message.into_bytes();
        // what could not be proven later is not shown at all
        let stamp = frank::confirmed(&raw, entry.proof.as_ref())?;
        let parsed = Content::parse(&raw)?;
        let lists = self.lists;
        let list = self.known.entry(sender.account).or_insert_with(|| lists(&sender.account));
        if !list.as_ref().is_some_and(|list| listed(list, &sender.account, &sender.key)) {
            self.out.unknown.insert(sender.account);
            return history::hold(self.db, &Held { n, partner: *partner, account: sender.account, key: sender.key, at, content: raw, stamp });
        }
        match parsed {
            Parsed::Ignored => Ok(()),
            Parsed::Newer => history::note(self.db, partner, n, at, &entry.id, mine, Kind::Newer),
            Parsed::Known(id, content) => {
                let author = row(self.db, partner)?.author(sender.account, &self.me);
                history::apply(self.db, partner, &author, n, at, &id, &content, Delivery::Sent)?;
                // not twice for a message that was there before
                if !mine && matches!(content, Content::Text(_) | Content::Invite { .. }) && self.db.changes() > 0 {
                    self.new.push((*partner, id));
                }
                history::prove(self.db, partner, &author, at, &id, &content, &raw, &stamp)
            }
        }
    }

    fn commit(&mut self, entry: &Entry, data: &[u8]) -> Result<()> {
        let chat = row(self.db, &entry.partner)?;
        if chat.group != Some(entry.group) {
            // of a group this device already left
            return Ok(());
        }
        if chat.pending.is_some() && chat.next.is_none() {
            // the server took this one, so it refuses ours
            self.groups.remove(&entry.partner);
            take_back(self.db, &self.provider, &entry.partner)?;
        }
        let mut group = self.group(entry)?;
        let max = if entry.grouped { MAX_GROUP_HANDSHAKE } else { MAX_HANDSHAKE };
        let (sender, content) = self.open(&mut group, data, max)?;
        let ProcessedMessageContent::StagedCommitMessage(commit) = content else { return Err(Error::Invalid) };
        let simple = commit.queued_proposals().all(|proposal| {
            let known = match proposal.proposal() {
                Proposal::Add(_) | Proposal::Remove(_) => true,
                Proposal::GroupContextExtensions(_) => entry.grouped,
                _ => false,
            };
            known
                && proposal.proposal_or_ref_type() == ProposalOrRefType::Proposal
                && *proposal.sender() == Sender::Member(sender.index)
        });
        // the committer keeps its device key and has new ones for the group
        let same = commit.update_path_leaf_node().is_some_and(|leaf| {
            leaf.signature_key().as_slice() == sender.key
                && BasicCredential::try_from(leaf.credential().clone()).is_ok_and(|c| c.identity() == credential(&sender.account, &sender.id))
        });
        let context = commit.group_context();
        let new = roster_of(context.ciphersuite(), context.extensions(), &entry.partner, entry.grouped)?;
        if !simple || !same {
            return Err(Error::Invalid);
        }
        if let Some(new) = &new {
            let old = chat.roster.as_ref().ok_or(Error::Corrupt)?;
            old.check(new, &sender.account)?;
            if new.has(&self.me) {
                self.changed(entry, &chat, &sender.account, new)?;
            } else {
                // what it was when this player was in it is what can still be shown
                self.changed(entry, &chat, &sender.account, new)?;
                save_roster(self.db, &entry.partner, old)?;
                self.db.execute("UPDATE lumora_chats SET gone = 1 WHERE partner = ?1", [entry.partner.as_slice()])?;
            }
        }
        group.merge_staged_commit(&self.provider, *commit).map_err(|_| Error::Io)?;
        if !group.is_active() {
            return self.leave(entry, false);
        }
        peers(group.members(), &self.me, &entry.partner, new.as_ref())?;
        self.groups.insert(entry.partner, group);
        Ok(())
    }

    fn welcome(&mut self, entry: &Entry, data: &[u8]) -> Result<()> {
        if data.len() > if entry.grouped { MAX_GROUP_HANDSHAKE } else { MAX_HANDSHAKE } {
            return Err(Error::Invalid);
        }
        let message = MlsMessageIn::tls_deserialize_exact_bytes(data).map_err(|_| Error::Invalid)?;
        let MlsMessageBodyIn::Welcome(welcome) = message.extract() else { return Err(Error::Invalid) };
        // first, because the new one may have the same ID. One with the ID of another chat fails below
        let chat = row(self.db, &entry.partner)?;
        self.leave(entry, false)?;
        let storage_or_invalid = |error| if let WelcomeError::StorageError(error) = error { Error::from(error) } else { Error::Invalid };
        let staged = StagedWelcome::build_from_welcome(&self.provider, &join_config(), welcome)
            .map_err(storage_or_invalid)?
            .skip_lifetime_validation()
            .build()
            .map_err(storage_or_invalid)?;
        let context = staged.group_context();
        if context.group_id().as_slice() != entry.group {
            return Err(Error::Invalid);
        }
        let roster = roster_of(context.ciphersuite(), context.extensions(), &entry.partner, entry.grouped)?;
        let all = peers(staged.members(), &self.me, &entry.partner, roster.as_ref())?;
        if let Some(new) = &roster {
            let index = staged.welcome_sender_index();
            let sender = all.iter().find(|peer| peer.index == index).ok_or(Error::Invalid)?.account;
            match chat.roster.as_ref().filter(|_| !chat.gone) {
                // whoever knows the group takes a new one only from somebody who belongs to it
                Some(old) if !old.has(&sender) => return Err(Error::Invalid),
                Some(_) => self.changed(entry, &chat, &sender, new)?,
                None => {
                    save_roster(self.db, &entry.partner, new)?;
                    // not for another device of somebody who has been in it for long
                    if all.iter().filter(|peer| peer.account == self.me).count() == 1 {
                        let joined = Event { what: What::Joined, who: vec![Hex(&self.me).to_string()], text: None };
                        let author = chat.author(sender, &self.me);
                        history::event(self.db, &entry.partner, &author, entry.n as i64, entry.at as i64, &entry.id, &[joined])?;
                    }
                }
            }
        }
        let group = staged.into_group(&self.provider).map_err(storage_or_invalid)?;
        self.groups.insert(entry.partner, group);
        self.db.execute(
            "UPDATE lumora_chats SET group_id = ?2 WHERE partner = ?1",
            (entry.partner.as_slice(), entry.group.as_slice()),
        )?;
        self.renewed(&entry.partner)
    }
}

