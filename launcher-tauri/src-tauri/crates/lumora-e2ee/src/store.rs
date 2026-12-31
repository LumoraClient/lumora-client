use std::path::Path;

use openmls::prelude::{tls_codec::Serialize as _, *};
use openmls_basic_credential::SignatureKeyPair;
use openmls_rust_crypto::RustCrypto;
use openmls_sqlite_storage::{Codec, SqliteStorageProvider};
use openmls_traits::signatures::Signer;
use openmls_traits::storage::StorageProvider;
use rusqlite::{Connection, OptionalExtension};

use crate::db::{self, Access};
use crate::package::{credential, DAY, LIFETIME, MARGIN, MAX_KEY_PACKAGE, SUITE};
use crate::wire::{labeled, now_ms};
use crate::{history, device_id, Account, Challenge, DbKey, DeviceId, DeviceKind, Error, PcId, PublicKey, Result};

/// KeyPackages that can be made at once, and the most the server keeps for a device.
pub const MAX_PACKAGES: usize = 50;
const WEEK_MS: i64 = 7 * DAY as i64 * 1000;
/// Longer than the server hands out a package, which is 29 days.
const LATE_MS: i64 = LIFETIME as i64 * 1000;

const TABLES: &str = "
CREATE TABLE lumora_device (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    account BLOB NOT NULL,
    public_key BLOB NOT NULL
);
-- what OpenMLS does not know: when the private part of a package has to go; ref is its key in openmls_key_packages
CREATE TABLE lumora_packages (
    ref BLOB PRIMARY KEY,
    created INTEGER NOT NULL,
    expires INTEGER NOT NULL,
    last_resort BLOB,
    -- when all packages were expired at once: maybe only the clock is wrong
    late INTEGER
);";

/// What came after the first version.
pub(crate) const STEPS: [&str; 1] = [history::TABLES];

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DeviceInfo {
    pub id: DeviceId,
    pub public: PublicKey,
    pub account: Account,
}

/// The keys of one device (launcher or game) in its own database. Private keys never leave it.
///
/// Every operation is one transaction and reads what it needs again: after an error nothing half done remains, neither
/// on the disk nor here.
pub struct Store {
    pub(crate) db: Connection,
    pub(crate) crypto: RustCrypto,
    pub(crate) device: DeviceInfo,
}

impl Store {
    /// Makes the database with a new device key. Refuses if the file is already there.
    pub fn create(path: &Path, key: &DbKey, account: &Account) -> Result<Self> {
        db::create(path, key, STEPS.len() as i64 + 1, |db| {
            SqliteStorageProvider::<Json, _>::new(&mut *db).run_migrations().map_err(|_| Error::Io)?;
            let tx = db::begin(db)?;
            tx.execute_batch(TABLES)?;
            STEPS.iter().try_for_each(|step| tx.execute_batch(step))?;
            let signer = SignatureKeyPair::new(SUITE.signature_algorithm()).map_err(|_| Error::Unavailable)?;
            signer.store(&SqliteStorageProvider::<Json, _>::new(&*tx))?;
            tx.execute("INSERT INTO lumora_device (id, account, public_key) VALUES (1, ?1, ?2)", (account.as_slice(), signer.public()))?;
            Ok(tx.commit()?)
        })?;
        Self::open(path, key, account)
    }

    /// Opens it for this process alone, until it is dropped.
    pub fn open(path: &Path, key: &DbKey, account: &Account) -> Result<Self> {
        let db = db::open(path, key, Access::Exclusive, &STEPS)?;
        let (owner, public): (Vec<u8>, Vec<u8>) =
            db.query_row("SELECT account, public_key FROM lumora_device WHERE id = 1", [], |row| Ok((row.get(0)?, row.get(1)?)))?;
        if owner != account {
            return Err(Error::Invalid);
        }
        let public: PublicKey = public.try_into().map_err(|_| Error::Corrupt)?;
        let device = DeviceInfo { id: device_id(&public), public, account: *account };
        let store = Self { db, crypto: RustCrypto::default(), device };
        signer(&store.db, &store.device)?;
        Ok(store)
    }

