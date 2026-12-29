//! What this PC does with its keys, one step per function: open the files, do it, close them. Nothing here knows the
//! network, and nothing stays in memory between two steps, so after an error the next one starts from the disk again.
//! These functions wait for the disk and compute for a while: not for the threads of the page or the connection.

use std::io;
use std::sync::OnceLock;

use lumora_e2ee::{
    approval_code, self_test, Challenge, Contact, Device, DeviceId, DeviceKind, DeviceList, Error, Identity, IdentityData, PcId, PublicKey,
    RecoveryKey, Result, Store, Trust, Verdict,
};
use zeroize::Zeroizing;

use super::files::{self, Folder, Goal, Keys, Plan, GAME_DB, LAUNCHER_DB, TRUST_DB};

fn failed(e: io::Error) -> Error {
    match e.kind() {
        io::ErrorKind::Unsupported => Error::Unavailable,
        io::ErrorKind::InvalidData => Error::Corrupt,
        _ => Error::Io,
    }
}

fn now() -> u64 {
    crate::game::stats::now_millis() as u64
}

/// Encryption works on this computer.
fn ready() -> Result<()> {
    static WORKS: OnceLock<bool> = OnceLock::new();
    if crate::secret::ENCRYPTS && *WORKS.get_or_init(self_test) {
        Ok(())
    } else {
        Err(Error::Unavailable)
    }
}

/// How this PC stands to the devices of the account.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Standing {
    /// The account has no identity yet.
    NoIdentity,
    /// The account has one, but this PC is none of its devices.
    NotHere,
    Active,
    /// The server says that this PC is removed; the signed list does not say so yet.
    Blocked,
    /// The owner removed this PC.
    Removed,
    /// Another identity than the one known here, and nothing on this PC made it.
    Changed { was_verified: bool },
    /// The server shows an older list than before, or a second one with the same number.
    Rollback,
    /// What the server sent is not signed or not readable.
    Invalid,
}

pub struct Look {
    pub standing: Standing,
    /// This PC has the private key of the identity.
    pub manages: bool,
    /// The signed list of the devices, only if it can be trusted.
    pub list: Option<DeviceList>,
    /// The id of this PC, when it is set up.
    pub pc: Option<PcId>,
    /// Prepared here, and the server has not confirmed it yet.
    pub plan: Option<Plan>,
    /// Confirmed, but a game still has the old files open.
    pub waits_for_game: bool,
}

fn parse(folder: &Folder, data: &IdentityData) -> Result<DeviceList> {
    let list = DeviceList::parse(&data.list)?;
    list.verify(&data.sig, &folder.account())?;
    Ok(list)
}

fn trust(folder: &Folder, keys: &Keys) -> Result<Trust> {
    Trust::open(&folder.file(TRUST_DB), &keys.trust, &folder.account())
}

fn keys(folder: &Folder) -> Result<Keys> {
    folder.keys().map_err(failed)?.ok_or(Error::NotTrusted)
}

fn identity(folder: &Folder) -> Result<Option<Identity>> {
    Ok(folder.identity().map_err(failed)?.map(|seed| Identity::from_seed(&seed)))
}

/// Launcher and game, opened: this also cleans up what a crash left in the databases.
fn stores(folder: &Folder, keys: &Keys) -> Result<[(Store, DeviceKind); 2]> {
    let open = |name, key| Store::open(&folder.file(name), key, &folder.account());
    Ok([(open(LAUNCHER_DB, &keys.launcher)?, DeviceKind::Launcher), (open(GAME_DB, &keys.game)?, DeviceKind::Game)])
}

/// The list has exactly the two devices that are prepared in `next/`, and the server lets them in.
fn holds_next(folder: &Folder, list: &DeviceList, blocked: &[DeviceId]) -> Result<bool> {
    let next = folder.next();
    let keys = keys(&next)?;
    let mine = stores(&next, &keys)?;
    let there = mine.iter().all(|(store, kind)| {
        let id = store.device().id;
        list.device(&id).is_some_and(|d| d.pc == keys.pc && d.kind == *kind) && !blocked.contains(&id)
    });
    Ok(there)
}

