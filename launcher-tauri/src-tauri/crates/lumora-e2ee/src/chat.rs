//! Direct chats: an MLS group of all devices of both players, see `docs/social-e2ee/CHAT.md`.
//!
//! The server decides only on the order. Who belongs to a group follows from the device lists the player accepted, and
//! every member of the tree is checked against them. Groups change only right before the player sends something.

use std::collections::{BTreeSet, HashMap};

use openmls::prelude::{tls_codec::DeserializeBytes, *};
use openmls_sqlite_storage::SqliteStorageProvider;
use rusqlite::{Connection, OptionalExtension};
use serde::Serialize;

use crate::content::{Content, MessageId, Parsed};
use crate::history::{self, Author, ChatInfo, Delivery, Held, Kind, Message, WAITING};
use crate::package::{credential, key_package, SUITE};
use crate::store::{capabilities, signer, Provider};
use crate::wire::{now_ms, random};
use crate::{db, device_id, Account, DeviceId, DeviceInfo, DeviceList, Error, Result, Store, MAX_DEVICES, MAX_KEY_PACKAGE};

pub type GroupId = [u8; 32];

/// Devices in one chat.
pub const MAX_MEMBERS: usize = 2 * MAX_DEVICES;
/// Bytes of an encrypted message, and of a commit or welcome.
pub const MAX_MESSAGE: usize = 4096;
pub const MAX_HANDSHAKE: usize = 32 * 1024;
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
    /// Devices of both players that are not members and have packages.
    pub missing: Vec<DeviceId>,
}

/// What has to be done before the next message.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Step {
    Ready,
    /// Entries of the server are still missing, or the answer to our own commit.
    Wait,
    /// The partner has no device that could read it.
    Alone,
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
}

/// An encrypted message for the server.
#[derive(Clone, PartialEq, Eq)]
pub struct Sealed {
    pub id: MessageId,
    pub group: GroupId,
    pub epoch: u64,
    pub data: Vec<u8>,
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
    pub group: GroupId,
    pub kind: EntryKind,
    pub id: MessageId,
    pub at: u64,
    pub data: Option<Vec<u8>>,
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
    pub lost: Vec<(Account, GroupId)>,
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
    /// Nothing the player wrote: not worth a change of the group.
    pub only_receipts: bool,
}

/// The accepted lists of both players.
#[derive(Clone, Copy)]
pub struct Lists<'a> {
    pub mine: &'a DeviceList,
    pub partner: &'a DeviceList,
}

