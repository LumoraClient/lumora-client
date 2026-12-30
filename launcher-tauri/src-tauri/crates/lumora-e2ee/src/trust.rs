use std::path::Path;

use rusqlite::{Connection, OptionalExtension};

use crate::db::{self, Access};
use crate::wire::now_ms;
use crate::{safety_number, Account, DbKey, DeviceId, DeviceList, Error, PublicKey, Result};
#[cfg(feature = "identity")]
use crate::Identity;

const TABLES: &str = "
CREATE TABLE trust_owner (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    account BLOB NOT NULL
);
-- new_list: another identity than before, not accepted yet
CREATE TABLE trust_contacts (
    account BLOB PRIMARY KEY,
    list BLOB NOT NULL,
    since INTEGER NOT NULL,
    verified INTEGER NOT NULL DEFAULT 0,
    new_list BLOB,
    -- devices that came with a list while nobody could be told about them
    untold INTEGER NOT NULL DEFAULT 0
);
-- identities a contact had before, or that the player has refused: they never come back; list: the last one known
CREATE TABLE trust_replaced (
    account BLOB NOT NULL REFERENCES trust_contacts ON DELETE CASCADE,
    identity BLOB NOT NULL,
    list BLOB NOT NULL,
    PRIMARY KEY (account, identity)
);";
/// Far more identities than anyone ever has; after that a server only wants to fill the disk.
const MAX_REPLACED: i64 = 1000;