/// Compares what is here with the identity the server shows, and takes over what it has confirmed meanwhile. The only
/// place where that happens: after an answer that got lost or a crash it simply runs again.
/// `playing`: a game runs that may have the files open.
pub fn look(folder: &Folder, server: Option<&IdentityData>, playing: bool) -> Result<Look> {
    ready()?;
    let _lock = files::lock();
    folder.recover().map_err(failed)?;
    let mut look =
        Look { standing: Standing::NoIdentity, manages: false, list: None, pc: None, plan: folder.plan().map_err(failed)?, waits_for_game: false };
    let Some(data) = server else { return Ok(look) };
    let Ok(list) = parse(folder, data) else {
        look.standing = Standing::Invalid;
        return Ok(look);
    };
    if let Some(plan) = &look.plan {
        let same = plan.identity == hex::encode(list.identity);
        // unreadable: that must not stop what works on this PC
        let confirmed = same && holds_next(folder, &list, &data.blocked).unwrap_or_else(|e| {
            log::warn!("The prepared keys cannot be used: {e}");
            false
        });
        if confirmed {
            if folder.is_set_up() && (playing || in_use(folder)) {
                look.waits_for_game = true;
            } else if take_over(folder, data)? {
                look.plan = None;
            } else {
                look.standing = Standing::Rollback;
                return Ok(look);
            }
        } else if !same && plan.goal != Goal::Reset {
            // somebody else was first, or the code on the screen belongs to another identity: nothing of it counts
            folder.drop_next().map_err(failed)?;
            look.plan = None;
        }
    }
    look.standing = standing(folder, data, &list, &mut look.manages)?;
    if folder.is_set_up() {
        look.pc = folder.keys().ok().flatten().map(|k| k.pc);
    }
    let known = !matches!(look.standing, Standing::Changed { .. } | Standing::Rollback);
    look.list = known.then_some(list);
    Ok(look)
}

fn standing(folder: &Folder, data: &IdentityData, list: &DeviceList, manages: &mut bool) -> Result<Standing> {
    if !folder.is_set_up() {
        return Ok(Standing::NotHere);
    }
    let keys = keys(folder)?;
    let owns = identity(folder)?.is_some_and(|i| i.public() == list.identity);
    let mut trust = trust(folder, &keys)?;
    match trust.check(&folder.account(), data)? {
        Verdict::Rollback => return Ok(Standing::Rollback),
        // whoever has its private key made it or typed the recovery key
        Verdict::Changed { .. } if owns => trust.accept(&folder.account())?,
        Verdict::Changed { was_verified } => return Ok(Standing::Changed { was_verified }),
        _ => {}
    }
    if folder.is_removed() {
        return Ok(Standing::Removed);
    }
    let me = Store::open(&folder.file(LAUNCHER_DB), &keys.launcher, &folder.account())?.device().id;
    if list.device(&me).is_none_or(|d| d.pc != keys.pc) {
        // signed by the owner, so it is certain
        folder.removed().map_err(failed)?;
        return Ok(Standing::Removed);
    }
    *manages = owns;
    Ok(if data.blocked.contains(&me) { Standing::Blocked } else { Standing::Active })
}

/// A game that this launcher does not know of (it was started before a crash) still has its keys open.
fn in_use(folder: &Folder) -> bool {
    let Ok(Some(keys)) = folder.keys() else { return false };
    matches!(Store::open(&folder.file(GAME_DB), &keys.game, &folder.account()), Err(Error::Locked))
}

/// False: the list is older than what is known here.
fn take_over(folder: &Folder, data: &IdentityData) -> Result<bool> {
    let next = folder.next();
    let place = if next.file(TRUST_DB).is_file() { &next } else { folder };
    let mut trust = trust(place, &keys(&next)?)?;
    match trust.check(&folder.account(), data)? {
        Verdict::Rollback => return Ok(false),
        // made here, approved with a code over exactly this identity, or opened with its recovery key
        Verdict::Changed { .. } => trust.accept(&folder.account())?,
        _ => {}
    }
    drop(trust);
    folder.apply().map_err(failed)?;
    Ok(true)
}

/// A device with the proof that this PC has its key.
pub struct Proof {
    pub key: PublicKey,
    pub kind: DeviceKind,
    pub sig: Vec<u8>,
}

pub struct Signed {
    pub list: Vec<u8>,
    pub sig: Vec<u8>,
}

fn sign(identity: &Identity, list: &DeviceList) -> Result<Signed> {
    Ok(Signed { list: list.bytes(), sig: identity.sign_list(list)? })
}

