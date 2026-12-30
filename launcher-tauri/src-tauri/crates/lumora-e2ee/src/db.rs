//! Opening and making databases. A file is only touched after SQLCipher has shown that it is there: without it, SQLite
//! would write everything in plain text and say nothing.

use std::fmt::Write;
use std::path::{Path, PathBuf};
use std::time::Duration;

use rusqlite::{Connection, OpenFlags, Transaction, TransactionBehavior};
use zeroize::Zeroizing;

use crate::{DbKey, Error, Result};

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Access {
    /// One process, until it closes the database.
    Exclusive,
    /// Launcher and game at the same time.
    Shared,
}

/// SQLCipher is compiled in and works.
pub(crate) fn check_cipher() -> Result<()> {
    let db = Connection::open_in_memory().map_err(|_| Error::Unavailable)?;
    // plain SQLite does not know this pragma and answers with nothing
    let version: String = db.query_row("PRAGMA cipher_version", [], |row| row.get(0)).map_err(|_| Error::Unavailable)?;
    if version.is_empty() { Err(Error::Unavailable) } else { Ok(()) }
}

/// Makes a database with everything in it, or none at all: the file gets its name when it is complete.
pub(crate) fn create(path: &Path, key: &DbKey, version: i64, fill: impl FnOnce(&mut Connection) -> Result<()>) -> Result<()> {
    check_cipher()?;
    if path.try_exists()? {
        return Err(Error::Invalid);
    }
    let new = beside(path, ".new");
    // left behind by a crash; nobody ever knew the keys in it
    for old in [&new, &beside(path, ".new-journal")] {
        match std::fs::remove_file(old) {
            Err(error) if error.kind() != std::io::ErrorKind::NotFound => return Err(Error::Io),
            _ => {}
        }
    }
    let mut db = connect(&new, key, Access::Exclusive, true)?;
    fill(&mut db)?;
    db.pragma_update(None, "user_version", version)?;
    db.close().map_err(|_| Error::Io)?;
    std::fs::rename(&new, path)?;
    #[cfg(unix)]
    if let Some(dir) = path.parent() {
        std::fs::File::open(dir)?.sync_all()?;
    }
    Ok(())
}

/// `steps` has the SQL that leads from version 1 to 2, from 2 to 3 and so on up to the one of this build. OpenMLS keeps the
/// version of its own tables itself.
pub(crate) fn open(path: &Path, key: &DbKey, access: Access, steps: &[&str]) -> Result<Connection> {
    check_cipher()?;
    let mut db = connect(path, key, access, false)?;
    let version = |db: &Connection| db.query_row("PRAGMA user_version", [], |row| row.get::<_, i64>(0));
    let newest = steps.len() as i64 + 1;
    let found = version(&db)?;
    if found > newest {
        return Err(Error::Newer);
    }
    if found < 1 {
        return Err(Error::Corrupt);
    }
    if found < newest {
        let tx = begin(&mut db)?;
        // another process may have been faster
        for step in &steps[version(&tx)? as usize - 1..] {
            tx.execute_batch(step)?;
        }
        tx.pragma_update(None, "user_version", newest)?;
        tx.commit()?;
    }
    Ok(db)
}

/// Writes at once: a transaction that began reading could fail later, when another process writes.
pub(crate) fn begin(db: &mut Connection) -> Result<Transaction<'_>> {
    Ok(db.transaction_with_behavior(TransactionBehavior::Immediate)?)
}

fn beside(path: &Path, ending: &str) -> PathBuf {
    let mut name = path.as_os_str().to_owned();
    name.push(ending);
    name.into()
}

fn connect(path: &Path, key: &DbKey, access: Access, create: bool) -> Result<Connection> {
    let mut flags = OpenFlags::SQLITE_OPEN_READ_WRITE | OpenFlags::SQLITE_OPEN_NO_MUTEX;
    if create {
        flags |= OpenFlags::SQLITE_OPEN_CREATE;
    }
    let db = Connection::open_with_flags(path, flags)?;
    db.busy_timeout(if access == Access::Shared { Duration::from_secs(5) } else { Duration::ZERO })?;

    // SQLite wipes and locks its memory, from before it sees the key; errors would go to the console otherwise
    db.execute_batch("PRAGMA cipher_log_level = NONE; PRAGMA cipher_memory_security = ON;")?;
    // a ready 256 bit key, so nothing is derived from a password
    let mut sql = Zeroizing::new(String::with_capacity(96));
    sql.push_str("PRAGMA key = \"x'");
    for byte in key.iter() {
        write!(sql, "{byte:02x}").expect("writing to a string");
    }
    sql.push_str("'\";");
    db.execute_batch(&sql)?;
    // the format of today, whatever a later SQLCipher writes by default
    db.execute_batch("PRAGMA cipher_compatibility = 4;")?;
    db.execute_batch("PRAGMA temp_store = MEMORY; PRAGMA trusted_schema = OFF; PRAGMA cell_size_check = ON;")?;
    if access == Access::Exclusive {
        db.execute_batch("PRAGMA locking_mode = EXCLUSIVE;")?;
    }
    // the first page: fails for a wrong key
    db.query_row("SELECT count(*) FROM sqlite_master", [], |row| row.get::<_, i64>(0))?;
    db.execute_batch(
        "PRAGMA journal_mode = DELETE; PRAGMA synchronous = FULL; PRAGMA secure_delete = ON; PRAGMA foreign_keys = ON;",
    )?;
    if access == Access::Exclusive {
        // takes the lock now, not at the first write
        db.execute_batch("BEGIN EXCLUSIVE; COMMIT;")?;
    }
    let mode: String = db.query_row("PRAGMA journal_mode", [], |row| row.get(0))?;
    let set = |name: &str| db.query_row(&format!("PRAGMA {name}"), [], |row| row.get::<_, i64>(0));
    if !mode.eq_ignore_ascii_case("delete") || set("synchronous")? != 2 || set("secure_delete")? != 1 || set("foreign_keys")? != 1 {
        return Err(Error::Unavailable);
    }
    Ok(db)
}