impl Lists<'_> {
    fn has(&self, member: &Peer) -> bool {
        [self.mine, self.partner].into_iter().any(|list| listed(list, &member.account, &member.key))
    }

    fn ids(&self) -> impl Iterator<Item = DeviceId> + '_ {
        self.mine.devices.iter().chain(&self.partner.devices).map(|device| device.id)
    }

    fn of_partner(&self, id: &DeviceId) -> bool {
        self.partner.devices.iter().any(|device| device.id == *id)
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

/// Only these two players, and nothing in the group we do not know.
fn peers(members: impl Iterator<Item = Member>, me: &Account, partner: &Account) -> Result<Vec<Peer>> {
    let peers = members.map(Peer::new).collect::<Result<Vec<_>>>()?;
    if peers.len() > MAX_MEMBERS || peers.iter().any(|peer| peer.account != *me && peer.account != *partner) {
        return Err(Error::Invalid);
    }
    Ok(peers)
}

fn plain(context: &GroupContext) -> bool {
    context.ciphersuite() == SUITE && context.extensions().iter().next().is_none()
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
    group: Option<GroupId>,
    next: Option<GroupId>,
    pending: Option<MessageId>,
    sent: i64,
    renewed: i64,
}

fn row(db: &Connection, partner: &Account) -> Result<Row> {
    let row = db
        .query_row("SELECT group_id, next_id, pending, sent, renewed FROM lumora_chats WHERE partner = ?1", [partner.as_slice()], |row| {
            Ok(Row { group: row.get(0)?, next: row.get(1)?, pending: row.get(2)?, sent: row.get(3)?, renewed: row.get(4)? })
        })
        .optional()?;
    Ok(row.unwrap_or(Row { group: None, next: None, pending: None, sent: 0, renewed: 0 }))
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
    /// What the group of a chat needs before something can be sent.
    pub fn chat_step(&self, partner: &Account, lists: Lists, server: &ServerGroup) -> Result<Step> {
        let provider = Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&self.db) };
        Ok(plan(&self.db, &provider, &self.device, partner, lists, server)?.step())
    }

    /// Makes what [`chat_step`](Self::chat_step) asked for out of the packages that could be claimed. `None`: with these
    /// there is nothing to change, the message can go out.
    ///
    /// The change counts once its own entry comes back from the server; [`refused`](Self::refused) takes it back.
    pub fn chat_change(&mut self, partner: &Account, lists: Lists, server: &ServerGroup, packages: &[Vec<u8>]) -> Result<Option<Change>> {
        let tx = db::begin(&mut self.db)?;
        let provider = Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&*tx) };
        let plan = plan(&tx, &provider, &self.device, partner, lists, server)?;
        let (remove, wanted, renew, group) = match plan {
            Plan::New { add } => (vec![], add, true, None),
            Plan::Commit { group, remove, add, renew } => (remove, add, renew, Some(group)),
            Plan::Ready | Plan::Alone | Plan::Wait => return Err(Error::Invalid),
        };
        let mut added: Vec<(DeviceId, KeyPackage)> = vec![];
        for bytes in packages.iter().filter(|bytes| bytes.len() <= MAX_KEY_PACKAGE) {
            // a package that is not right is left out, like a device without one
            let checked = [lists.mine, lists.partner].into_iter().find_map(|list| key_package(bytes, list, &[]).ok());
            if let Some((package, info)) = checked {
                let id = info.device.id;
                if wanted.contains(&id) && added.iter().all(|(other, _)| *other != id) {
                    added.push((id, package));
                }
            }
        }
        let signer = signer(&tx, &self.device)?;
        let id: MessageId = random()?;
        let new = group.is_none();
        if new && !added.iter().any(|(id, _)| lists.of_partner(id)) {
            return Err(Error::NotTrusted);
        }
        if !new && remove.is_empty() && added.is_empty() && !renew {
            return Ok(None);
        }
        let mut group = match group {
            Some(group) => *group,
            None => {
                let config = MlsGroupCreateConfig::builder()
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
        let (add, key_packages): (Vec<_>, Vec<_>) = added.into_iter().unzip();
        let bundle = group
            .commit_builder()
            .force_self_update(true)
            .propose_removals(remove.iter().map(|peer| peer.index))
            .propose_adds(key_packages)
            .load_psks(provider.storage())
            .map_err(|_| Error::Io)?
            .build(provider.rand(), provider.crypto(), &signer, |_| true)
            .map_err(|_| Error::Invalid)?
            .stage_commit(&provider)
            .map_err(|_| Error::Io)?;
        let welcome = bundle.to_welcome_msg().map(|welcome| welcome.to_bytes()).transpose().map_err(|_| Error::Invalid)?;
        let commit = bundle.into_commit().to_bytes().map_err(|_| Error::Invalid)?;
        if commit.len() > MAX_HANDSHAKE || welcome.as_ref().is_some_and(|welcome| welcome.len() > MAX_HANDSHAKE) {
            return Err(Error::Invalid);
        }
        history::chat(&tx, partner)?;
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
        history::chat(&tx, partner)?;
        history::check_target(&tx, partner, &content)?;
        let id = random()?;
        queue(&tx, partner, &id, &content)?;
        tx.commit()?;
        Ok(id)
    }

    /// Sends a text again that could not be sent.
    pub fn retry(&mut self, partner: &Account, id: &MessageId) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        let failed: (String, Option<MessageId>, bool) = tx
            .query_row(
                "SELECT text, quote, forwarded FROM lumora_messages WHERE partner = ?1 AND id = ?2 AND mine = 1 AND kind = 0 AND state = 2",
                (partner.as_slice(), id.as_slice()),
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .optional()?
            .ok_or(Error::Invalid)?;
        tx.execute("DELETE FROM lumora_messages WHERE partner = ?1 AND id = ?2", (partner.as_slice(), id.as_slice()))?;
        queue(&tx, partner, id, &Content::Text { text: failed.0, quote: failed.1, forwarded: failed.2 })?;
        Ok(tx.commit()?)
    }

    /// Chats with something to send, the longest waiting first.
    pub fn queued(&self) -> Result<Vec<Queued>> {
        Ok(self
            .db
            .prepare_cached("SELECT partner, min(receipt) FROM lumora_outbox GROUP BY partner ORDER BY min(n)")?
            .query_map([], |row| Ok(Queued { partner: row.get(0)?, only_receipts: row.get(1)? }))?
            .collect::<rusqlite::Result<_>>()?)
    }

    /// The next message of a chat, encrypted. The same bytes again until its own entry comes back, as long as the group is
    /// the same. Refuses while a device is in the group that is in no accepted list.
    pub fn seal(&mut self, partner: &Account, lists: Lists) -> Result<Option<Sealed>> {
        let me = self.device.account;
        check_lists(&self.device, partner, lists)?;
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
        let group_id = chat.group.filter(|_| chat.pending.is_none()).ok_or(Error::Invalid)?;
        let provider = Provider { crypto: &self.crypto, storage: SqliteStorageProvider::new(&*tx) };
        let mut group = MlsGroup::load(provider.storage(), &mls_id(&group_id))?.ok_or(Error::Corrupt)?;
        if !peers(group.members(), &me, partner)?.iter().all(|peer| lists.has(peer)) {
            return Err(Error::NotTrusted);
        }
        let epoch = group.epoch().as_u64();
        if let Some(data) = old_data.filter(|_| old_group == Some(group_id) && old_epoch == Some(epoch as i64)) {
            return Ok(Some(Sealed { id, group: group_id, epoch, data }));
        }
        let signer = signer(&tx, &self.device)?;
        let data = group.create_message(&provider, &signer, &content).map_err(|_| Error::Io)?.to_bytes().map_err(|_| Error::Invalid)?;
        if data.len() > MAX_MESSAGE {
            return Err(Error::Invalid);
        }
        tx.execute("UPDATE lumora_outbox SET group_id = ?2, epoch = ?3, data = ?4 WHERE n = ?1", (n, group_id.as_slice(), epoch as i64, &data))?;
        tx.execute("UPDATE lumora_chats SET sent = sent + 1 WHERE partner = ?1", [partner.as_slice()])?;
        tx.commit()?;
        Ok(Some(Sealed { id, group: group_id, epoch, data }))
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
        let written = tx.query_row("SELECT count(*) > 0 FROM lumora_outbox WHERE partner = ?1 AND receipt = 0", [partner.as_slice()], |row| {
            row.get(0)
        })?;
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
                    let author = Author { mine: held.account == self.device.account };
                    history::apply(&tx, &held.partner, author, held.n, held.at, &id, &content, Delivery::Sent)?;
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
        if let Some(target) = history::read(&tx, partner, tell)? {
            // only the last one counts; what is encrypted already may be on its way
            tx.execute("DELETE FROM lumora_outbox WHERE partner = ?1 AND receipt = 1 AND data IS NULL", [partner.as_slice()])?;
            queue(&tx, partner, &random()?, &Content::Read { target })?;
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

    /// Removes all messages of a chat from this device only.
    pub fn forget_chat(&mut self, partner: &Account) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        history::clear(&tx, partner)?;
        Ok(tx.commit()?)
    }
}

fn queue(db: &Connection, partner: &Account, id: &MessageId, content: &Content) -> Result<()> {
    let waiting: i64 = db.query_row("SELECT count(*) FROM lumora_outbox WHERE partner = ?1", [partner.as_slice()], |row| row.get(0))?;
    if waiting >= MAX_OUTBOX {
        return Err(Error::Invalid);
    }
    db.execute(
        "INSERT INTO lumora_outbox (partner, id, receipt, content) VALUES (?1, ?2, ?3, ?4)",
        (partner.as_slice(), id.as_slice(), matches!(content, Content::Read { .. }), content.bytes(id)?),
    )?;
    if let Content::Text { .. } = content {
        let n = WAITING + db.last_insert_rowid();
        history::apply(db, partner, Author { mine: true }, n, now_ms() as i64, id, content, Delivery::Waiting)?;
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
    New { add: Vec<DeviceId> },
    Commit { group: Box<MlsGroup>, remove: Vec<Peer>, add: Vec<DeviceId>, renew: bool },
}

impl Plan {
    fn step(self) -> Step {
        match self {
            Plan::Ready => Step::Ready,
            Plan::Wait => Step::Wait,
            Plan::Alone => Step::Alone,
            Plan::New { add } | Plan::Commit { add, .. } => Step::Change { claim: add },
        }
    }
}

fn check_lists(device: &DeviceInfo, partner: &Account, lists: Lists) -> Result<()> {
    let right = *partner != device.account && lists.partner.account == *partner && listed(lists.mine, &device.account, &device.public);
    if right { Ok(()) } else { Err(Error::NotTrusted) }
}

fn plan(db: &Connection, provider: &Provider, device: &DeviceInfo, partner: &Account, lists: Lists, server: &ServerGroup) -> Result<Plan> {
    check_lists(device, partner, lists)?;
    let chat = row(db, partner)?;
    if chat.pending.is_some() {
        return Ok(Plan::Wait);
    }
    let missing = |id: &DeviceId| *id != device.id && server.missing.contains(id);
    let same = chat.group.filter(|id| Some(*id) == server.group && server.members.contains(&device.id));
    let Some(group) = same.map(|id| MlsGroup::load(provider.storage(), &mls_id(&id))).transpose()?.flatten() else {
        // the devices the server counts as members get a package too: it is a new group for them as well
        let add: Vec<_> = lists.ids().filter(|id| *id != device.id && (missing(id) || server.members.contains(id))).collect();
        return Ok(if add.iter().any(|id| lists.of_partner(id)) { Plan::New { add } } else { Plan::Alone });
    };
    if group.epoch().as_u64() != server.epoch {
        return Ok(Plan::Wait);
    }
    let (stay, remove): (Vec<Peer>, Vec<Peer>) = peers(group.members(), &device.account, partner)?
        .into_iter()
        .partition(|peer| peer.id == device.id || lists.has(peer) && server.members.contains(&peer.id));
    let add: Vec<_> = lists.ids().filter(|id| missing(id) && stay.iter().all(|peer| peer.id != *id)).collect();
    if !stay.iter().any(|peer| peer.account == *partner) && !add.iter().any(|id| lists.of_partner(id)) {
        return Ok(Plan::Alone);
    }
    let now = now_ms() as i64;
    // a time in the future: the clock was changed
    let renew = chat.sent >= RENEW_MESSAGES || !(chat.renewed..chat.renewed.saturating_add(RENEW_MS)).contains(&now);
    if remove.is_empty() && add.is_empty() && !renew {
        return Ok(Plan::Ready);
    }
    Ok(Plan::Commit { group: Box::new(group), remove, add, renew })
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
        history::chat(self.db, &entry.partner)?;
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
        history::chat(self.db, &entry.partner)?;
        if entry.kind == EntryKind::Message {
            // the server counts this device as a member of a group it does not have. It may have heard that before: it does
            // not take it from an invisible player
            let lost = (entry.partner, entry.group);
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
            self.out.lost.push((*partner, entry.group));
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
        let Some(content) = content else { return Ok(()) };
        self.db.execute("DELETE FROM lumora_outbox WHERE id = ?1", [entry.id.as_slice()])?;
        match Content::parse(&content)? {
            Parsed::Known(id, Content::Text { .. }) => {
                self.db.execute(
                    "UPDATE lumora_messages SET n = ?3, at = ?4, state = 1 WHERE partner = ?1 AND id = ?2",
                    (partner.as_slice(), id.as_slice(), n, at),
                )?;
                Ok(())
            }
            Parsed::Known(id, content) => history::apply(self.db, partner, Author { mine: true }, n, at, &id, &content, Delivery::Sent),
            _ => Err(Error::Corrupt),
        }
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
        self.groups.insert(entry.partner, group);
        self.renewed(&entry.partner)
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
        let content = message.into_bytes();
        let parsed = Content::parse(&content)?;
        let lists = self.lists;
        let list = self.known.entry(sender.account).or_insert_with(|| lists(&sender.account));
        if !list.as_ref().is_some_and(|list| listed(list, &sender.account, &sender.key)) {
            self.out.unknown.insert(sender.account);
            return history::hold(self.db, &Held { n, partner: *partner, account: sender.account, key: sender.key, at, content });
        }
        match parsed {
            Parsed::Ignored => Ok(()),
            Parsed::Newer => history::note(self.db, partner, n, at, &entry.id, mine, Kind::Newer),
            Parsed::Known(id, content) => {
                history::apply(self.db, partner, Author { mine }, n, at, &id, &content, Delivery::Sent)?;
                // not twice for a message that was there before
                if !mine && matches!(content, Content::Text { .. }) && self.db.changes() > 0 {
                    self.new.push((*partner, id));
                }
                Ok(())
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
        let (sender, content) = self.open(&mut group, data, MAX_HANDSHAKE)?;
        let ProcessedMessageContent::StagedCommitMessage(commit) = content else { return Err(Error::Invalid) };
        let simple = commit.queued_proposals().all(|proposal| {
            matches!(proposal.proposal(), Proposal::Add(_) | Proposal::Remove(_))
                && proposal.proposal_or_ref_type() == ProposalOrRefType::Proposal
                && *proposal.sender() == Sender::Member(sender.index)
        });
        // the committer keeps its device key and has new ones for the group
        let same = commit.update_path_leaf_node().is_some_and(|leaf| {
            leaf.signature_key().as_slice() == sender.key
                && BasicCredential::try_from(leaf.credential().clone()).is_ok_and(|c| c.identity() == credential(&sender.account, &sender.id))
        });
        if !simple || !same || !plain(commit.group_context()) {
            return Err(Error::Invalid);
        }
        group.merge_staged_commit(&self.provider, *commit).map_err(|_| Error::Io)?;
        if !group.is_active() {
            return self.leave(entry, false);
        }
        peers(group.members(), &self.me, &entry.partner)?;
        self.groups.insert(entry.partner, group);
        Ok(())
    }

    fn welcome(&mut self, entry: &Entry, data: &[u8]) -> Result<()> {
        if data.len() > MAX_HANDSHAKE {
            return Err(Error::Invalid);
        }
        let message = MlsMessageIn::tls_deserialize_exact_bytes(data).map_err(|_| Error::Invalid)?;
        let MlsMessageBodyIn::Welcome(welcome) = message.extract() else { return Err(Error::Invalid) };
        // first, because the new one may have the same ID. One with the ID of another chat fails below
        self.leave(entry, false)?;
        let storage_or_invalid = |error| if let WelcomeError::StorageError(error) = error { Error::from(error) } else { Error::Invalid };
        let staged = StagedWelcome::build_from_welcome(&self.provider, &join_config(), welcome)
            .map_err(storage_or_invalid)?
            .skip_lifetime_validation()
            .build()
            .map_err(storage_or_invalid)?;
        let context = staged.group_context();
        if context.group_id().as_slice() != entry.group || !plain(context) {
            return Err(Error::Invalid);
        }
        peers(staged.members(), &self.me, &entry.partner)?;
        let group = staged.into_group(&self.provider).map_err(storage_or_invalid)?;
        self.groups.insert(entry.partner, group);
        self.db.execute(
            "UPDATE lumora_chats SET group_id = ?2 WHERE partner = ?1",
            (entry.partner.as_slice(), entry.group.as_slice()),
        )?;
        self.renewed(&entry.partner)
    }
}

