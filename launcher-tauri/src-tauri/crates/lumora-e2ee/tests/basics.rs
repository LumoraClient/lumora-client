//! Launcher and game together, as far as they get without a server.
#![cfg(feature = "identity")]
#![cfg_attr(not(feature = "cipher"), allow(dead_code))]

use lumora_e2ee::*;

const ALICE: Account = [1; 16];
const BOB: Account = [2; 16];

#[test]
fn without_sqlcipher_nothing_is_written() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("game.db");
    let store = Store::create(&path, &random_key().unwrap(), &ALICE);
    if cfg!(feature = "cipher") {
        assert!(self_test());
        assert!(store.is_ok());
        assert!(!std::fs::read(&path).unwrap().starts_with(b"SQLite format 3"));
    } else {
        assert!(!self_test());
        assert_eq!(store.err(), Some(Error::Unavailable));
        assert_eq!(std::fs::read_dir(dir.path()).unwrap().count(), 0);
    }
}

#[test]
#[cfg(feature = "cipher")]
fn packages_of_a_listed_device_are_accepted() {
    let dir = tempfile::tempdir().unwrap();
    let (path, key) = (dir.path().join("game.db"), random_key().unwrap());
    let mut store = Store::create(&path, &key, &ALICE).unwrap();
    let identity = Identity::create().unwrap();
    let device = Device::new([3; 16], DeviceKind::Game, store.device().public, 5);
    let list = DeviceList::first(ALICE, 1, identity.public(), 5, vec![device.clone()]).unwrap();

    let packages = store.key_packages(3).unwrap();
    assert_eq!(store.package_count().unwrap(), 3);
    for package in &packages {
        let info = verify_key_package(package, &list, &[]).unwrap();
        assert_eq!((info.device, info.last_resort), (device.clone(), false));
        assert_eq!(verify_key_package(package, &list, &[device.id]), Err(Error::NotTrusted));
    }
    let last = store.last_resort().unwrap();
    assert!(verify_key_package(&last, &list, &[]).unwrap().last_resort);
    assert_eq!(store.last_resort().unwrap(), last);
    assert_eq!(store.package_count().unwrap(), 3);

    drop(store);
    assert_eq!(Store::open(&path, &key, &ALICE).unwrap().package_count().unwrap(), 3);
    assert_eq!(Store::open(&path, &random_key().unwrap(), &ALICE).err(), Some(Error::Corrupt));
    assert_eq!(Store::open(&path, &key, &BOB).err(), Some(Error::Invalid));
}

#[test]
#[cfg(feature = "cipher")]
fn a_changed_identity_waits_for_the_player() {
    let dir = tempfile::tempdir().unwrap();
    let mut trust = Trust::create(&dir.path().join("trust.db"), &random_key().unwrap(), &ALICE).unwrap();
    let signed = |account: Account, identity: &Identity| {
        let device = Device::new([4; 16], DeviceKind::Launcher, identity.public(), 1);
        let list = DeviceList::first(account, 1, identity.public(), 1, vec![device]).unwrap();
        IdentityData { sig: identity.sign_list(&list).unwrap(), list: list.bytes(), blocked: vec![] }
    };
    let (old, new) = (Identity::create().unwrap(), Identity::create().unwrap());
    assert_eq!(trust.check(&ALICE, &signed(ALICE, &Identity::create().unwrap())), Ok(Verdict::First));
    assert_eq!(trust.check(&BOB, &signed(BOB, &old)), Ok(Verdict::First));
    assert_eq!(trust.check(&BOB, &signed(BOB, &old)), Ok(Verdict::Same));
    let number = trust.safety_number(&BOB).unwrap();
    trust.set_verified(&BOB, &number).unwrap();

    let changed = Verdict::Changed { was_verified: true };
    assert_eq!(trust.check(&BOB, &signed(BOB, &new)), Ok(changed));
    assert_eq!(trust.check(&BOB, &signed(BOB, &new)), Ok(changed));
    assert_eq!(trust.list(&BOB), Err(Error::NotTrusted));
    // the number of before does not accept the new identity
    assert_eq!(trust.set_verified(&BOB, &number), Err(Error::NotTrusted));
    trust.accept(&BOB).unwrap();
    assert_eq!(trust.check(&BOB, &signed(BOB, &new)), Ok(Verdict::Same));
    assert_eq!(trust.check(&BOB, &signed(BOB, &old)), Ok(Verdict::Rollback));
    assert!(!trust.state(&BOB).unwrap().unwrap().verified);
}

#[test]
fn a_new_pc_joins_with_its_code() {
    let identity = Identity::create().unwrap();
    let key = || Identity::create().unwrap().public();
    let (launcher, game, pc) = (key(), key(), [9; 16]);
    let list = DeviceList::first(ALICE, 1, identity.public(), 1, vec![Device::new([8; 16], DeviceKind::Launcher, key(), 1)]).unwrap();
    let request = ApprovalRequest::new(&ALICE, &identity.public(), &pc, &launcher, &game).unwrap();
    let typed = request.code().to_lowercase().replace('-', " ").replace('0', "o").replace('1', "l");

    let mut pending = PendingPc::new(&pc, &launcher, &game, request.nonce());
    let (next, sig) = pending.approve(&typed, &identity, &list, &[], 2).unwrap();
    assert_eq!((next.number, next.devices.len()), (2, 3));
    assert_eq!(request.accept(&next.bytes(), &sig).unwrap(), next);
    assert_eq!(request.accept(&list.bytes(), &identity.sign_list(&list).unwrap()), Err(Error::NotTrusted));

    // a server that puts in its own key: the code of the real PC does not fit, and after five tries nothing does
    let mut foreign = PendingPc::new(&pc, &launcher, &key(), request.nonce());
    for left in (0..5).rev() {
        assert_eq!(foreign.approve(&typed, &identity, &list, &[], 2), Err(Error::NotTrusted));
        assert_eq!(foreign.attempts_left(), left);
    }
    assert_eq!(foreign.approve(&typed, &identity, &list, &[], 2), Err(Error::NotTrusted));
}