    pub fn device(&self) -> &DeviceInfo {
        &self.device
    }

    /// Proof for `device.hello`.
    pub fn sign_hello(&self, challenge: &Challenge) -> Result<Vec<u8>> {
        self.sign("DeviceHello", &[self.device.account.as_slice(), &self.device.id, challenge].concat())
    }

    /// Proof that this device has its key, for `identity.create`, `identity.reset` and `device.register`.
    pub fn sign_register(&self, pc: &PcId, kind: DeviceKind, challenge: &Challenge) -> Result<Vec<u8>> {
        self.sign("DeviceRegister", &[self.device.account.as_slice(), pc, &[kind as u8], &self.device.public, challenge].concat())
    }

    fn sign(&self, label: &str, content: &[u8]) -> Result<Vec<u8>> {
        signer(&self.db, &self.device)?.sign(&labeled(label, content)).map_err(|_| Error::Unavailable)
    }

    /// Makes `n` new KeyPackages (1 to 50). Their private parts are on the disk before this returns.
    pub fn key_packages(&mut self, n: usize) -> Result<Vec<Vec<u8>>> {
        if !(1..=MAX_PACKAGES).contains(&n) {
            return Err(Error::Invalid);
        }
        let now = now_ms();
        let tx = db::begin(&mut self.db)?;
        let packages = (0..n).map(|_| package(&tx, &self.crypto, &self.device, now, false)).collect::<Result<_>>()?;
        tx.commit()?;
        Ok(packages)
    }