/// New files in `next/`, complete on the disk before the server hears of them.
fn make_next(folder: &Folder, goal: Goal, name: &str, known: Option<&PublicKey>) -> Result<()> {
    let current = match folder.keys() {
        Ok(keys) => keys,
        Err(e) if e.kind() == io::ErrorKind::InvalidData => None,
        // maybe only the Keychain is locked: nothing may be given up for that
        Err(e) => return Err(failed(e)),
    };
    // who was compared stays known, unless that cannot be read any more
    let trusted = match current.as_ref().map(|k| trust(folder, k)) {
        Some(Ok(_)) => true,
        Some(Err(e @ (Error::Locked | Error::Newer | Error::Unavailable))) => return Err(e),
        _ => false,
    };
    let next = folder.fresh_next().map_err(failed)?;
    let keys = Keys::create(current.filter(|_| trusted).map(|k| k.trust));
    next.save_keys(&keys).map_err(failed)?;
    let account = folder.account();
    Store::create(&next.file(LAUNCHER_DB), &keys.launcher, &account)?;
    Store::create(&next.file(GAME_DB), &keys.game, &account)?;
    if !trusted {
        Trust::create(&next.file(TRUST_DB), &keys.trust, &account)?;
    }
    let public = match known {
        Some(key) => *key,
        None => {
            let new = Identity::create()?;
            next.save_identity(&new.seed()).map_err(failed)?;
            new.public()
        }
    };
    save_plan(folder, goal, name, &public)
}

/// With new randomness for the code: it is only made now, when the identity is certain.
fn save_plan(folder: &Folder, goal: Goal, name: &str, identity: &PublicKey) -> Result<()> {
    let nonce = hex::encode(lumora_e2ee::random::<32>()?);
    folder.save_plan(&Plan { goal, identity: hex::encode(identity), name: name.into(), nonce }).map_err(failed)
}

fn proofs(folder: &Folder, challenge: &Challenge) -> Result<(PcId, Vec<Proof>)> {
    let next = folder.next();
    let keys = keys(&next)?;
    let proof = |(store, kind): &(Store, DeviceKind)| {
        Ok(Proof { key: store.device().public, kind: *kind, sig: store.sign_register(&keys.pc, *kind, challenge)? })
    };
    let proofs = stores(&next, &keys)?.iter().map(proof).collect::<Result<_>>()?;
    Ok((keys.pc, proofs))
}

/// The first identity of the account, or (`old`: the present list) a new one. A first one that was sent before without
/// an answer is sent again as it is.
pub fn prepare_identity(folder: &Folder, old: Option<&DeviceList>, name: &str, challenge: &Challenge) -> Result<(Signed, Vec<Proof>)> {
    ready()?;
    let _lock = files::lock();
    folder.recover().map_err(failed)?;
    let goal = if old.is_some() { Goal::Reset } else { Goal::Create };
    let again = goal == Goal::Create && folder.plan().map_err(failed)?.is_some_and(|p| p.goal == goal && p.name == name);
    if !again || stores(&folder.next(), &keys(&folder.next())?).is_err() {
        make_next(folder, goal, name, None)?;
    }
    let identity = identity(&folder.next())?.ok_or(Error::Corrupt)?;
    let (pc, proofs) = proofs(folder, challenge)?;
    let since = now();
    let devices = proofs.iter().map(|p| Device::new(pc, p.kind, p.key, since)).collect();
    let generation = old.map_or(Some(1), |l| l.generation.checked_add(1)).ok_or(Error::Invalid)?;
    let list = DeviceList::first(folder.account(), generation, identity.public(), since, devices)?;
    Ok((sign(&identity, &list)?, proofs))
}

/// What a new PC tells the server, and the code it shows. All of the code comes from here: the server could otherwise
/// choose the values so that the codes of two sets of keys are the same.
pub struct Joining {
    pub pc: PcId,
    pub identity: PublicKey,
    pub nonce: [u8; 32],
    pub proofs: Vec<Proof>,
    pub code: String,
}

/// `data`: the identity to join, as the server shows it now.
pub fn prepare_join(folder: &Folder, data: &IdentityData, name: &str, challenge: &Challenge) -> Result<Joining> {
    ready()?;
    let _lock = files::lock();
    folder.recover().map_err(failed)?;
    let list = parse(folder, data)?;
    let same = |p: &Plan| p.goal == Goal::Join && p.identity == hex::encode(list.identity);
    let again = folder.plan().map_err(failed)?.is_some_and(|p| same(&p));
    if again && stores(&folder.next(), &keys(&folder.next())?).is_ok() {
        save_plan(folder, Goal::Join, name, &list.identity)?;
    } else {
        make_next(folder, Goal::Join, name, Some(&list.identity))?;
    }
    joining(folder, challenge)?.ok_or(Error::Corrupt)
}

