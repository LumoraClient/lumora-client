//! What this PC does with its keys, one step per function: open the files, do it, close them. Nothing here knows the
//! network, and nothing stays in memory between two steps, so after an error the next one starts from the disk again. Only
//! [`chat`] leaves its databases open, until any other step needs the files.
//! These functions wait for the disk and compute for a while: not for the threads of the page or the connection.

use std::collections::BTreeSet;
use std::io;
use std::sync::OnceLock;

use lumora_e2ee::{
    self_test, ApprovalRequest, Challenge, Contact, Device, DeviceId, DeviceKind, DeviceList, Error, Identity, IdentityData, PcId, PendingPc,
    PublicKey, RecoveryKey, Result, Store, Trust, Verdict,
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

/// Private parts of key packages that are kept at most: a friend, or the server, can use up packages as fast as they like.
const PACKAGES_KEPT: usize = 1000;

/// Encryption works on this computer.
fn ready() -> Result<()> {
    static WORKS: OnceLock<bool> = OnceLock::new();
    if crate::secret::encrypts() && *WORKS.get_or_init(self_test) {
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
    /// The server knows none, but this PC does: the account was deleted, or the server hides it.
    Missing,
    /// The files on this PC are damaged, or the key that seals them is gone.
    Unreadable,
    /// The account has one, but this PC is none of its devices.
    NotHere,
    Active,
    /// The server says that this PC is removed; the signed list does not say so. It takes no more than a sign-in to the
    /// account to do that, so it may have been somebody else.
    Blocked,
    /// The signed list does not have this PC any more: whoever did that has the identity.
    Removed,
    /// Another identity than the one known here, and nothing on this PC made it.
    Changed { was_verified: bool },
    /// The known identity again after another one that nobody accepted. The player decides, unless this PC has its key.
    Back,
    /// The server shows an older list than before, or a second one with the same number.
    Rollback,
    /// What the server sent is not signed or not readable.
    Invalid,
}

pub struct Look {
    pub standing: Standing,
    /// This PC has the private key of the identity it knows, also while the server shows another one.
    pub manages: bool,
    /// The signed list of the devices, only if it can be trusted.
    pub list: Option<DeviceList>,
    /// The id of this PC, when it is set up.
    pub pc: Option<PcId>,
    /// Prepared here, and the server has not confirmed it yet.
    pub plan: Option<Plan>,
    /// Confirmed, but a game still has the old files open.
    pub waits_for_game: bool,
    /// This PC has the private key of the identity the server shows,
    pub own_key: bool,
    /// or an old identity here is that one.
    pub old_key: bool,
    /// Old identities are kept here.
    pub old: bool,
    /// Let in with a code; the player has not said yet that he typed it on the other PC.
    pub joined: bool,
    /// Rollback: the server shows an identity that was replaced here, not only an older list.
    pub replaced: bool,
    /// Back: the other identity in between was the new one made on this PC.
    pub own_new: bool,
    /// Devices in the list that neither this PC nor its player let in.
    pub strangers: Vec<DeviceId>,
}

impl Look {
    pub fn new(standing: Standing, plan: Option<Plan>) -> Self {
        Self {
            standing,
            manages: false,
            list: None,
            pc: None,
            plan,
            waits_for_game: false,
            own_key: false,
            old_key: false,
            old: false,
            joined: false,
            replaced: false,
            own_new: false,
            strangers: Vec::new(),
        }
    }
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

/// What was prepared before can be sent once more.
fn usable(next: &Folder) -> bool {
    keys(next).and_then(|k| stores(next, &k)).is_ok()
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
    let mut look = Look::new(Standing::NoIdentity, folder.plan().map_err(failed)?);
    look.old = folder.has_old();
    let Some(data) = server else {
        if folder.is_set_up() {
            look.standing = Standing::Missing;
        }
        return Ok(look);
    };
    let Ok(list) = parse(folder, data) else {
        look.standing = Standing::Invalid;
        return Ok(look);
    };
    let mut outdated = false;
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
            } else if take_over(folder, data, plan.goal)? {
                look.plan = None;
            } else {
                outdated = true;
            }
        } else if !same && plan.goal == Goal::Join {
            // the code on the screen belongs to another identity. A new identity made here stays: its answer may have been
            // lost, and what the server shows may be wrong
            folder.drop_next().map_err(failed)?;
            look.plan = None;
        }
    }
    look.standing = match standing(folder, data, &list, &mut look) {
        Err(Error::Corrupt) => {
            // the trust may have been readable, but a part that is needed is not
            look.manages = false;
            Standing::Unreadable
        }
        r => r?,
    };
    if outdated {
        look.standing = Standing::Rollback;
    }
    if folder.is_set_up() {
        look.pc = own_pc(folder);
    }
    look.own_key = identity(folder).ok().flatten().is_some_and(|i| i.public() == list.identity);
    look.old = folder.has_old();
    look.old_key = !look.own_key && old_key(folder, &list.identity)?.is_some();
    if look.standing == Standing::Active {
        look.joined = folder.is_joined();
        look.strangers = strangers(folder, &list);
    }
    let known = !matches!(look.standing, Standing::Changed { .. } | Standing::Back | Standing::Rollback | Standing::Unreadable);
    look.list = known.then_some(list);
    Ok(look)
}

fn own_pc(folder: &Folder) -> Option<PcId> {
    folder.keys().ok().flatten().map(|k| k.pc)
}

/// What is there when this PC first sees an identity counts as known, everything else only if this PC let it in or the
/// player says so. By device: whoever has the identity can give his own ones the id of a known PC.
fn strangers(folder: &Folder, list: &DeviceList) -> Vec<DeviceId> {
    let (mut f, key) = (folder.familiar(), hex::encode(list.identity));
    let own = own_pc(folder);
    let before = f.seen.get(&key);
    let known = |d: &Device| {
        let id = hex::encode(d.id);
        f.expected.contains(&id) || before.map_or(!f.lost || own == Some(d.pc), |seen| seen.contains(&id))
    };
    let (known, new): (Vec<&Device>, Vec<&Device>) = list.devices.iter().partition(|d| known(d));
    // who left the list is a stranger when he comes back
    let known: BTreeSet<String> = known.iter().map(|d| hex::encode(d.id)).collect();
    let new = new.iter().map(|d| d.id).collect();
    if before != Some(&known) || !f.expected.is_disjoint(&known) {
        f.expected.retain(|id| !known.contains(id));
        f.seen.insert(key, known);
        f.lost = false;
        if let Err(e) = folder.save_familiar(&f) {
            log::warn!("The known devices cannot be saved: {}", e.kind());
        }
    }
    new
}

/// The next list will have these, and nobody has to ask about them.
fn expect<'a>(folder: &Folder, devices: impl Iterator<Item = &'a Device>) -> io::Result<()> {
    let mut f = folder.familiar();
    f.expected.extend(devices.map(|d| hex::encode(d.id)));
    folder.save_familiar(&f)
}