    /// The emergency package, handed out when there is no other. After a week it is a new one; the private part of the
    /// old one stays until it expires, because someone may have used it.
    pub fn last_resort(&mut self) -> Result<Vec<u8>> {
        let now = now_ms();
        let tx = db::begin(&mut self.db)?;
        let last: Option<(i64, Vec<u8>)> = tx
            .query_row(
                "SELECT created, last_resort FROM lumora_packages WHERE last_resort IS NOT NULL ORDER BY rowid DESC LIMIT 1",
                [],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .optional()?;
        // a time in the future: the clock was changed
        if let Some((created, bytes)) = last {
            if (created..created.saturating_add(WEEK_MS)).contains(&(now as i64)) {
                return Ok(bytes);
            }
        }
        let bytes = package(&tx, &self.crypto, &self.device, now, true)?;
        tx.commit()?;
        Ok(bytes)
    }

    /// KeyPackages whose private part is still here, without emergency packages.
    pub fn package_count(&self) -> Result<usize> {
        let count: i64 = self.db.query_row(
            "SELECT count(*) FROM lumora_packages WHERE last_resort IS NULL AND expires > ?1
             AND ref IN (SELECT key_package_ref FROM openmls_key_packages)",
            [now_ms() as i64],
            |row| row.get(0),
        )?;
        Ok(count as usize)
    }

    /// Deletes the private parts of everything that expired before `now` (milliseconds) and says how many there were.
    ///
    /// Are all of them expired at once, this device was away for long or its clock is far ahead. Then they stay for another
    /// 30 days of this clock: after that the server has none of them any more either.
    pub fn drop_expired(&mut self, now: u64) -> Result<usize> {
        let now = i64::try_from(now).map_err(|_| Error::Invalid)?;
        let tx = db::begin(&mut self.db)?;
        // the clock was put right
        tx.execute("UPDATE lumora_packages SET late = NULL WHERE expires > ?1 OR late > ?1", [now])?;
        tx.execute(
            "UPDATE lumora_packages SET late = ?1 WHERE late IS NULL AND (SELECT max(expires) FROM lumora_packages) <= ?1",
            [now],
        )?;
        let gone = "expires <= ?1 AND (late IS NULL OR late <= ?1 - ?2)";
        let refs: Vec<Vec<u8>> = tx
            .prepare(&format!("SELECT ref FROM lumora_packages WHERE {gone}"))?
            .query_map([now, LATE_MS], |row| row.get(0))?
            .collect::<rusqlite::Result<_>>()?;
        let storage = SqliteStorageProvider::<Json, _>::new(&*tx);
        for bytes in &refs {
            let package: KeyPackageRef = Json::from_slice(bytes).map_err(|_| Error::Corrupt)?;
            storage.delete_key_package(&package)?;
        }
        tx.execute(&format!("DELETE FROM lumora_packages WHERE {gone}"), [now, LATE_MS])?;
        tx.commit()?;
        Ok(refs.len())
    }
}

pub(crate) fn signer(db: &Connection, device: &DeviceInfo) -> Result<SignatureKeyPair> {
    SignatureKeyPair::read(&SqliteStorageProvider::<Json, _>::new(db), &device.public, SUITE.signature_algorithm())
        .filter(|signer| signer.public() == device.public)
        .ok_or(Error::Corrupt)
}

fn package(db: &Connection, crypto: &RustCrypto, device: &DeviceInfo, now: u64, last_resort: bool) -> Result<Vec<u8>> {
    let signer = signer(db, device)?;
    // whole days: everyone who gets the package can read this, and it must not say when the player was here
    let day = now / 1000 / DAY * DAY;
    let expires = day + LIFETIME;
    let mut builder = KeyPackage::builder()
        .key_package_lifetime(Lifetime::init(day.saturating_sub(MARGIN), expires))
        .leaf_node_capabilities(capabilities());
    if last_resort {
        builder = builder.mark_as_last_resort();
    }
    let owner = CredentialWithKey {
        credential: BasicCredential::new(credential(&device.account, &device.id)).into(),
        signature_key: signer.public().into(),
    };
    let provider = Provider { crypto, storage: SqliteStorageProvider::new(db) };
    let bundle = builder.build(SUITE, &provider, &signer, owner).map_err(|_| Error::Io)?;
    let bytes = bundle.key_package().tls_serialize_detached().map_err(|_| Error::Invalid)?;
    if bytes.len() > MAX_KEY_PACKAGE {
        return Err(Error::Invalid);
    }
    let package = bundle.key_package().hash_ref(crypto).map_err(|_| Error::Unavailable)?;
    db.execute(
        "INSERT INTO lumora_packages (ref, created, expires, last_resort) VALUES (?1, ?2, ?3, ?4)",
        (Json::to_vec(&package).map_err(|_| Error::Io)?, now as i64, (expires * 1000) as i64, last_resort.then_some(&bytes)),
    )?;
    Ok(bytes)
}

/// The roster of a group, from the range for private use.
pub(crate) const ROSTER: u16 = 0xf1a0;

/// Only what we use: anything else in a group is refused.
pub(crate) fn capabilities() -> Capabilities {
    Capabilities::new(
        Some(&[ProtocolVersion::Mls10]),
        Some(&[SUITE]),
        Some(&[ExtensionType::LastResort, ExtensionType::Unknown(ROSTER)]),
        None,
        Some(&[CredentialType::Basic]),
    )
}

/// The storage of OpenMLS inside our transaction.
pub(crate) struct Provider<'a> {
    pub crypto: &'a RustCrypto,
    pub storage: SqliteStorageProvider<Json, &'a Connection>,
}

impl<'a> OpenMlsProvider for Provider<'a> {
    type CryptoProvider = RustCrypto;
    type RandProvider = RustCrypto;
    type StorageProvider = SqliteStorageProvider<Json, &'a Connection>;

    fn storage(&self) -> &Self::StorageProvider {
        &self.storage
    }

    fn crypto(&self) -> &Self::CryptoProvider {
        self.crypto
    }

    fn rand(&self) -> &Self::RandProvider {
        self.crypto
    }
}

/// OpenMLS needs a format that describes itself.
#[derive(Default)]
pub(crate) struct Json;

impl Codec for Json {
    type Error = serde_json::Error;

    fn to_vec<T: serde::Serialize>(value: &T) -> std::result::Result<Vec<u8>, Self::Error> {
        serde_json::to_vec(value)
    }

    fn from_slice<T: serde::de::DeserializeOwned>(slice: &[u8]) -> std::result::Result<T, Self::Error> {
        serde_json::from_slice(slice)
    }
}
