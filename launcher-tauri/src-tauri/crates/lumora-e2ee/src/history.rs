//! The messages on this device: what was written and received, and what still has to be sent. Everything here works inside
//! the transaction of the caller.

use rusqlite::{Connection, OptionalExtension, Row};
use serde::{Deserialize, Serialize, Serializer};

use crate::content::{Content, MessageId, Page, Text, REACTIONS};
use crate::file::{self, FileRef};
use crate::roster::{self, ChatId, Roster};
use crate::wire::Reader;
use crate::{Account, Error, Result};

/// Messages on one page.
pub const MAX_PAGE: usize = 100;
pub const MAX_PINS: i64 = 20;
/// What waits for the player to accept new keys; beyond that the oldest go.
const MAX_HELD: i64 = 500;
/// Messages that are not sent yet come after all others. Numbers of the server are smaller.
pub(crate) const WAITING: i64 = 1 << 60;

pub(crate) const TABLES: &str = "
-- partner, here and below: the other player, or the ID of a group with several
CREATE TABLE lumora_chats (
    partner BLOB PRIMARY KEY,
    grouped INTEGER NOT NULL DEFAULT 0,
    -- the last roster of a group with several, and whether this player is not in it any more
    roster BLOB,
    gone INTEGER NOT NULL DEFAULT 0,
    group_id BLOB,
    -- a new group that the server has not accepted yet
    next_id BLOB,
    -- the commit or the new group that waits for the server
    pending BLOB,
    -- messages of this device since it has new keys, and when that was
    sent INTEGER NOT NULL DEFAULT 0,
    renewed INTEGER NOT NULL DEFAULT 0,
    -- how far this player has read, how far the partner was told so, and how far the partner has read
    read_to INTEGER NOT NULL DEFAULT 0,
    told_to INTEGER NOT NULL DEFAULT 0,
    seen_to INTEGER NOT NULL DEFAULT 0
) WITHOUT ROWID;
CREATE TABLE lumora_messages (
    -- the number the server gave it, so the order is the same on every device
    n INTEGER PRIMARY KEY,
    partner BLOB NOT NULL,
    id BLOB NOT NULL,
    -- not there: a message that cannot be read
    sender BLOB,
    mine INTEGER NOT NULL,
    at INTEGER NOT NULL,
    kind INTEGER NOT NULL,
    state INTEGER NOT NULL,
    -- of an event: what happened, as JSON
    text TEXT,
    search TEXT,
    quote BLOB,
    -- UUIDs, one after the other
    mentions BLOB,
    -- of an invitation: the group
    target BLOB,
    -- as in the message, and what is behind a link as JSON
    files BLOB,
    link TEXT,
    -- the content as it was sent (after a change: that of the change), when the server got it and what it confirmed
    raw BLOB,
    raw_at INTEGER,
    stamp BLOB,
    forwarded INTEGER NOT NULL DEFAULT 0,
    edited INTEGER NOT NULL DEFAULT 0,
    pinned INTEGER,
    UNIQUE (partner, id)
);
CREATE INDEX lumora_messages_order ON lumora_messages (partner, n);
CREATE INDEX lumora_messages_pinned ON lumora_messages (partner, pinned) WHERE pinned IS NOT NULL;
CREATE TABLE lumora_reactions (
    partner BLOB NOT NULL,
    id BLOB NOT NULL,
    account BLOB NOT NULL,
    code INTEGER NOT NULL,
    PRIMARY KEY (partner, id, account)
) WITHOUT ROWID;
-- the codes of links this device made; nobody else has them
CREATE TABLE lumora_links (
    partner BLOB NOT NULL,
    id BLOB NOT NULL,
    code TEXT NOT NULL,
    PRIMARY KEY (partner, id)
) WITHOUT ROWID;
CREATE TABLE lumora_outbox (
    n INTEGER PRIMARY KEY AUTOINCREMENT,
    partner BLOB NOT NULL,
    id BLOB NOT NULL UNIQUE,
    receipt INTEGER NOT NULL,
    content BLOB NOT NULL,
    -- how it was encrypted last
    group_id BLOB,
    epoch INTEGER,
    data BLOB
);
CREATE INDEX lumora_outbox_order ON lumora_outbox (partner, n);
-- from devices that are in no accepted list; shown once they are
CREATE TABLE lumora_held (
    n INTEGER PRIMARY KEY,
    partner BLOB NOT NULL,
    account BLOB NOT NULL,
    public_key BLOB NOT NULL,
    at INTEGER NOT NULL,
    content BLOB NOT NULL,
    stamp BLOB NOT NULL
);
CREATE INDEX lumora_held_order ON lumora_held (partner, n);
CREATE TABLE lumora_sync (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    -- the last entry of the server that was dealt with
    last INTEGER NOT NULL
);
INSERT INTO lumora_sync (id, last) VALUES (1, 0);";