/// What the server says about the identity of an account.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct IdentityData {
    pub list: Vec<u8>,
    pub sig: Vec<u8>,
    /// Removed by the server, but still in the list.
    pub blocked: Vec<DeviceId>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Verdict {
    First,
    Same,
    /// The known identity has signed devices that were not there before.
    NewDevices,
    /// Another identity. Stays until the player accepts it.
    Changed { was_verified: bool },
    /// The accepted identity is shown again, after another one that nobody has accepted. Nothing is decided by that: the
    /// player keeps the one or accepts the other.
    Back,
    /// Older than what is known, or a second list with the same number: never use it.
    Rollback,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Contact {
    /// The newest one known, also if it is not accepted yet.
    pub identity: PublicKey,
    pub generation: u32,
    pub number: u64,
    /// The player has compared the safety number of this identity.
    pub verified: bool,
    /// Another identity than before that nobody has accepted yet.
    pub unaccepted: bool,
    /// The identity before the change was compared.
    pub was_verified: bool,
    /// When the accepted identity was first seen, in milliseconds since 1970.
    pub since: u64,
}

/// The identities that were seen, for launcher and game together. The own account is in it too: its list has to be
/// checked like every other, and safety numbers need it.
pub struct Trust {
    db: Connection,
    account: Account,
}

struct Row {
    list: DeviceList,
    new: Option<DeviceList>,
    verified: bool,
    since: u64,
    untold: bool,
}

impl Row {
    fn newest(&self) -> &DeviceList {
        self.new.as_ref().unwrap_or(&self.list)
    }
}

impl Trust {
    pub fn create(path: &Path, key: &DbKey, account: &Account) -> Result<Self> {
        db::create(path, key, 1, |db| {
            let tx = db::begin(db)?;
            tx.execute_batch(TABLES)?;
            tx.execute("INSERT INTO trust_owner (id, account) VALUES (1, ?1)", [account.as_slice()])?;
            Ok(tx.commit()?)
        })?;
        Self::open(path, key, account)
    }

    /// Never makes a missing file: that would silently forget everyone.
    pub fn open(path: &Path, key: &DbKey, account: &Account) -> Result<Self> {
        let db = db::open(path, key, Access::Shared, &[])?;
        let owner: Vec<u8> = db.query_row("SELECT account FROM trust_owner WHERE id = 1", [], |row| row.get(0))?;
        if owner != account { Err(Error::Invalid) } else { Ok(Self { db, account: *account }) }
    }

    /// Checks form and signature of a list and compares it with what is known.
    pub fn check(&mut self, account: &Account, data: &IdentityData) -> Result<Verdict> {
        let list = DeviceList::parse(&data.list)?;
        list.verify(&data.sig, account)?;
        let tx = db::begin(&mut self.db)?;
        let Some(row) = load(&tx, account)? else {
            tx.execute(
                "INSERT INTO trust_contacts (account, list, since) VALUES (?1, ?2, ?3)",
                (account.as_slice(), &data.list, now_ms() as i64),
            )?;
            tx.commit()?;
            return Ok(Verdict::First);
        };
        let changed = Verdict::Changed { was_verified: row.verified };
        let pending = row.new.as_ref().filter(|new| new.identity == list.identity);
        if pending.is_some() || list.identity == row.list.identity {
            let known = pending.unwrap_or(&row.list);
            let order = (list.generation, list.number).cmp(&(known.generation, known.number));
            if order.is_lt() || order.is_eq() && list != *known {
                return Ok(Verdict::Rollback);
            }
            let added = list.devices.iter().any(|device| known.device(&device.id).is_none() && !data.blocked.contains(&device.id));
            let verdict = match (pending, &row.new) {
                (Some(_), _) => changed,
                (None, Some(_)) => Verdict::Back,
                (None, None) if added || row.untold => Verdict::NewDevices,
                (None, None) => Verdict::Same,
            };
            // told as soon as the player has decided
            let untold = match verdict {
                Verdict::Back => added || row.untold,
                Verdict::NewDevices => false,
                _ => row.untold,
            };
            if order.is_gt() || untold != row.untold {
                let column = if pending.is_some() { "new_list" } else { "list" };
                tx.execute(
                    &format!("UPDATE trust_contacts SET {column} = ?2, untold = ?3 WHERE account = ?1"),
                    (account.as_slice(), &data.list, untold),
                )?;
                tx.commit()?;
            }
            return Ok(verdict);
        }
        let (count, known): (i64, bool) = tx.query_row(
            "SELECT count(*), coalesce(max(identity = ?2), 0) FROM trust_replaced WHERE account = ?1",
            (account.as_slice(), list.identity.as_slice()),
            |row| Ok((row.get(0)?, row.get(1)?)),
        )?;
        // The generation alone says nothing here: whoever makes an identity writes any number into its list, and an
        // account that was deleted begins with 1 again.
        if known || count >= MAX_REPLACED {
            return Ok(Verdict::Rollback);
        }
        if let Some(skipped) = &row.new {
            replaced(&tx, account, skipped)?;
        }
        tx.execute("UPDATE trust_contacts SET new_list = ?2 WHERE account = ?1", (account.as_slice(), &data.list))?;
        tx.commit()?;
        Ok(changed)
    }

    /// The player goes on with the new identity without having compared it.
    pub fn accept(&mut self, account: &Account) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        let row = load(&tx, account)?.ok_or(Error::NotTrusted)?;
        accept(&tx, account, &row)?;
        Ok(tx.commit()?)
    }

    /// The player stays with the accepted identity and refuses the new one, which never comes back. What was compared stays
    /// compared. `Invalid` if there is no new one.
    pub fn keep(&mut self, account: &Account) -> Result<()> {
        let tx = db::begin(&mut self.db)?;
        let refused = load(&tx, account)?.and_then(|row| row.new).ok_or(Error::Invalid)?;
        replaced(&tx, account, &refused)?;
        tx.execute("UPDATE trust_contacts SET new_list = NULL WHERE account = ?1", [account.as_slice()])?;
        Ok(tx.commit()?)
    }

    /// The player has compared this safety number, the one that was shown. It accepts a new identity, but only the one
    /// the number belongs to: it may have changed again in the meantime.
    pub fn set_verified(&mut self, account: &Account, number: &str) -> Result<()> {
        let own = self.account;
        let tx = db::begin(&mut self.db)?;
        if number_for(&tx, &own, account)? != number {
            return Err(Error::NotTrusted);
        }
        let row = load(&tx, account)?.ok_or(Error::NotTrusted)?;
        accept(&tx, account, &row)?;
        tx.execute("UPDATE trust_contacts SET verified = 1 WHERE account = ?1", [account.as_slice()])?;
        Ok(tx.commit()?)
    }

    pub fn clear_verified(&mut self, account: &Account) -> Result<()> {
        let changed = self.db.execute("UPDATE trust_contacts SET verified = 0 WHERE account = ?1", [account.as_slice()])?;
        if changed == 0 { Err(Error::NotTrusted) } else { Ok(()) }
    }

    pub fn state(&self, account: &Account) -> Result<Option<Contact>> {
        Ok(load(&self.db, account)?.map(|row| {
            let (newest, unaccepted) = (row.newest(), row.new.is_some());
            Contact {
                identity: newest.identity,
                generation: newest.generation,
                number: newest.number,
                verified: row.verified && !unaccepted,
                unaccepted,
                was_verified: row.verified && unaccepted,
                since: row.since,
            }
        }))
    }

    /// The devices of an account, only while its identity is accepted.
    pub fn list(&self, account: &Account) -> Result<DeviceList> {
        accepted(&self.db, account)
    }

    /// The newest list of the own account that this identity has signed, also while the server shows another identity: the
    /// private key decides which one is the own.
    #[cfg(feature = "identity")]
    pub fn own_list(&self, identity: &Identity) -> Result<DeviceList> {
        let row = load(&self.db, &self.account)?.ok_or(Error::NotTrusted)?;
        let mine = |list: &DeviceList| list.identity == identity.public();
        row.new.filter(mine).or(Some(row.list).filter(mine)).ok_or(Error::NotTrusted)
    }

    /// Goes back to an identity of the own account that was replaced or refused here; every other one is refused from then
    /// on. The private key only shows that it is an own one: it may have been replaced because someone stole it, so the
    /// player has to ask for this. `Invalid`: not a list signed by this identity. `NotTrusted`: a newer one, or another
    /// with the same number, was already known; nothing changes.
    #[cfg(feature = "identity")]
    pub fn restore(&mut self, identity: &Identity, data: &IdentityData) -> Result<()> {
        let own = self.account;
        let list = DeviceList::parse(&data.list)?;
        list.verify(&data.sig, &own)?;
        if list.identity != identity.public() {
            return Err(Error::Invalid);
        }
        let tx = db::begin(&mut self.db)?;
        let row = load(&tx, &own)?.ok_or(Error::NotTrusted)?;
        let before: Option<Vec<u8>> = tx
            .query_row(
                "SELECT list FROM trust_replaced WHERE account = ?1 AND identity = ?2",
                (own.as_slice(), list.identity.as_slice()),
                |row| row.get(0),
            )
            .optional()?;
        let before = before.map(|bytes| DeviceList::parse(&bytes).map_err(|_| Error::Corrupt)).transpose()?;
        let same = row.list.identity == list.identity;
        for known in [Some(row.list), row.new, before].into_iter().flatten() {
            if known.identity != list.identity {
                replaced(&tx, &own, &known)?;
            } else if (list.generation, list.number) < (known.generation, known.number)
                || (list.generation, list.number) == (known.generation, known.number) && list != known
            {
                return Err(Error::NotTrusted);
            }
        }
        tx.execute("DELETE FROM trust_replaced WHERE account = ?1 AND identity = ?2", (own.as_slice(), list.identity.as_slice()))?;
        tx.execute("UPDATE trust_contacts SET list = ?2, new_list = NULL WHERE account = ?1", (own.as_slice(), &data.list))?;
        if !same {
            tx.execute(
                "UPDATE trust_contacts SET verified = 0, untold = 0, since = ?2 WHERE account = ?1",
                (own.as_slice(), now_ms() as i64),
            )?;
        }
        Ok(tx.commit()?)
    }

    /// 60 digits for the newest identity known of the other player. The own identity has to be accepted.
    pub fn safety_number(&self, other: &Account) -> Result<String> {
        number_for(&self.db, &self.account, other)
    }
}