/// The join that waits for its approval, e.g. after a new start of the launcher.
fn joining(folder: &Folder, challenge: &Challenge) -> Result<Option<Joining>> {
    let Some(plan) = folder.plan().map_err(failed)?.filter(|p| p.goal == Goal::Join) else { return Ok(None) };
    let (identity, nonce) = (bytes(&plan.identity)?, bytes(&plan.nonce)?);
    let (pc, proofs) = proofs(folder, challenge)?;
    let key = |kind| proofs.iter().find(|p| p.kind == kind).map(|p| p.key).ok_or(Error::Corrupt);
    let code = approval_code(&folder.account(), &identity, &pc, &key(DeviceKind::Launcher)?, &key(DeviceKind::Game)?, &nonce);
    Ok(Some(Joining { pc, identity, nonce, proofs, code }))
}

pub fn waiting_join(folder: &Folder, challenge: &Challenge) -> Result<Option<Joining>> {
    let _lock = files::lock();
    joining(folder, challenge)
}

fn bytes(hex: &str) -> Result<[u8; 32]> {
    let mut out = [0; 32];
    hex::decode_to_slice(hex, &mut out).map_err(|_| Error::Corrupt)?;
    Ok(out)
}

/// The player does not want it any more, or the server refused it.
pub fn drop_plan(folder: &Folder) -> Result<()> {
    let _lock = files::lock();
    folder.drop_next().map_err(failed)
}

/// Signs this PC in as a device of the account.
pub fn hello(folder: &Folder, challenge: &Challenge) -> Result<(DeviceId, Vec<u8>)> {
    let _lock = files::lock();
    let store = Store::open(&folder.file(LAUNCHER_DB), &keys(folder)?.launcher, &folder.account())?;
    Ok((store.device().id, store.sign_hello(challenge)?))
}

/// `n` new key packages and the emergency package. Their private parts are on the disk before the server gets them.
pub fn packages(folder: &Folder, n: usize) -> Result<(Vec<Vec<u8>>, Vec<u8>)> {
    let _lock = files::lock();
    let mut store = Store::open(&folder.file(LAUNCHER_DB), &keys(folder)?.launcher, &folder.account())?;
    store.drop_expired(now())?;
    let new = if n > 0 { store.key_packages(n)? } else { Vec::new() };
    Ok((new, store.last_resort()?))
}

/// A new PC that asks to be let in, as the server passes it on.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Pending {
    pub pc: PcId,
    pub name: String,
    pub identity: PublicKey,
    pub launcher: PublicKey,
    pub game: PublicKey,
    pub nonce: [u8; 32],
    pub expires: i64,
}

/// The code the new PC has to show if it wants to join exactly the identity of this PC with exactly these keys.
pub fn expected_code(folder: &Folder, p: &Pending) -> Result<String> {
    let _lock = files::lock();
    let own = identity(folder)?.ok_or(Error::NotTrusted)?.public();
    if own != p.identity {
        return Err(Error::NotTrusted);
    }
    Ok(approval_code(&folder.account(), &own, &p.pc, &p.launcher, &p.game, &p.nonce))
}

/// The next list: with the devices of `add`, without the PCs `gone` and without the devices the server has `blocked`.
pub fn next_list(folder: &Folder, add: Option<&Pending>, gone: &[PcId], blocked: &[DeviceId]) -> Result<Signed> {
    let _lock = files::lock();
    let identity = identity(folder)?.ok_or(Error::NotTrusted)?;
    let list = trust(folder, &keys(folder)?)?.list(&folder.account())?;
    if list.identity != identity.public() {
        return Err(Error::NotTrusted);
    }
    let time = now().max(list.time);
    let mut devices: Vec<Device> = list.devices.iter().filter(|d| !gone.contains(&d.pc) && !blocked.contains(&d.id)).cloned().collect();
    if let Some(p) = add {
        devices.push(Device::new(p.pc, DeviceKind::Launcher, p.launcher, time));
        devices.push(Device::new(p.pc, DeviceKind::Game, p.game, time));
    }
    sign(&identity, &list.next(time, devices)?)
}