#[derive(Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Kind {
    Text,
    Newer,
    Unreadable,
    Deleted,
    /// Something changed in a group.
    Event,
    /// Into a group, the name of which is the text.
    Invite,
}

const KINDS: [Kind; 6] = [Kind::Text, Kind::Newer, Kind::Unreadable, Kind::Deleted, Kind::Event, Kind::Invite];

#[derive(Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Delivery {
    Waiting,
    Sent,
    Failed,
}

const DELIVERIES: [Delivery; 3] = [Delivery::Waiting, Delivery::Sent, Delivery::Failed];

fn hex<S: Serializer>(bytes: &[u8; 16], out: S) -> std::result::Result<S::Ok, S::Error> {
    out.collect_str(&Hex(bytes))
}

fn maybe_hex<S: Serializer>(bytes: &Option<[u8; 16]>, out: S) -> std::result::Result<S::Ok, S::Error> {
    match bytes {
        Some(bytes) => hex(bytes, out),
        None => out.serialize_none(),
    }
}

fn all_hex<S: Serializer>(all: &[[u8; 16]], out: S) -> std::result::Result<S::Ok, S::Error> {
    out.collect_seq(all.iter().map(|bytes| Hex(bytes).to_string()))
}

pub(crate) struct Hex<'a>(pub &'a [u8; 16]);

impl std::fmt::Display for Hex<'_> {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        self.0.iter().try_for_each(|byte| write!(f, "{byte:02x}"))
    }
}

/// A message as the player sees it. No `Debug`: it must not get into a log.
#[derive(Clone, PartialEq, Eq, Serialize)]
pub struct Message {
    /// Its place in the order, to ask for older ones.
    pub n: i64,
    #[serde(serialize_with = "hex")]
    pub id: MessageId,
    /// The other player of the chat, or the group.
    #[serde(serialize_with = "hex")]
    pub uuid: Account,
    /// Whether it is a group.
    pub group: bool,
    #[serde(serialize_with = "maybe_hex")]
    pub sender: Option<Account>,
    pub mine: bool,
    /// Milliseconds since 1970, by the clock of the server
    pub at: i64,
    pub kind: Kind,
    pub state: Delivery,
    /// The partner has read it.
    pub read: bool,
    pub text: Option<String>,
    pub quote: Option<Quote>,
    pub forwarded: bool,
    pub edited: bool,
    pub pinned: bool,
    pub reactions: Vec<Reaction>,
    #[serde(serialize_with = "all_hex")]
    pub mentions: Vec<Account>,
    /// This player is one of them.
    pub mentioned: bool,
    pub events: Vec<Event>,
    /// The group of an invitation.
    #[serde(serialize_with = "maybe_hex")]
    pub invite: Option<ChatId>,
    /// What came with the text, without the keys.
    pub files: Vec<FileRef>,
    pub link: Option<Page>,
    /// The moderation can be shown that it was written like this.
    pub provable: bool,
}

/// A message for the moderation.
pub struct Evidence {
    /// What was encrypted, with the key of its proof
    pub content: Vec<u8>,
    /// When the server got it
    pub at: i64,
    /// What the server made of it then
    pub stamp: [u8; 32],
}

/// Everybody who reacted in the same way.
#[derive(Clone, PartialEq, Eq, Serialize)]
pub struct Reaction {
    pub code: u8,
    #[serde(serialize_with = "all_hex")]
    pub by: Vec<Account>,
}

/// What a commit changed in a group, with UUIDs as text.
#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Event {
    pub what: What,
    pub who: Vec<String>,
    /// The new name
    pub text: Option<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum What {
    Created,
    Joined,
    Gone,
    Renamed,
    Owner,
}