fn load(db: &Connection, account: &Account) -> Result<Option<Row>> {
    let row = db
        .query_row("SELECT list, new_list, verified, since, untold FROM trust_contacts WHERE account = ?1", [account.as_slice()], |row| {
            Ok((row.get::<_, Vec<u8>>(0)?, row.get::<_, Option<Vec<u8>>>(1)?, row.get(2)?, row.get::<_, i64>(3)?, row.get(4)?))
        })
        .optional()?;
    let Some((list, new, verified, since, untold)) = row else { return Ok(None) };
    let parse = |bytes: Vec<u8>| DeviceList::parse(&bytes).ok().filter(|list| list.account == *account).ok_or(Error::Corrupt);
    Ok(Some(Row { list: parse(list)?, new: new.map(parse).transpose()?, verified, since: since.max(0) as u64, untold }))
}

fn accepted(db: &Connection, account: &Account) -> Result<DeviceList> {
    load(db, account)?.filter(|row| row.new.is_none()).map(|row| row.list).ok_or(Error::NotTrusted)
}

fn number_for(db: &Connection, own: &Account, other: &Account) -> Result<String> {
    if own == other {
        return Err(Error::Invalid);
    }
    let own_identity = accepted(db, own)?.identity;
    let row = load(db, other)?.ok_or(Error::NotTrusted)?;
    Ok(safety_number(own, &own_identity, other, &row.newest().identity))
}

fn accept(db: &Connection, account: &Account, row: &Row) -> Result<()> {
    if row.new.is_some() {
        replaced(db, account, &row.list)?;
        db.execute(
            "UPDATE trust_contacts SET list = new_list, new_list = NULL, verified = 0, untold = 0, since = ?2 WHERE account = ?1",
            (account.as_slice(), now_ms() as i64),
        )?;
    }
    Ok(())
}

fn replaced(db: &Connection, account: &Account, list: &DeviceList) -> Result<()> {
    db.execute(
        "INSERT OR REPLACE INTO trust_replaced (account, identity, list) VALUES (?1, ?2, ?3)",
        (account.as_slice(), list.identity.as_slice(), list.bytes()),
    )?;
    Ok(())
}