/// Opens the backup of the identity and keeps it: in `next/` for a PC that is not a device yet, else for this PC.
/// `Invalid`: not the key of this backup.
pub fn restore(folder: &Folder, key: &RecoveryKey, backup: &[u8], data: &IdentityData) -> Result<()> {
    let _lock = files::lock();
    let list = parse(folder, data)?;
    let identity = key.open(&folder.account(), list.generation, &list.identity, backup)?;
    let joins = folder.plan().map_err(failed)?.is_some_and(|p| p.goal == Goal::Join && p.identity == hex::encode(list.identity));
    let place = if joins { folder.next() } else { folder.clone() };
    place.save_identity(&identity.seed()).map_err(failed)
}

/// With the identity from the recovery key this PC lets itself in; None: it does not have it. `data`: the present list.
pub fn admit_itself(folder: &Folder, data: &IdentityData) -> Result<Option<Signed>> {
    let _lock = files::lock();
    let next = folder.next();
    let list = parse(folder, data)?;
    let plan = folder.plan().map_err(failed)?;
    if plan.is_none_or(|p| p.goal != Goal::Join || p.identity != hex::encode(list.identity)) {
        return Ok(None);
    }
    let Some(identity) = identity(&next)? else { return Ok(None) };
    let keys = keys(&next)?;
    let mine = stores(&next, &keys)?;
    let time = now().max(list.time);
    let mut devices: Vec<Device> = list.devices.iter().filter(|d| !data.blocked.contains(&d.id)).cloned().collect();
    devices.extend(mine.iter().map(|(store, kind)| Device::new(keys.pc, *kind, store.device().public, time)));
    sign(&identity, &list.next(time, devices)?).map(Some)
}

/// The identity, encrypted with the recovery key, and the proof for the server.
pub fn seal(folder: &Folder, key: &RecoveryKey, challenge: &Challenge) -> Result<(Vec<u8>, Vec<u8>)> {
    let _lock = files::lock();
    let identity = identity(folder)?.ok_or(Error::NotTrusted)?;
    let list = trust(folder, &keys(folder)?)?.list(&folder.account())?;
    if list.identity != identity.public() {
        return Err(Error::NotTrusted);
    }
    let backup = key.seal(&folder.account(), list.generation, &identity)?;
    let sig = identity.sign_recovery(&folder.account(), list.generation, &backup, challenge);
    Ok((backup, sig))
}

/// This PC is given up by its own player.
pub fn leave(folder: &Folder) -> Result<()> {
    let _lock = files::lock();
    folder.removed().map_err(failed)
}

/// Another player as this PC knows him.
pub struct Known {
    pub contact: Option<Contact>,
    pub verdict: Option<Verdict>,
    /// None as long as the own identity is not accepted here.
    pub number: Option<String>,
}

/// Checks what the server says about another player and remembers it. Without `data` only what is known.
pub fn player(folder: &Folder, uuid: &[u8; 16], data: Option<&IdentityData>) -> Result<Known> {
    ready()?;
    let _lock = files::lock();
    let mut trust = trust(folder, &keys(folder)?)?;
    let verdict = data.map(|d| trust.check(uuid, d)).transpose()?;
    let contact = trust.state(uuid)?;
    let number = contact.is_some().then(|| trust.safety_number(uuid).ok()).flatten();
    Ok(Known { contact, verdict, number })
}

/// What the player decided about the number on the screen.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Decision {
    Compared,
    NotCompared,
    /// Goes on with the new identity without comparing.
    Accepted,
}

/// `NotTrusted`: the number is another one by now.
pub fn decide(folder: &Folder, uuid: &[u8; 16], number: &str, decision: Decision) -> Result<()> {
    let _lock = files::lock();
    let mut trust = trust(folder, &keys(folder)?)?;
    match decision {
        Decision::Compared => trust.set_verified(uuid, number),
        Decision::NotCompared => trust.clear_verified(uuid),
        Decision::Accepted if trust.safety_number(uuid)? == number => trust.accept(uuid),
        Decision::Accepted => Err(Error::NotTrusted),
    }
}

/// The text of a new recovery key in the groups in which it is shown.
pub fn groups(key: &RecoveryKey) -> Vec<Zeroizing<String>> {
    let text = key.text();
    text.as_bytes().chunks(5).map(|c| Zeroizing::new(String::from_utf8_lossy(c).into_owned())).collect()
}