#[derive(Clone, PartialEq, Eq, Serialize)]
pub struct Quote {
    #[serde(serialize_with = "hex")]
    pub id: MessageId,
    pub mine: bool,
    #[serde(serialize_with = "maybe_hex")]
    pub sender: Option<Account>,
    /// The beginning; none if the message is deleted or not on this device.
    pub text: Option<String>,
    /// How many files are with it.
    pub files: u8,
}

#[derive(Clone, PartialEq, Eq, Serialize)]
pub struct ChatInfo {
    #[serde(serialize_with = "hex")]
    pub uuid: Account,
    pub group: bool,
    /// This player is not in the group any more.
    pub gone: bool,
    /// This device has the keys of the group.
    pub ready: bool,
    #[serde(skip)]
    pub roster: Option<Roster>,
    pub last: Option<Message>,
    pub unread: i64,
    /// Unread messages that mention this player.
    pub mentions: i64,
    /// Messages of devices this player has not accepted.
    pub held: i64,
}

pub(crate) struct Author {
    pub account: Account,
    pub mine: bool,
    /// In a group: what the player may do there.
    pub rights: Option<u8>,
}

impl Author {
    fn may(&self, right: u8) -> bool {
        self.rights.is_none_or(|rights| rights & right != 0)
    }

    /// Messages of others can only be deleted in a group.
    fn deletes_all(&self) -> bool {
        self.rights.is_some() && self.may(roster::DELETE)
    }
}

/// The differences between two rosters that players want to know.
pub(crate) fn events(old: &Roster, new: &Roster) -> Vec<Event> {
    let mut out = vec![];
    let mut tell = |what, who: Vec<&Account>, text| {
        out.push(Event { what, who: who.into_iter().map(|account| Hex(account).to_string()).collect(), text });
    };
    let gone: Vec<_> = old.players.iter().filter(|p| p.joined && !new.has(&p.account)).map(|p| &p.account).collect();
    if !gone.is_empty() {
        tell(What::Gone, gone, None);
    }
    let joined: Vec<_> = new.players.iter().filter(|p| p.joined && !old.has(&p.account)).map(|p| &p.account).collect();
    if !joined.is_empty() {
        tell(What::Joined, joined, None);
    }
    if old.info.name != new.info.name {
        tell(What::Renamed, vec![], Some(new.info.name.clone()));
    }
    if old.owner() != new.owner() {
        tell(What::Owner, new.owner().into_iter().collect(), None);
    }
    out
}

/// Has its place in the history like a message.
pub(crate) fn event(db: &Connection, partner: &Account, author: &Author, n: i64, at: i64, id: &MessageId, events: &[Event]) -> Result<()> {
    if events.is_empty() {
        return Ok(());
    }
    let text = serde_json::to_string(events).map_err(|_| Error::Io)?;
    db.execute(
        "INSERT INTO lumora_messages (n, partner, id, sender, mine, at, kind, state, text) VALUES (?1, ?2, ?3, ?4, ?5, ?6, 4, 1, ?7) ON CONFLICT DO NOTHING",
        (n, partner.as_slice(), id.as_slice(), author.account.as_slice(), author.mine, at, text),
    )?;
    Ok(())
}

/// The row of a chat has to be there before anything else.
///
/// `Invalid`: it is there and of the other sort.
pub(crate) fn chat(db: &Connection, partner: &Account, grouped: bool) -> Result<()> {
    if db.execute("INSERT INTO lumora_chats (partner, grouped) VALUES (?1, ?2) ON CONFLICT DO NOTHING", (partner.as_slice(), grouped))? > 0 {
        return Ok(());
    }
    let known: bool = db.query_row("SELECT grouped FROM lumora_chats WHERE partner = ?1", [partner.as_slice()], |row| row.get(0))?;
    if known == grouped { Ok(()) } else { Err(Error::Invalid) }
}