/// The player knows these devices, in hex.
pub fn recognize(folder: &Folder, devices: &[String]) -> Result<()> {
    let _lock = files::lock();
    let list = trust(folder, &keys(folder)?)?.list(&folder.account())?;
    let there = list.devices.iter().map(|d| hex::encode(d.id)).filter(|id| devices.contains(id));
    let mut f = folder.familiar();
    f.seen.entry(hex::encode(list.identity)).or_default().extend(there);
    folder.save_familiar(&f).map_err(failed)
}

fn old_key(folder: &Folder, public: &PublicKey) -> Result<Option<Identity>> {
    let all = folder.old_identities().map_err(failed)?;
    Ok(all.iter().map(|seed| Identity::from_seed(seed)).find(|i| i.public() == *public))
}

fn standing(folder: &Folder, data: &IdentityData, list: &DeviceList, look: &mut Look) -> Result<Standing> {
    if !folder.is_set_up() {
        return Ok(Standing::NotHere);
    }
    let keys = keys(folder)?;
    if [LAUNCHER_DB, GAME_DB, TRUST_DB].iter().any(|name| !folder.file(name).is_file()) {
        return Err(Error::Corrupt);
    }
    let own = folder.account();
    let mine = identity(folder)?;
    let mut trust = trust(folder, &keys)?;
    // an old key that was replaced does not count
    let knows = |trust: &Trust| mine.as_ref().is_some_and(|i| trust.own_list(i).is_ok());
    let mut verdict = trust.check(&own, data)?;
    let unsettled = !matches!(verdict, Verdict::First | Verdict::Same | Verdict::NewDevices);
    // whoever has the private key made this identity or typed its recovery key, whatever the server showed in between
    if unsettled && mine.as_ref().is_some_and(|i| i.public() == list.identity) {
        if let Some(contact) = trust.state(&own)?.filter(|c| c.unaccepted) {
            if contact.identity == list.identity {
                trust.accept(&own)?;
            } else if made_here(folder, &contact.identity) {
                // it has counted already: only the player gives it up
                look.own_new = true;
            } else if knows(&trust) {
                trust.keep(&own)?;
            }
            verdict = trust.check(&own, data)?;
        }
    }
    let removed = folder.is_removed();
    look.manages = !removed && knows(&trust);
    match verdict {
        Verdict::Rollback => {
            look.replaced = trust.state(&own)?.is_some_and(|c| c.identity != list.identity);
            return Ok(Standing::Rollback);
        }
        Verdict::Back => return Ok(Standing::Back),
        Verdict::Changed { was_verified } => return Ok(Standing::Changed { was_verified }),
        _ => {}
    }
    if removed {
        return Ok(Standing::Removed);
    }
    let me = Store::open(&folder.file(LAUNCHER_DB), &keys.launcher, &folder.account())?.device().id;
    if list.device(&me).is_none_or(|d| d.pc != keys.pc) {
        // signed, so it is certain; but the identity may be stolen, so the player says whether it was him
        folder.removed().map_err(failed)?;
        look.manages = false;
        return Ok(Standing::Removed);
    }
    Ok(if data.blocked.contains(&me) { Standing::Blocked } else { Standing::Active })
}

/// The new identity that was prepared on this PC and still waits in `next/`.
fn made_here(folder: &Folder, public: &PublicKey) -> bool {
    identity(&folder.next()).ok().flatten().is_some_and(|i| i.public() == *public)
}

/// A game that this launcher does not know of (it was started before a crash) still has its keys open.
fn in_use(folder: &Folder) -> bool {
    let Ok(Some(keys)) = folder.keys() else { return false };
    matches!(Store::open(&folder.file(GAME_DB), &keys.game, &folder.account()), Err(Error::Locked))
}

/// False: the list is older than what is known here.
fn take_over(folder: &Folder, data: &IdentityData, goal: Goal) -> Result<bool> {
    let next = folder.next();
    let place = if next.file(TRUST_DB).is_file() { &next } else { folder };
    let mut trust = trust(place, &keys(&next)?)?;
    match trust.check(&folder.account(), data)? {
        Verdict::Rollback => return Ok(false),
        // made here, approved with a code over exactly this identity, or opened with its recovery key
        Verdict::Changed { .. } => trust.accept(&folder.account())?,
        Verdict::Back => trust.keep(&folder.account())?,
        _ => {}
    }
    drop(trust);
    if folder.is_set_up() && readable(folder) == Err(Error::Corrupt) {
        folder.set_aside().map_err(failed)?;
    }
    let pc = keys(&next)?.pc;
    expect(folder, parse(folder, data)?.devices.iter().filter(|d| d.pc == pc)).map_err(failed)?;
    // without the private key it was a code: whether the owner typed it, only he knows
    folder.set_joined(goal == Goal::Join && identity(&next)?.is_none()).map_err(failed)?;
    folder.apply().map_err(failed)?;
    Ok(true)
}