/// Something that was written here or received. What refers to a message that is not here is passed over.
pub(crate) fn apply(
    db: &Connection,
    partner: &Account,
    author: &Author,
    n: i64,
    at: i64,
    id: &MessageId,
    content: &Content,
    state: Delivery,
) -> Result<()> {
    let (partner_key, mine, sender) = (partner.as_slice(), author.mine, author.account.as_slice());
    match content {
        Content::Text(Text { text, quote, forwarded, mentions, files, link }) => {
            let mentions = (!mentions.is_empty() && author.rights.is_some()).then(|| mentions.concat());
            let link = link.as_ref().map(serde_json::to_string).transpose().map_err(|_| Error::Io)?;
            db.execute(
                "INSERT INTO lumora_messages (n, partner, id, sender, mine, at, kind, state, text, search, quote, forwarded, mentions, files, link)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, 0, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14) ON CONFLICT DO NOTHING",
                (
                    n,
                    partner_key,
                    id.as_slice(),
                    sender,
                    mine,
                    at,
                    state as i64,
                    text,
                    searched(text, files),
                    quote.as_ref().map(|q| q.as_slice()),
                    forwarded,
                    mentions,
                    (!files.is_empty()).then(|| file::write_all(files)),
                    link,
                ),
            )?;
            // whoever answers has read what came before, also on another device
            if mine && state == Delivery::Sent {
                db.execute("UPDATE lumora_chats SET read_to = max(read_to, ?2) WHERE partner = ?1", (partner_key, n))?;
            }
        }
        Content::Edit { target, text } => {
            let files: Option<Option<Vec<u8>>> = db
                .query_row(
                    "SELECT files FROM lumora_messages WHERE partner = ?1 AND id = ?2 AND sender = ?3 AND kind = 0",
                    (partner_key, target.as_slice(), sender),
                    |row| row.get(0),
                )
                .optional()?;
            // the card of a link was about the old text
            db.execute(
                "UPDATE lumora_messages SET text = ?4, search = ?5, edited = 1, link = NULL
                 WHERE partner = ?1 AND id = ?2 AND sender = ?3 AND kind = 0",
                (partner_key, target.as_slice(), sender, text, searched(text, &read_files(files.flatten())?)),
            )?;
        }
        Content::Delete { target } => {
            let deleted = db.execute(
                "UPDATE lumora_messages SET kind = 3, text = NULL, search = NULL, quote = NULL, pinned = NULL, edited = 0, forwarded = 0,
                 mentions = NULL, files = NULL, link = NULL, raw = NULL, raw_at = NULL, stamp = NULL WHERE partner = ?1 AND id = ?2 AND (sender = ?3 OR ?4) AND kind IN (0, 1)",
                (partner_key, target.as_slice(), sender, author.deletes_all()),
            )?;
            if deleted > 0 {
                db.execute("DELETE FROM lumora_reactions WHERE partner = ?1 AND id = ?2", (partner_key, target.as_slice()))?;
            }
        }
        Content::Reaction { target, code: 0 } => {
            db.execute("DELETE FROM lumora_reactions WHERE partner = ?1 AND id = ?2 AND account = ?3", (partner_key, target.as_slice(), sender))?;
        }
        Content::Reaction { target, code } => {
            db.execute(
                "INSERT INTO lumora_reactions (partner, id, account, code)
                 SELECT partner, id, ?3, ?4 FROM lumora_messages WHERE partner = ?1 AND id = ?2 AND kind = 0
                 ON CONFLICT (partner, id, account) DO UPDATE SET code = excluded.code",
                (partner_key, target.as_slice(), sender, code),
            )?;
        }
        Content::Pin { .. } if !author.may(roster::PIN) => {}
        Content::Pin { target, on: true } => {
            db.execute(
                "UPDATE lumora_messages SET pinned = ?3 WHERE partner = ?1 AND id = ?2 AND kind = 0 AND pinned IS NULL
                 AND (SELECT count(*) FROM lumora_messages WHERE partner = ?1 AND pinned IS NOT NULL) < ?4",
                (partner_key, target.as_slice(), n, MAX_PINS),
            )?;
        }
        Content::Pin { target, on: false } => {
            db.execute("UPDATE lumora_messages SET pinned = NULL WHERE partner = ?1 AND id = ?2", (partner_key, target.as_slice()))?;
        }
        Content::Invite { chat, name } => {
            if author.rights.is_none() {
                db.execute(
                    "INSERT INTO lumora_messages (n, partner, id, sender, mine, at, kind, state, text, target)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, 5, ?7, ?8, ?9) ON CONFLICT DO NOTHING",
                    (n, partner_key, id.as_slice(), sender, mine, at, state as i64, name, chat.as_slice()),
                )?;
            }
        }
        // in a group nobody tells the others
        Content::Read { .. } if author.rights.is_some() => {}
        Content::Read { target } => {
            // of the partner: own messages. From another device of this player: those of the partner
            let column = if mine { "read_to" } else { "seen_to" };
            db.execute(
                &format!(
                    "UPDATE lumora_chats SET {column} = max({column}, coalesce(
                         (SELECT n FROM lumora_messages WHERE partner = ?1 AND id = ?2 AND mine = ?3 AND n < ?4), 0)) WHERE partner = ?1"
                ),
                (partner_key, target.as_slice(), !mine, WAITING),
            )?;
        }
    }
    Ok(())
}

/// What can be found of a message.
fn searched(text: &str, files: &[FileRef]) -> String {
    files.iter().fold(text.to_lowercase(), |all, file| all + "\n" + &file.name.to_lowercase())
}

fn read_files(files: Option<Vec<u8>>) -> Result<Vec<FileRef>> {
    files.map_or(Ok(vec![]), |files| file::read_all(&mut Reader(&files)).map_err(|_| Error::Corrupt))
}

/// Keeps what the server confirmed, after [`apply`]: of a text and of the last change of it.
pub(crate) fn prove(
    db: &Connection,
    partner: &Account,
    author: &Author,
    at: i64,
    id: &MessageId,
    content: &Content,
    raw: &[u8],
    stamp: &[u8; 32],
) -> Result<()> {
    let (target, first) = match content {
        Content::Text(_) => (id, true),
        Content::Edit { target, .. } => (target, false),
        _ => return Ok(()),
    };
    // a second text with the same ID was passed over
    db.execute(
        "UPDATE lumora_messages SET raw = ?4, raw_at = ?5, stamp = ?6
         WHERE partner = ?1 AND id = ?2 AND sender = ?3 AND kind = 0 AND (raw IS NULL OR NOT ?7)",
        (partner.as_slice(), target.as_slice(), author.account.as_slice(), raw, at, stamp.as_slice(), first),
    )?;
    Ok(())
}

pub(crate) fn evidence(db: &Connection, partner: &Account, id: &MessageId) -> Result<Option<Evidence>> {
    Ok(db
        .query_row(
            "SELECT raw, raw_at, stamp FROM lumora_messages WHERE partner = ?1 AND id = ?2 AND kind = 0 AND raw IS NOT NULL",
            (partner.as_slice(), id.as_slice()),
            |row| Ok(Evidence { content: row.get(0)?, at: row.get(1)?, stamp: row.get(2)? }),
        )
        .optional()?)
}

/// A text of the history with everything it has. `which`: more SQL about the row.
pub(crate) fn written(db: &Connection, partner: &Account, id: &MessageId, which: &str) -> Result<Option<Text>> {
    let sql = format!("SELECT text, quote, forwarded, mentions, files, link FROM lumora_messages WHERE partner = ?1 AND id = ?2 AND kind = 0 AND {which}");
    let found: Option<(Text, Option<Vec<u8>>)> = db
        .query_row(&sql, (partner.as_slice(), id.as_slice()), |row| {
            let text = Text {
                text: row.get(0)?,
                quote: row.get(1)?,
                forwarded: row.get(2)?,
                mentions: accounts(row.get(3)?),
                files: vec![],
                link: page_of(row.get(5)?),
            };
            Ok((text, row.get(4)?))
        })
        .optional()?;
    found.map(|(text, files)| Ok(Text { files: read_files(files)?, ..text })).transpose()
}

/// Whether another message has this file as well.
pub(crate) fn elsewhere(db: &Connection, partner: &Account, id: &MessageId, file: &[u8; 16]) -> Result<bool> {
    let sql = "SELECT EXISTS (SELECT 1 FROM lumora_messages WHERE files IS NOT NULL AND instr(files, ?3) > 0 AND NOT (partner = ?1 AND id = ?2))";
    Ok(db.query_row(sql, (partner.as_slice(), id.as_slice(), file.as_slice()), |row| row.get(0))?)
}