fn readable(folder: &Folder) -> Result<()> {
    let keys = keys(folder)?;
    identity(folder)?;
    if folder.file(TRUST_DB).is_file() {
        trust(folder, &keys)?;
    }
    if folder.file(LAUNCHER_DB).is_file() && folder.file(GAME_DB).is_file() {
        stores(folder, &keys)?;
    }
    Ok(())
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
    folder.save_plan(&Plan { goal, identity: hex::encode(public), name: name.into() }).map_err(failed)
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
/// an answer is sent again as it is. `replace`: the player knows that this PC already has an identity.
pub fn prepare_identity(
    folder: &Folder,
    old: Option<&DeviceList>,
    name: &str,
    challenge: &Challenge,
    replace: bool,
) -> Result<(Signed, Vec<Proof>)> {
    ready()?;
    let _lock = files::lock();
    folder.recover().map_err(failed)?;
    if old.is_none() && folder.is_set_up() && !replace {
        return Err(Error::Invalid);
    }
    let goal = if old.is_some() { Goal::Reset } else { Goal::Create };
    let again = goal == Goal::Create && folder.plan().map_err(failed)?.is_some_and(|p| p.goal == goal && p.name == name);
    if !again || !usable(&folder.next()) {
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

/// What a new PC tells the server; `request` has the code it shows.
pub struct Joining {
    pub pc: PcId,
    pub proofs: Vec<Proof>,
    pub request: ApprovalRequest,
}

/// `data`: the identity to join, as the server shows it now.
pub fn prepare_join(folder: &Folder, data: &IdentityData, name: &str, challenge: &Challenge) -> Result<Joining> {
    ready()?;
    let _lock = files::lock();
    folder.recover().map_err(failed)?;
    let list = parse(folder, data)?;
    let same = |p: &Plan| p.goal == Goal::Join && p.identity == hex::encode(list.identity);
    let again = folder.plan().map_err(failed)?.is_some_and(|p| same(&p));
    if !again || !usable(&folder.next()) {
        make_next(folder, Goal::Join, name, Some(&list.identity))?;
    }
    let (pc, proofs) = proofs(folder, challenge)?;
    let key = |kind| proofs.iter().find(|p| p.kind == kind).map(|p| p.key).ok_or(Error::Corrupt);
    // the random part of the code is made in here, now that the identity is certain
    let request = ApprovalRequest::new(&folder.account(), &list.identity, &pc, &key(DeviceKind::Launcher)?, &key(DeviceKind::Game)?)?;
    Ok(Joining { pc, proofs, request })
}

/// The id of the PC that waits here for its approval.
pub fn waiting(folder: &Folder) -> Result<Option<PcId>> {
    let _lock = files::lock();
    if folder.plan().map_err(failed)?.is_none_or(|p| p.goal != Goal::Join) {
        return Ok(None);
    }
    Ok(folder.next().keys().ok().flatten().map(|k| k.pc))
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
    let n = n.min(PACKAGES_KEPT.saturating_sub(store.package_count()?));
    let new = if n > 0 { store.key_packages(n)? } else { Vec::new() };
    Ok((new, store.last_resort()?))
}

/// The identity and its newest list, on a PC that manages the devices. The own key decides which list that is, not what
/// the server shows: a wrong identity must not keep the owner from approving.
fn managed(folder: &Folder) -> Result<(Identity, DeviceList)> {
    let identity = identity(folder)?.ok_or(Error::NotTrusted)?;
    let list = trust(folder, &keys(folder)?)?.own_list(&identity)?;
    Ok((identity, list))
}

/// This PC, and the list the next one is made from.
pub fn present(folder: &Folder) -> Result<(PcId, DeviceList)> {
    let _lock = files::lock();
    Ok((keys(folder)?.pc, managed(folder)?.1))
}

/// Stays with the identity known here, which the server shows again.
pub fn keep(folder: &Folder, data: &IdentityData) -> Result<()> {
    let _lock = files::lock();
    let mut trust = trust(folder, &keys(folder)?)?;
    if trust.check(&folder.account(), data)? != Verdict::Back {
        return Err(Error::Invalid);
    }
    let refused = trust.state(&folder.account())?.map(|c| c.identity);
    trust.keep(&folder.account())?;
    if refused.is_some_and(|key| made_here(folder, &key)) {
        // its key stays as an old one
        folder.drop_next().map_err(failed)?;
    }
    Ok(())
}

/// Proves the identity while signing in: with all connections taken the server then makes room. None: it is not here.
pub fn login(folder: &Folder, challenge: &Challenge) -> Result<Option<Vec<u8>>> {
    let _lock = files::lock();
    Ok(identity(folder)?.map(|i| i.sign_login(&folder.account(), challenge)))
}

/// Signs the next list with the PC that waits, if `typed` is the code it shows. None: it is not, or too many were wrong.
/// The `blocked` devices are gone for good then.
pub fn approve(folder: &Folder, waiting: &mut PendingPc, typed: &str, blocked: &[DeviceId]) -> Result<Option<Signed>> {
    let _lock = files::lock();
    let (identity, list) = managed(folder)?;
    let own = Store::open(&folder.file(LAUNCHER_DB), &keys(folder)?.launcher, &folder.account())?.device().id;
    match waiting.approve(typed, &identity, &list, &own, blocked, now().max(list.time)) {
        Ok((next, sig)) => {
            // without this the player is only asked needlessly
            if let Err(e) = expect(folder, next.devices.iter().filter(|d| list.device(&d.id).is_none())) {
                log::warn!("The approved PC cannot be remembered: {}", e.kind());
            }
            Ok(Some(Signed { list: next.bytes(), sig }))
        }
        Err(Error::NotTrusted) => Ok(None),
        Err(e) => Err(e),
    }
}

/// The next list, without the PC `gone`.
pub fn shorter_list(folder: &Folder, gone: &PcId) -> Result<Signed> {
    let _lock = files::lock();
    let (identity, list) = managed(folder)?;
    let devices = list.devices.iter().filter(|d| d.pc != *gone).cloned().collect();
    sign(&identity, &list.next(now().max(list.time), devices)?)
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

/// The list this PC would let itself into, and its own id until now.
pub fn shown(folder: &Folder, data: &IdentityData) -> Result<(Option<PcId>, DeviceList)> {
    let _lock = files::lock();
    Ok((own_pc(folder), parse(folder, data)?))
}

/// Going on with an older list than the one known here would bring back who was removed. An identity that was replaced
/// counts again: the player typed its recovery key or chose to go back to it.
fn check_newest(folder: &Folder, identity: &Identity, data: &IdentityData) -> Result<()> {
    let mut trust = match keys(folder).and_then(|k| trust(folder, &k)) {
        Ok(trust) => trust,
        // nothing is known here, or it cannot be read
        Err(Error::NotTrusted | Error::Corrupt) => return Ok(()),
        Err(e) => return Err(e),
    };
    if trust.check(&folder.account(), data)? != Verdict::Rollback {
        return Ok(());
    }
    trust.restore(identity, data).map_err(|e| if e == Error::NotTrusted { Error::Invalid } else { e })
}

/// Goes back to an old identity that is kept here, for a PC that waits to join it. The player wants that.
pub fn use_old(folder: &Folder, data: &IdentityData) -> Result<()> {
    let _lock = files::lock();
    let list = parse(folder, data)?;
    if folder.plan().map_err(failed)?.is_none_or(|p| p.goal != Goal::Join || p.identity != hex::encode(list.identity)) {
        return Err(Error::NotTrusted);
    }
    let old = old_key(folder, &list.identity)?.ok_or(Error::NotTrusted)?;
    folder.next().save_identity(&old.seed()).map_err(failed)
}

/// The player does not want to go back any more.
pub fn forget_old(folder: &Folder) -> Result<()> {
    let _lock = files::lock();
    folder.forget_old().map_err(failed)
}

pub fn forget_unreadable(folder: &Folder) -> Result<()> {
    let _lock = files::lock();
    folder.forget_unreadable().map_err(failed)
}

/// The player typed the code on the other PC himself.
pub fn confirm_joined(folder: &Folder) -> Result<()> {
    let _lock = files::lock();
    folder.set_joined(false).map_err(failed)
}

/// The player did not type the code: somebody else signed this PC into a list, maybe under another identity. It stops
/// being a device, but every private key stays, since the one from before may be the right one.
pub fn not_joined(folder: &Folder) -> Result<()> {
    let _lock = files::lock();
    folder.removed().map_err(failed)?;
    folder.set_joined(false).map_err(failed)
}

/// The key of the new identity that was asked for on this PC, unless the server has shown it already: then it was not
/// withdrawn, whatever the server says now.
pub fn planned_reset(folder: &Folder) -> Result<Option<String>> {
    let _lock = files::lock();
    let Some(plan) = folder.plan().map_err(failed)?.filter(|p| p.goal == Goal::Reset) else { return Ok(None) };
    let open = keys(folder).and_then(|k| trust(folder, &k)).and_then(|t| t.state(&folder.account())).ok().flatten();
    let counted = open.is_some_and(|c| c.unaccepted && hex::encode(c.identity) == plan.identity);
    Ok(Some(plan.identity).filter(|_| !counted))
}

/// With the identity (from the recovery key, or still here although the PC is blocked or removed) this PC lets itself in;
/// None: it does not have it. `data`: the present list; its `blocked` devices are gone for good then. `Invalid`: a newer
/// one is known here.
pub fn admit_itself(folder: &Folder, data: &IdentityData) -> Result<Option<Signed>> {
    let _lock = files::lock();
    let next = folder.next();
    let list = parse(folder, data)?;
    let plan = folder.plan().map_err(failed)?;
    if plan.is_none_or(|p| p.goal != Goal::Join || p.identity != hex::encode(list.identity)) {
        return Ok(None);
    }
    let own = |i: &Identity| i.public() == list.identity;
    let Some(identity) = identity(&next)?.filter(own).map_or_else(|| identity(folder), |i| Ok(Some(i)))?.filter(own) else { return Ok(None) };
    check_newest(folder, &identity, data)?;
    // the present files may be given up before these are taken over
    next.save_identity(&identity.seed()).map_err(failed)?;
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
    let (identity, list) = managed(folder)?;
    let backup = key.seal(&folder.account(), list.generation, &identity)?;
    let sig = identity.sign_recovery(&folder.account(), list.generation, &backup, challenge);
    Ok((backup, sig))
}

/// Proves the identity to refuse a new one, also from a PC that is blocked.
pub fn refuse_reset(folder: &Folder, challenge: &Challenge) -> Result<Vec<u8>> {
    let _lock = files::lock();
    let identity = identity(folder)?.ok_or(Error::NotTrusted)?;
    Ok(identity.sign_reset_cancel(&folder.account(), challenge))
}

/// This PC is given up by its own player.
pub fn leave(folder: &Folder) -> Result<()> {
    let _lock = files::lock();
    folder.leave().map_err(failed)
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

/// The databases of the chats of one account.
pub struct Open {
    folder: Folder,
    store: Store,
    trust: Trust,
}

/// One step of the chats.
pub fn chat<T>(folder: &Folder, work: impl FnOnce(&mut Store, &Trust) -> Result<T>) -> Result<T> {
    ready()?;
    let mut kept = files::lock_open();
    let mut open = match kept.take().filter(|open| open.folder == *folder) {
        Some(open) => open,
        None => {
            let keys = keys(folder)?;
            let store = Store::open(&folder.file(LAUNCHER_DB), &keys.launcher, &folder.account())?;
            Open { folder: folder.clone(), store, trust: trust(folder, &keys)? }
        }
    };
    let done = work(&mut open.store, &open.trust);
    // refusing something says nothing about the database; after anything else it is opened anew
    if matches!(done, Ok(_) | Err(Error::Invalid)) {
        *kept = Some(open);
    }
    done
}

/// There are no more steps for now.
pub fn close_chat() {
    drop(files::lock());
}

/// What the player decided about the number on the screen.
#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Decision {
    Compared,
    NotCompared,
    /// Goes on with the new identity without comparing.
    Accepted,
    /// Stays with the identity known before; the new one never counts.
    Kept,
}

/// `NotTrusted`: the number is another one by now.
pub fn decide(folder: &Folder, uuid: &[u8; 16], number: &str, decision: Decision) -> Result<()> {
    let _lock = files::lock();
    let mut trust = trust(folder, &keys(folder)?)?;
    match decision {
        Decision::Compared => trust.set_verified(uuid, number),
        Decision::NotCompared => trust.clear_verified(uuid),
        // only the one on the screen
        _ if trust.safety_number(uuid)? != number => Err(Error::NotTrusted),
        Decision::Accepted => trust.accept(uuid),
        Decision::Kept => trust.keep(uuid),
    }
}

/// The text of a new recovery key in the groups in which it is shown.
pub fn groups(key: &RecoveryKey) -> Vec<Zeroizing<String>> {
    let text = key.text();
    text.as_bytes().chunks(5).map(|c| Zeroizing::new(String::from_utf8_lossy(c).into_owned())).collect()
}

/// Two PCs and what the server would show them, without any network.
#[cfg(all(test, feature = "cipher"))]
mod tests {
    use std::path::Path;

    use super::*;
    use crate::e2ee::files::for_game;

    const ALEX: &str = "069a79f444e94726a5befca90e38aaf5";
    const CHALLENGE: Challenge = [7; 32];

    fn pc(d: &Path) -> Folder {
        Folder::of(d, ALEX).unwrap()
    }

    fn shown(s: &Signed) -> IdentityData {
        IdentityData { list: s.list.clone(), sig: s.sig.clone(), blocked: Vec::new() }
    }

    fn standing_of(f: &Folder, data: &IdentityData) -> (Standing, bool) {
        let look = look(f, Some(data), false).unwrap();
        (look.standing, look.manages)
    }

    /// The first PC of the account.
    fn first(f: &Folder) -> IdentityData {
        let (list, proofs) = prepare_identity(f, None, "PC 1", &CHALLENGE, false).unwrap();
        assert_eq!(proofs.len(), 2);
        let data = shown(&list);
        assert_eq!(standing_of(f, &data), (Standing::Active, true));
        data
    }

    fn waiting_pc(j: &Joining) -> PendingPc {
        let key = |kind| j.proofs.iter().find(|p| p.kind == kind).unwrap().key;
        PendingPc::new(&j.pc, &key(DeviceKind::Launcher), &key(DeviceKind::Game), j.request.nonce())
    }

    #[test]
    fn a_lost_answer_is_made_good() {
        if !crate::secret::encrypts() {
            return;
        }
        let d = tempfile::tempdir().unwrap();
        let f = pc(d.path());
        assert_eq!(look(&f, None, false).unwrap().standing, Standing::NoIdentity);
        let (list, _) = prepare_identity(&f, None, "PC 1", &CHALLENGE, false).unwrap();
        assert!(!f.is_set_up() && for_game(d.path(), ALEX, true).is_none(), "nothing counts before the server has it");
        // the server never got it: the same keys are sent once more
        let (again, _) = prepare_identity(&f, None, "PC 1", &CHALLENGE, false).unwrap();
        let (a, b) = (DeviceList::parse(&list.list).unwrap(), DeviceList::parse(&again.list).unwrap());
        assert_eq!((a.identity, a.devices.len()), (b.identity, 2));
        assert_eq!(standing_of(&f, &shown(&again)), (Standing::Active, true));
        assert!(f.plan().unwrap().is_none() && for_game(d.path(), ALEX, true).is_some());
        let (id, sig) = hello(&f, &CHALLENGE).unwrap();
        assert!(b.device(&id).is_some_and(|x| x.kind == DeviceKind::Launcher) && !sig.is_empty());
        let (new, last) = packages(&f, 3).unwrap();
        assert!(new.len() == 3 && !last.is_empty());
    }

    #[test]
    fn a_second_pc_joins_with_its_code_only() {
        if !crate::secret::encrypts() {
            return;
        }
        let (d1, d2) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let (one, two) = (pc(d1.path()), pc(d2.path()));
        let data = first(&one);
        assert_eq!(standing_of(&two, &data), (Standing::NotHere, false));
        let j = prepare_join(&two, &data, "PC 2", &CHALLENGE).unwrap();
        assert_eq!((waiting(&two).unwrap(), waiting(&one).unwrap()), (Some(j.pc), None));
        let mut asks = waiting_pc(&j);
        assert!(approve(&one, &mut asks, "0000-0000-0000-0000", &[]).unwrap().is_none());
        assert_eq!(asks.attempts_left(), 4);
        assert!(matches!(approve(&two, &mut asks, &j.request.code(), &[]), Err(Error::NotTrusted) | Ok(None)), "it cannot approve itself");
        let list = approve(&one, &mut asks, &j.request.code(), &[]).unwrap().unwrap();
        let data = shown(&list);
        assert_eq!(standing_of(&two, &data), (Standing::Active, false));
        assert!(look(&two, Some(&data), false).unwrap().joined, "the server could have signed that itself: the player is asked");
        confirm_joined(&two).unwrap();
        assert!(!look(&two, Some(&data), false).unwrap().joined);
        assert_eq!(standing_of(&one, &data), (Standing::Active, true));
        assert!(shorter_list(&two, &j.pc).is_err(), "without the identity it signs nothing");
        // the first one removes it again
        let shorter = shown(&shorter_list(&one, &j.pc).unwrap());
        assert_eq!(standing_of(&two, &shorter), (Standing::Removed, false));
        assert!(for_game(d2.path(), ALEX, true).is_none(), "no keys for a removed PC");
        assert_eq!(standing_of(&one, &shorter), (Standing::Active, true));
        assert_eq!(standing_of(&one, &data).0, Standing::Rollback);
    }

    /// A server that hides the identity must not get the player to overwrite it.
    #[test]
    fn a_hidden_identity_is_not_a_missing_one() {
        if !crate::secret::encrypts() {
            return;
        }
        let d = tempfile::tempdir().unwrap();
        let f = pc(d.path());
        let data = first(&f);
        assert_eq!(look(&f, None, false).unwrap().standing, Standing::Missing);
        assert!(matches!(prepare_identity(&f, None, "PC 1", &CHALLENGE, false), Err(Error::Invalid)));
        assert_eq!(standing_of(&f, &data), (Standing::Active, true));

        // the player says that he deleted his account; the server shows the old one again after that
        let new = shown(&prepare_identity(&f, None, "PC 1", &CHALLENGE, true).unwrap().0);
        assert_eq!(standing_of(&f, &new), (Standing::Active, true));
        let seen = look(&f, Some(&data), false).unwrap();
        assert!(seen.standing == Standing::Rollback && seen.old_key && !seen.own_key, "nothing goes back by itself");
        assert_eq!(standing_of(&f, &new), (Standing::Active, true));
        let j = prepare_join(&f, &data, "PC 1", &CHALLENGE).unwrap();
        assert!(admit_itself(&f, &data).unwrap().is_none(), "nor without his decision");
        use_old(&f, &data).unwrap();
        let back = shown(&admit_itself(&f, &data).unwrap().unwrap());
        assert_eq!(standing_of(&f, &back), (Standing::Active, true));
        assert_eq!(own_pc(&f), Some(j.pc));
        forget_old(&f).unwrap();
        assert!(!look(&f, Some(&new), false).unwrap().old_key);
    }

    #[test]
    fn a_first_identity_survives_another_one_from_the_server() {
        if !crate::secret::encrypts() {
            return;
        }
        let (d1, d2) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let (one, wrong) = (pc(d1.path()), pc(d2.path()));
        // sent, but the answer got lost
        let data = shown(&prepare_identity(&one, None, "PC 1", &CHALLENGE, false).unwrap().0);
        let other = shown(&prepare_identity(&wrong, None, "X", &CHALLENGE, false).unwrap().0);
        assert_eq!(standing_of(&one, &other), (Standing::NotHere, false));
        assert_eq!(standing_of(&one, &data), (Standing::Active, true));
    }

    #[test]
    fn a_new_identity_that_was_withdrawn_does_not_come_back() {
        if !crate::secret::encrypts() {
            return;
        }
        let d = tempfile::tempdir().unwrap();
        let f = pc(d.path());
        let data = first(&f);
        let old = DeviceList::parse(&data.list).unwrap();
        let new = shown(&prepare_identity(&f, Some(&old), "PC 1", &CHALLENGE, true).unwrap().0);
        let key = hex::encode(DeviceList::parse(&new.list).unwrap().identity);
        assert_eq!(planned_reset(&f).unwrap(), Some(key));
        drop_plan(&f).unwrap();
        assert_eq!(planned_reset(&f).unwrap(), None);
        assert_eq!(standing_of(&f, &new), (Standing::Changed { was_verified: false }, true));
        assert!(look(&f, Some(&new), false).unwrap().old_key, "its key is only kept");
        assert_eq!(standing_of(&f, &data), (Standing::Active, true));
    }

    /// The server calls every PC blocked, and one of them lets itself in again.
    #[test]
    fn a_removed_pc_keeps_its_identity_until_the_player_decides() {
        if !crate::secret::encrypts() {
            return;
        }
        let (d1, d2) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let (one, two) = (pc(d1.path()), pc(d2.path()));
        let data = first(&one);
        let key = RecoveryKey::create().unwrap();
        let (backup, _) = seal(&one, &key, &CHALLENGE).unwrap();
        prepare_join(&two, &data, "PC 2", &CHALLENGE).unwrap();
        restore(&two, &key, &backup, &data).unwrap();
        let both = shown(&admit_itself(&two, &data).unwrap().unwrap());
        for f in [&one, &two] {
            assert_eq!(standing_of(f, &both), (Standing::Active, true));
        }
        let all: Vec<_> = DeviceList::parse(&both.list).unwrap().devices.iter().map(|x| x.id).collect();
        let blocked = IdentityData { blocked: all, ..both.clone() };
        assert_eq!(standing_of(&one, &blocked), (Standing::Blocked, true));
        prepare_join(&one, &blocked, "PC 1", &CHALLENGE).unwrap();
        let alone = shown(&admit_itself(&one, &blocked).unwrap().unwrap());
        assert_eq!(DeviceList::parse(&alone.list).unwrap().devices.len(), 2);

        let gone = look(&two, Some(&alone), false).unwrap();
        assert!(gone.standing == Standing::Removed && gone.own_key && !gone.manages);
        assert!(for_game(d2.path(), ALEX, true).is_none());
        // "that was not me": but never with the list from before
        prepare_join(&two, &both, "PC 2", &CHALLENGE).unwrap();
        assert!(matches!(admit_itself(&two, &both), Err(Error::Invalid)));
        prepare_join(&two, &alone, "PC 2", &CHALLENGE).unwrap();
        let back = shown(&admit_itself(&two, &alone).unwrap().unwrap());
        assert_eq!(standing_of(&two, &back), (Standing::Active, true));
        // "that was me"
        leave(&two).unwrap();
        assert!(!look(&two, Some(&back), false).unwrap().own_key);
    }

    #[test]
    fn unreadable_keys_are_no_dead_end() {
        if !crate::secret::encrypts() {
            return;
        }
        for broken in ["keys.bin", "identity.bin", LAUNCHER_DB, TRUST_DB] {
            let (d1, d2) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
            let (one, two) = (pc(d1.path()), pc(d2.path()));
            let data = first(&one);
            let key = RecoveryKey::create().unwrap();
            let (backup, _) = seal(&one, &key, &CHALLENGE).unwrap();
            prepare_join(&two, &data, "PC 2", &CHALLENGE).unwrap();
            restore(&two, &key, &backup, &data).unwrap();
            let data = shown(&admit_itself(&two, &data).unwrap().unwrap());
            assert_eq!(standing_of(&two, &data), (Standing::Active, true));

            std::fs::write(two.file(broken), vec![7u8; 8192]).unwrap();
            assert_eq!(standing_of(&two, &data), (Standing::Unreadable, false), "{broken}");
            prepare_join(&two, &data, "PC 2", &CHALLENGE).unwrap();
            restore(&two, &key, &backup, &data).unwrap();
            let data = shown(&admit_itself(&two, &data).unwrap().unwrap());
            assert_eq!(standing_of(&two, &data), (Standing::Active, true), "{broken}");
            assert!(two.file("unreadable").is_dir(), "{broken}");
        }
    }

    #[test]
    fn an_identity_that_can_be_read_is_enough_for_the_way_back() {
        if !crate::secret::encrypts() {
            return;
        }
        for broken in ["keys.bin", LAUNCHER_DB, GAME_DB, TRUST_DB] {
            let d = tempfile::tempdir().unwrap();
            let f = pc(d.path());
            let data = first(&f);
            if broken == GAME_DB {
                std::fs::remove_file(f.file(broken)).unwrap();
            } else {
                std::fs::write(f.file(broken), vec![7u8; 8192]).unwrap();
            }
            let seen = look(&f, Some(&data), false).unwrap();
            assert!(seen.standing == Standing::Unreadable && seen.own_key && !seen.manages, "{broken}");
            prepare_join(&f, &data, "PC 1", &CHALLENGE).unwrap();
            let back = shown(&admit_itself(&f, &data).unwrap().unwrap());
            assert_eq!(standing_of(&f, &back), (Standing::Active, true), "{broken}");
            assert!(look(&f, Some(&back), false).unwrap().strangers.is_empty(), "{broken}");
        }
    }

    /// Another identity whose owner lets `f` in with its code, and then leaves the list himself.
    fn trap(f: &Folder, other: &Folder, old: &IdentityData) -> IdentityData {
        let old = DeviceList::parse(&old.list).unwrap();
        let wrong = shown(&prepare_identity(other, Some(&old), "X", &CHALLENGE, false).unwrap().0);
        assert_eq!(standing_of(other, &wrong), (Standing::Active, true));
        assert_eq!(standing_of(f, &wrong).0, Standing::Changed { was_verified: false });
        let j = prepare_join(f, &wrong, "PC 1", &CHALLENGE).unwrap();
        let both = shown(&approve(other, &mut waiting_pc(&j), &j.request.code(), &[]).unwrap().unwrap());
        assert_eq!(standing_of(other, &both).0, Standing::Active);
        let gone = own_pc(other).unwrap();
        shown(&shorter_list(other, &gone).unwrap())
    }

    /// The answer that notices the attack must not destroy the key of the right identity.
    #[test]
    fn no_to_the_code_keeps_the_identity_and_the_way_back_to_it() {
        if !crate::secret::encrypts() {
            return;
        }
        for typed in [false, true] {
            let d: Vec<_> = (0..3).map(|_| tempfile::tempdir().unwrap()).collect();
            let (f, two, other) = (pc(d[0].path()), pc(d[1].path()), pc(d[2].path()));
            let before = first(&f);
            let j = prepare_join(&two, &before, "PC 2", &CHALLENGE).unwrap();
            let data = shown(&approve(&f, &mut waiting_pc(&j), &j.request.code(), &[]).unwrap().unwrap());
            assert_eq!(standing_of(&f, &data), (Standing::Active, true));
            let seed = f.identity().unwrap().unwrap();

            let wrong = trap(&f, &other, &data);
            let seen = look(&f, Some(&wrong), false).unwrap();
            assert!(seen.standing == Standing::Active && seen.joined && !seen.manages && !seen.own_key);
            if typed {
                confirm_joined(&f).unwrap();
            } else {
                not_joined(&f).unwrap();
                let seen = look(&f, Some(&wrong), false).unwrap();
                assert!(seen.standing == Standing::Removed && !seen.joined);
                assert!(for_game(d[0].path(), ALEX, true).is_none(), "no keys for the game");
            }
            assert!(f.identity().unwrap().unwrap() == seed);

            // the server shows the right one again
            let seen = look(&f, Some(&data), false).unwrap();
            assert!(seen.standing == Standing::Rollback && seen.own_key && seen.replaced && !seen.manages);
            prepare_join(&f, &before, "PC 1", &CHALLENGE).unwrap();
            assert!(matches!(admit_itself(&f, &before), Err(Error::Invalid)), "an older list stays refused");
            assert_eq!(standing_of(&f, &data).0, Standing::Rollback);
            prepare_join(&f, &data, "PC 1", &CHALLENGE).unwrap();
            let back = shown(&admit_itself(&f, &data).unwrap().unwrap());
            assert_eq!(standing_of(&f, &back), (Standing::Active, true));
            assert!(for_game(d[0].path(), ALEX, true).is_some());
            assert_eq!(standing_of(&f, &wrong).0, Standing::Rollback, "the wrong one never comes back");
            let old = look(&f, Some(&data), false).unwrap();
            assert!(old.standing == Standing::Rollback && !old.replaced, "a real rollback is none that can be chosen");
        }
    }

    #[test]
    fn the_recovery_key_ends_a_rollback_of_a_replaced_identity() {
        if !crate::secret::encrypts() {
            return;
        }
        let d: Vec<_> = (0..3).map(|_| tempfile::tempdir().unwrap()).collect();
        let (one, two, other) = (pc(d[0].path()), pc(d[1].path()), pc(d[2].path()));
        let before = first(&one);
        let key = RecoveryKey::create().unwrap();
        let (backup, _) = seal(&one, &key, &CHALLENGE).unwrap();
        let j = prepare_join(&two, &before, "PC 2", &CHALLENGE).unwrap();
        let data = shown(&approve(&one, &mut waiting_pc(&j), &j.request.code(), &[]).unwrap().unwrap());
        assert_eq!(standing_of(&two, &data), (Standing::Active, false));
        assert_eq!(standing_of(&two, &trap(&two, &other, &data)).0, Standing::Active);
        // this PC never had the private key
        let seen = look(&two, Some(&data), false).unwrap();
        assert!(seen.standing == Standing::Rollback && seen.replaced && !seen.own_key && !seen.old_key);
        prepare_join(&two, &before, "PC 2", &CHALLENGE).unwrap();
        assert!(admit_itself(&two, &before).unwrap().is_none(), "nothing without the key");
        restore(&two, &key, &backup, &before).unwrap();
        assert!(matches!(admit_itself(&two, &before), Err(Error::Invalid)), "an older list stays refused");
        prepare_join(&two, &data, "PC 2", &CHALLENGE).unwrap();
        restore(&two, &key, &backup, &data).unwrap();
        let back = shown(&admit_itself(&two, &data).unwrap().unwrap());
        assert_eq!(standing_of(&two, &back), (Standing::Active, true));
    }

    /// The database of the server came from an older backup.
    #[test]
    fn a_new_identity_ends_a_rollback_for_everybody() {
        if !crate::secret::encrypts() {
            return;
        }
        let (d1, d2) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let (one, two) = (pc(d1.path()), pc(d2.path()));
        let before = first(&one);
        let j = prepare_join(&two, &before, "PC 2", &CHALLENGE).unwrap();
        let data = shown(&approve(&one, &mut waiting_pc(&j), &j.request.code(), &[]).unwrap().unwrap());
        for f in [&one, &two] {
            assert_eq!(standing_of(f, &data).0, Standing::Active);
            assert_eq!(standing_of(f, &before).0, Standing::Rollback);
        }
        let old = DeviceList::parse(&before.list).unwrap();
        let new = shown(&prepare_identity(&one, Some(&old), "PC 1", &CHALLENGE, true).unwrap().0);
        assert_eq!(standing_of(&one, &before).0, Standing::Rollback, "it may have to wait");
        assert_eq!(standing_of(&one, &new), (Standing::Active, true));
        assert_eq!(standing_of(&two, &new).0, Standing::Changed { was_verified: false });
        let j = prepare_join(&two, &new, "PC 2", &CHALLENGE).unwrap();
        let new = shown(&approve(&one, &mut waiting_pc(&j), &j.request.code(), &[]).unwrap().unwrap());
        assert_eq!(standing_of(&two, &new).0, Standing::Active);
    }

    #[test]
    fn a_pc_that_came_without_this_one_is_reported_until_the_player_knows_it() {
        if !crate::secret::encrypts() {
            return;
        }
        let (d1, d2) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let (one, thief) = (pc(d1.path()), pc(d2.path()));
        let data = first(&one);
        let key = RecoveryKey::create().unwrap();
        let (backup, _) = seal(&one, &key, &CHALLENGE).unwrap();
        prepare_join(&thief, &data, "PC 2", &CHALLENGE).unwrap();
        restore(&thief, &key, &backup, &data).unwrap();
        let both = shown(&admit_itself(&thief, &data).unwrap().unwrap());
        let strangers = |data: &IdentityData| look(&one, Some(data), false).unwrap().strangers;
        let ids: Vec<DeviceId> = strangers(&both);
        assert_eq!((ids.len(), strangers(&both).len()), (2, 2), "until the player has answered");
        assert!(look(&thief, Some(&both), false).unwrap().strangers.is_empty(), "who was there first is known");
        let hex: Vec<String> = ids.iter().map(hex::encode).collect();
        recognize(&one, &hex[..1]).unwrap();
        assert_eq!(strangers(&both), ids[1..], "only what he saw");
        recognize(&one, &hex).unwrap();
        assert!(strangers(&both).is_empty());

        // removed as stolen, and back with a click
        let gone = shown(&shorter_list(&one, &own_pc(&thief).unwrap()).unwrap());
        assert!(strangers(&gone).is_empty());
        assert_eq!(standing_of(&thief, &gone).0, Standing::Removed);
        prepare_join(&thief, &gone, "PC 1", &CHALLENGE).unwrap();
        let back = shown(&admit_itself(&thief, &gone).unwrap().unwrap());
        assert_eq!(strangers(&back).len(), 2);
        // a damaged file hides nobody
        std::fs::write(one.file("familiar.json"), b"x").unwrap();
        assert_eq!(strangers(&back).len(), 2);
    }

    #[test]
    fn a_pc_let_in_here_is_no_stranger() {
        if !crate::secret::encrypts() {
            return;
        }
        let (d1, d2) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let (one, two) = (pc(d1.path()), pc(d2.path()));
        let data = first(&one);
        let j = prepare_join(&two, &data, "PC 2", &CHALLENGE).unwrap();
        let next = shown(&approve(&one, &mut waiting_pc(&j), &j.request.code(), &[]).unwrap().unwrap());
        // the answer got lost, and the server still shows the list from before
        for shown in [&data, &next] {
            assert!(look(&one, Some(shown), false).unwrap().strangers.is_empty());
        }
    }

    /// The new identity of this PC counts, a game still runs, and the server shows the old one once more.
    #[test]
    fn the_own_new_identity_is_not_refused_by_itself() {
        if !crate::secret::encrypts() {
            return;
        }
        for keeps in [false, true] {
            let d = tempfile::tempdir().unwrap();
            let f = pc(d.path());
            let data = first(&f);
            let old = DeviceList::parse(&data.list).unwrap();
            let new = shown(&prepare_identity(&f, Some(&old), "PC 1", &CHALLENGE, true).unwrap().0);
            assert!(look(&f, Some(&new), true).unwrap().waits_for_game);
            for _ in 0..2 {
                let seen = look(&f, Some(&data), true).unwrap();
                assert!(seen.standing == Standing::Back && seen.own_new);
            }
            assert_eq!(planned_reset(&f).unwrap(), None, "it was not withdrawn");
            if keeps {
                keep(&f, &data).unwrap();
                assert_eq!(standing_of(&f, &data), (Standing::Active, true));
                let seen = look(&f, Some(&new), false).unwrap();
                assert!(seen.standing == Standing::Rollback && seen.old_key, "its key is only kept");
            } else {
                assert_eq!(standing_of(&f, &new), (Standing::Active, true));
                assert_eq!(standing_of(&f, &data).0, Standing::Rollback);
            }
        }
    }

    #[test]
    fn a_blocked_pc_with_the_identity_comes_back() {
        if !crate::secret::encrypts() {
            return;
        }
        let d = tempfile::tempdir().unwrap();
        let f = pc(d.path());
        let mut data = first(&f);
        let old = DeviceList::parse(&data.list).unwrap();
        data.blocked = old.devices.iter().map(|x| x.id).collect();
        assert_eq!(standing_of(&f, &data), (Standing::Blocked, true));
        assert_eq!(refuse_reset(&f, &CHALLENGE).unwrap().len(), 64);
        let j = prepare_join(&f, &data, "PC 1", &CHALLENGE).unwrap();
        let list = admit_itself(&f, &data).unwrap().unwrap();
        let new = DeviceList::parse(&list.list).unwrap();
        assert!(new.devices.len() == 2 && new.devices.iter().all(|x| x.pc == j.pc && old.device(&x.id).is_none()));
        let data = IdentityData { blocked: data.blocked, ..shown(&list) };
        // a game still has the old files
        let waits = look(&f, Some(&data), true).unwrap();
        assert!(waits.waits_for_game && waits.standing != Standing::Active);
        assert_eq!(f.keys().unwrap().unwrap().pc, old.devices[0].pc);
        assert_eq!(standing_of(&f, &data), (Standing::Active, true));
        assert_eq!(f.keys().unwrap().unwrap().pc, j.pc);
    }

    #[test]
    fn a_new_identity_is_never_taken_over_by_itself() {
        if !crate::secret::encrypts() {
            return;
        }
        let (d1, d2) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let (one, two) = (pc(d1.path()), pc(d2.path()));
        let data = first(&one);
        let old = DeviceList::parse(&data.list).unwrap();
        let (list, _) = prepare_identity(&two, Some(&old), "PC 2", &CHALLENGE, false).unwrap();
        assert_eq!(standing_of(&two, &data), (Standing::NotHere, false), "it still waits");
        assert!(two.plan().unwrap().is_some());
        let new = shown(&list);
        assert_eq!(standing_of(&two, &new), (Standing::Active, true));
        for _ in 0..2 {
            assert_eq!(standing_of(&one, &new), (Standing::Changed { was_verified: false }, true));
        }
        let broken = IdentityData { sig: vec![0; 64], ..shown(&list) };
        assert_eq!(standing_of(&two, &broken).0, Standing::Invalid);
    }

    /// A server that shows a wrong identity for a moment must not lock the owner out.
    #[test]
    fn the_own_key_decides_which_identity_is_right() {
        if !crate::secret::encrypts() {
            return;
        }
        let d: Vec<_> = (0..4).map(|_| tempfile::tempdir().unwrap()).collect();
        let (one, two, three, wrong) = (pc(d[0].path()), pc(d[1].path()), pc(d[2].path()), pc(d[3].path()));
        let data = first(&one);
        let j = prepare_join(&two, &data, "PC 2", &CHALLENGE).unwrap();
        let data = shown(&approve(&one, &mut waiting_pc(&j), &j.request.code(), &[]).unwrap().unwrap());
        for f in [&one, &two] {
            assert_eq!(standing_of(f, &data).0, Standing::Active);
        }
        let old = DeviceList::parse(&data.list).unwrap();
        let other = shown(&prepare_identity(&wrong, Some(&old), "X", &CHALLENGE, false).unwrap().0);
        assert_eq!(standing_of(&one, &other), (Standing::Changed { was_verified: false }, true));
        assert_eq!(standing_of(&two, &other), (Standing::Changed { was_verified: false }, false));

        // meanwhile the first one still refuses and approves
        assert_eq!(refuse_reset(&one, &CHALLENGE).unwrap().len(), 64);
        assert_eq!(present(&one).unwrap().1, old);
        let j = prepare_join(&three, &data, "PC 3", &CHALLENGE).unwrap();
        let next = shown(&approve(&one, &mut waiting_pc(&j), &j.request.code(), &[]).unwrap().unwrap());
        assert!(present(&two).is_err(), "without the identity it signs nothing");

        assert_eq!(standing_of(&one, &next), (Standing::Active, true));
        assert_eq!(standing_of(&one, &other).0, Standing::Rollback, "the wrong one is refused for good");
        assert_eq!(standing_of(&one, &next), (Standing::Active, true));
        // the second PC has no key to know it by: its player decides
        assert!(keep(&two, &other).is_err());
        assert_eq!(standing_of(&two, &next), (Standing::Back, false));
        keep(&two, &next).unwrap();
        assert_eq!(standing_of(&two, &next), (Standing::Active, false));
    }

    #[test]
    fn the_player_can_stay_with_the_known_identity_of_a_friend() {
        if !crate::secret::encrypts() {
            return;
        }
        const STEVE: &str = "8667ba71b85a4004af54457a9734eed7";
        let d: Vec<_> = (0..3).map(|_| tempfile::tempdir().unwrap()).collect();
        let me = pc(d[0].path());
        first(&me);
        let steve = |d: &Path, old: Option<&DeviceList>| {
            shown(&prepare_identity(&Folder::of(d, STEVE).unwrap(), old, "PC", &CHALLENGE, false).unwrap().0)
        };
        let data = steve(d[1].path(), None);
        let list = DeviceList::parse(&data.list).unwrap();
        let (uuid, other) = (list.account, steve(d[2].path(), Some(&list)));
        let look = |data| player(&me, &uuid, Some(data)).unwrap();
        let number = look(&data).number.unwrap();
        decide(&me, &uuid, &number, Decision::Compared).unwrap();

        let changed = look(&other);
        assert_eq!(changed.verdict, Some(Verdict::Changed { was_verified: true }));
        assert_eq!(look(&data).verdict, Some(Verdict::Back));
        assert!(matches!(decide(&me, &uuid, &number, Decision::Kept), Err(Error::NotTrusted)), "not the number on the screen");
        decide(&me, &uuid, &changed.number.unwrap(), Decision::Kept).unwrap();
        let kept = look(&data);
        assert!(kept.verdict == Some(Verdict::Same) && kept.contact.unwrap().verified);
        assert_eq!(look(&other).verdict, Some(Verdict::Rollback));
    }

    #[test]
    fn approving_drops_blocked_pcs_but_never_the_own_one() {
        if !crate::secret::encrypts() {
            return;
        }
        let d: Vec<_> = (0..3).map(|_| tempfile::tempdir().unwrap()).collect();
        let (one, two, three) = (pc(d[0].path()), pc(d[1].path()), pc(d[2].path()));
        let data = first(&one);
        let j = prepare_join(&two, &data, "PC 2", &CHALLENGE).unwrap();
        let data = shown(&approve(&one, &mut waiting_pc(&j), &j.request.code(), &[]).unwrap().unwrap());
        assert_eq!(standing_of(&one, &data).0, Standing::Active);
        let ids = |f: &Folder| {
            let (pc, list) = (f.keys().unwrap().unwrap().pc, DeviceList::parse(&data.list).unwrap());
            list.devices.iter().filter(|x| x.pc == pc).map(|x| x.id).collect::<Vec<_>>()
        };
        assert_eq!(standing_of(&two, &data).0, Standing::Active);
        let j = prepare_join(&three, &data, "PC 3", &CHALLENGE).unwrap();
        let mut asks = waiting_pc(&j);
        assert!(matches!(approve(&one, &mut asks, &j.request.code(), &ids(&one)), Err(Error::Invalid)));
        let next = approve(&one, &mut asks, &j.request.code(), &ids(&two)).unwrap().unwrap();
        assert_eq!(standing_of(&two, &shown(&next)).0, Standing::Removed);
    }

    #[test]
    fn the_recovery_key_brings_the_identity_back() {
        if !crate::secret::encrypts() {
            return;
        }
        let (d1, d2) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let (one, two) = (pc(d1.path()), pc(d2.path()));
        let data = first(&one);
        let key = RecoveryKey::create().unwrap();
        let shown_key = groups(&key);
        assert_eq!(shown_key.len(), 13);
        let typed: Vec<&str> = shown_key.iter().map(|g| g.as_str()).collect();
        let typed = RecoveryKey::parse(&typed.join(" ")).unwrap();
        let (backup, _) = seal(&one, &key, &CHALLENGE).unwrap();
        prepare_join(&two, &data, "PC 2", &CHALLENGE).unwrap();
        assert!(admit_itself(&two, &data).unwrap().is_none(), "nothing without the key");
        assert!(matches!(restore(&two, &RecoveryKey::create().unwrap(), &backup, &data), Err(Error::Invalid)));
        restore(&two, &typed, &backup, &data).unwrap();
        let list = shown(&admit_itself(&two, &data).unwrap().unwrap());
        assert_eq!(standing_of(&two, &list), (Standing::Active, true));
        assert_eq!(standing_of(&one, &list), (Standing::Active, true));
        assert_eq!(DeviceList::parse(&list.list).unwrap().devices.len(), 4);
    }
}