fn accounts(bytes: Option<Vec<u8>>) -> Vec<Account> {
    bytes.unwrap_or_default().chunks_exact(16).filter_map(|account| account.try_into().ok()).collect()
}

fn page_of(json: Option<String>) -> Option<Page> {
    json.and_then(|json| serde_json::from_str(&json).ok())
}

/// A place in the history for something that cannot be shown; several in a row are one.
pub(crate) fn note(db: &Connection, partner: &Account, n: i64, at: i64, id: &MessageId, mine: bool, kind: Kind) -> Result<()> {
    let last: Option<i64> = db
        .query_row(
            "SELECT kind FROM lumora_messages WHERE partner = ?1 AND n < ?2 ORDER BY n DESC LIMIT 1",
            (partner.as_slice(), WAITING),
            |row| row.get(0),
        )
        .optional()?;
    if last != Some(kind as i64) {
        db.execute(
            "INSERT INTO lumora_messages (n, partner, id, mine, at, kind, state) VALUES (?1, ?2, ?3, ?4, ?5, ?6, 1) ON CONFLICT DO NOTHING",
            (n, partner.as_slice(), id.as_slice(), mine, at, kind as i64),
        )?;
    }
    Ok(())
}

pub(crate) struct Held {
    pub n: i64,
    pub partner: Account,
    pub account: Account,
    pub key: Vec<u8>,
    pub at: i64,
    pub content: Vec<u8>,
    pub stamp: [u8; 32],
}

pub(crate) fn hold(db: &Connection, held: &Held) -> Result<()> {
    db.execute(
        "INSERT INTO lumora_held (n, partner, account, public_key, at, content, stamp) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
        (held.n, held.partner.as_slice(), held.account.as_slice(), &held.key, held.at, &held.content, held.stamp.as_slice()),
    )?;
    db.execute(
        "DELETE FROM lumora_held WHERE partner = ?1 AND n <= (SELECT n FROM lumora_held WHERE partner = ?1 ORDER BY n DESC LIMIT 1 OFFSET ?2)",
        (held.partner.as_slice(), MAX_HELD),
    )?;
    Ok(())
}

pub(crate) fn held(db: &Connection) -> Result<Vec<Held>> {
    Ok(db
        .prepare("SELECT n, partner, account, public_key, at, content, stamp FROM lumora_held ORDER BY n")?
        .query_map([], |row| {
            Ok(Held {
                n: row.get(0)?,
                partner: row.get(1)?,
                account: row.get(2)?,
                key: row.get(3)?,
                at: row.get(4)?,
                content: row.get(5)?,
                stamp: row.get(6)?,
            })
        })?
        .collect::<rusqlite::Result<_>>()?)
}

pub(crate) fn release(db: &Connection, n: i64) -> Result<()> {
    db.execute("DELETE FROM lumora_held WHERE n = ?1", [n])?;
    Ok(())
}

/// Checks that a message is there and that the player may do this with it, before anything goes out.
pub(crate) fn check_target(db: &Connection, partner: &Account, author: &Author, content: &Content) -> Result<()> {
    let (target, own) = match content {
        Content::Text(Text { quote: None, .. }) => return Ok(()),
        Content::Invite { .. } if author.rights.is_none() => return Ok(()),
        Content::Pin { .. } if !author.may(roster::PIN) => return Err(Error::Invalid),
        Content::Text(Text { quote: Some(target), .. }) | Content::Reaction { target, .. } | Content::Pin { target, .. } => (target, false),
        Content::Delete { target } => (target, !author.deletes_all()),
        Content::Edit { target, .. } => (target, true),
        Content::Read { .. } | Content::Invite { .. } => return Err(Error::Invalid),
    };
    let (mine, kind, sent): (bool, i64, bool) = db
        .query_row(
            "SELECT mine, kind, state = 1 FROM lumora_messages WHERE partner = ?1 AND id = ?2",
            (partner.as_slice(), target.as_slice()),
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .optional()?
        .ok_or(Error::Invalid)?;
    if !sent || own && !mine || kind != Kind::Text as i64 {
        return Err(Error::Invalid);
    }
    if matches!(content, Content::Pin { on: true, .. }) && pins(db, partner)?.len() as i64 >= MAX_PINS {
        return Err(Error::Invalid);
    }
    Ok(())
}

const SELECT: &str = "SELECT m.n, m.id, m.partner, m.mine, m.at, m.kind, m.state, m.text, m.forwarded, m.edited, m.pinned IS NOT NULL,
    m.mine AND m.state = 1 AND m.n <= c.seen_to,
    (SELECT group_concat(hex(r.account) || r.code) FROM lumora_reactions r WHERE r.partner = m.partner AND r.id = m.id),
    m.quote, coalesce(q.mine, 0), q.sender, CASE WHEN q.kind = 0 THEN substr(q.text, 1, 160) END,
    c.grouped, m.sender, m.mentions, m.target,
    coalesce(instr(m.mentions, (SELECT account FROM lumora_device)) > 0, 0),
    m.files, m.link, m.raw IS NOT NULL, coalesce(unicode(substr(q.files, 1, 1)), 0)
    FROM lumora_messages m JOIN lumora_chats c ON c.partner = m.partner
    LEFT JOIN lumora_messages q ON q.partner = m.partner AND q.id = m.quote ";

fn message(row: &Row) -> rusqlite::Result<Message> {
    let pick = |i: usize, max: usize| -> rusqlite::Result<usize> {
        let value: i64 = row.get(i)?;
        usize::try_from(value).ok().filter(|v| *v < max).ok_or(rusqlite::Error::IntegralValueOutOfRange(i, value))
    };
    let quote: Option<MessageId> = row.get(13)?;
    let kind = KINDS[pick(5, KINDS.len())?];
    let text: Option<String> = row.get(7)?;
    let (text, events) = if kind == Kind::Event {
        (None, text.and_then(|text| serde_json::from_str(&text).ok()).unwrap_or_default())
    } else {
        (text, vec![])
    };
    Ok(Message {
        n: row.get(0)?,
        id: row.get(1)?,
        uuid: row.get(2)?,
        group: row.get(17)?,
        sender: row.get(18)?,
        mine: row.get(3)?,
        at: row.get(4)?,
        kind,
        state: DELIVERIES[pick(6, DELIVERIES.len())?],
        text,
        forwarded: row.get(8)?,
        edited: row.get(9)?,
        pinned: row.get(10)?,
        read: row.get(11)?,
        reactions: reactions(row.get::<_, Option<String>>(12)?.as_deref().unwrap_or_default()),
        quote: match quote {
            None => None,
            Some(id) => Some(Quote { id, mine: row.get(14)?, sender: row.get(15)?, text: row.get(16)?, files: row.get(25)? }),
        },
        mentions: accounts(row.get(19)?),
        mentioned: row.get(21)?,
        events,
        invite: row.get(20)?,
        files: read_files(row.get(22)?).unwrap_or_default(),
        link: page_of(row.get(23)?),
        provable: row.get(24)?,
    })
}

/// "<UUID><code>,…" by code.
fn reactions(text: &str) -> Vec<Reaction> {
    let mut out: Vec<Reaction> = vec![];
    for (account, code) in text.split(',').filter_map(|one| one.split_at_checked(32)) {
        let account = crate::courier::hex(&account.to_ascii_lowercase());
        let code = code.parse().ok().filter(|code| (1..=REACTIONS).contains(code));
        let (Some(account), Some(code)) = (account, code) else { continue };
        match out.iter_mut().find(|reaction| reaction.code == code) {
            Some(reaction) => reaction.by.push(account),
            None => out.push(Reaction { code, by: vec![account] }),
        }
    }
    out.sort_by_key(|reaction| reaction.code);
    out
}

fn messages(db: &Connection, rest: &str, args: impl rusqlite::Params) -> Result<Vec<Message>> {
    Ok(db.prepare_cached(&format!("{SELECT}{rest}"))?.query_map(args, message)?.collect::<rusqlite::Result<_>>()?)
}

/// The newest ones before `before`, the oldest of them first.
pub(crate) fn page(db: &Connection, partner: &Account, before: i64, max: usize) -> Result<Vec<Message>> {
    let mut page = messages(
        db,
        "WHERE m.partner = ?1 AND m.n < ?2 ORDER BY m.n DESC LIMIT ?3",
        (partner.as_slice(), before, max.min(MAX_PAGE) as i64),
    )?;
    page.reverse();
    Ok(page)
}

pub(crate) fn one(db: &Connection, partner: &Account, id: &MessageId) -> Result<Option<Message>> {
    Ok(messages(db, "WHERE m.partner = ?1 AND m.id = ?2", (partner.as_slice(), id.as_slice()))?.pop())
}

/// The last pinned first.
pub(crate) fn pins(db: &Connection, partner: &Account) -> Result<Vec<Message>> {
    messages(db, "WHERE m.partner = ?1 AND m.pinned IS NOT NULL ORDER BY m.pinned DESC", [partner.as_slice()])
}

/// The newest first; in all chats without `partner`.
pub(crate) fn search(db: &Connection, partner: Option<&Account>, text: &str, before: i64, max: usize) -> Result<Vec<Message>> {
    let text = text.trim().to_lowercase();
    if text.is_empty() {
        return Ok(vec![]);
    }
    messages(
        db,
        "WHERE (?1 IS NULL OR m.partner = ?1) AND m.kind = 0 AND m.n < ?2 AND instr(m.search, ?3) > 0 ORDER BY m.n DESC LIMIT ?4",
        (partner.map(|p| p.as_slice()), before, text, max.min(MAX_PAGE) as i64),
    )
}

/// Every group and every chat with something in it, the newest first.
pub(crate) fn chats(db: &Connection) -> Result<Vec<ChatInfo>> {
    let mut out: Vec<ChatInfo> = db
        .prepare_cached(
            "SELECT partner,
                 (SELECT count(*) FROM lumora_messages m WHERE m.partner = c.partner AND m.n > c.read_to AND m.mine = 0 AND m.kind IN (0, 1, 5)),
                 (SELECT count(*) FROM lumora_held h WHERE h.partner = c.partner),
                 grouped, gone, group_id IS NOT NULL, roster,
                 (SELECT count(*) FROM lumora_messages m WHERE m.partner = c.partner AND m.n > c.read_to AND m.mine = 0
                     AND instr(m.mentions, (SELECT account FROM lumora_device)) > 0)
             FROM lumora_chats c",
        )?
        .query_map([], |row| {
            Ok(ChatInfo {
                uuid: row.get(0)?,
                last: None,
                unread: row.get(1)?,
                held: row.get(2)?,
                group: row.get(3)?,
                gone: row.get(4)?,
                ready: row.get(5)?,
                roster: row.get::<_, Option<Vec<u8>>>(6)?.and_then(|bytes| Roster::parse(&bytes).ok()),
                mentions: row.get(7)?,
            })
        })?
        .collect::<rusqlite::Result<_>>()?;
    for chat in &mut out {
        chat.last = page(db, &chat.uuid, i64::MAX, 1)?.pop();
    }
    out.retain(|chat| chat.group || chat.last.is_some() || chat.held > 0);
    out.sort_by_key(|chat| std::cmp::Reverse(chat.last.as_ref().map_or(0, |last| last.at)));
    Ok(out)
}

/// The newest message of the partner, if the partner was not told yet that it is read.
pub(crate) fn read(db: &Connection, partner: &Account, tell: bool) -> Result<Option<MessageId>> {
    let newest: Option<(i64, MessageId)> = db
        .query_row(
            "SELECT n, id FROM lumora_messages WHERE partner = ?1 AND mine = 0 AND kind IN (0, 1, 3, 5) ORDER BY n DESC LIMIT 1",
            [partner.as_slice()],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;
    let Some((n, id)) = newest else { return Ok(None) };
    db.execute("UPDATE lumora_chats SET read_to = max(read_to, ?2) WHERE partner = ?1", (partner.as_slice(), n))?;
    let new = tell && db.execute("UPDATE lumora_chats SET told_to = ?2 WHERE partner = ?1 AND told_to < ?2", (partner.as_slice(), n))? > 0;
    Ok(new.then_some(id))
}

/// Everything of a chat on this device, without what still has to be sent.
pub(crate) fn clear(db: &Connection, partner: &Account) -> Result<()> {
    for table in ["lumora_reactions", "lumora_held", "lumora_outbox", "lumora_messages"] {
        db.execute(&format!("DELETE FROM {table} WHERE partner = ?1"), [partner.as_slice()])?;
    }
    Ok(())
}
