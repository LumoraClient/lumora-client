use super::*;

fn trust(dir: &tempfile::TempDir) -> Trust {
    Trust::create(&dir.path().join("trust.db"), &db_key(), &ALICE).unwrap()
}

fn setup() -> (tempfile::TempDir, Trust) {
    let dir = tempfile::tempdir().unwrap();
    let mut trust = trust(&dir);
    assert_eq!(trust.check(&ALICE, &data(ALICE, &identity(1), 1, 1, &[1])), Ok(Verdict::First));
    assert_eq!(trust.check(&BOB, &data(BOB, &identity(2), 1, 5, &[2])), Ok(Verdict::First));
    (dir, trust)
}

const CHANGED: Verdict = Verdict::Changed { was_verified: false };
const CHANGED_VERIFIED: Verdict = Verdict::Changed { was_verified: true };

#[test]
fn lists_of_the_same_identity() {
    let (_dir, mut trust) = setup();
    let bob = identity(2);
    let mut check = |number, devices: &[u8]| trust.check(&BOB, &data(BOB, &bob, 1, number, devices)).unwrap();
    assert_eq!(check(5, &[2]), Verdict::Same);
    assert_eq!(check(7, &[2, 3]), Verdict::NewDevices);
    assert_eq!(check(7, &[2, 3]), Verdict::Same);
    assert_eq!(check(6, &[2, 3]), Verdict::Rollback);
    assert_eq!(check(7, &[2, 4]), Verdict::Rollback);
    assert_eq!(check(8, &[3]), Verdict::Same);
    // removed and back again: new for whoever looks at it now
    assert_eq!(check(9, &[2, 3]), Verdict::NewDevices);
    assert_eq!(trust.list(&BOB).unwrap().number, 9);
}

#[test]
fn a_rollback_changes_nothing() {
    let (_dir, mut trust) = setup();
    let before = trust.state(&BOB).unwrap();
    assert_eq!(trust.check(&BOB, &data(BOB, &identity(2), 1, 4, &[2, 3])), Ok(Verdict::Rollback));
    assert_eq!(trust.state(&BOB).unwrap(), before);
}

#[test]
fn a_blocked_device_is_not_new() {
    let (_dir, mut trust) = setup();
    let mut next = data(BOB, &identity(2), 1, 6, &[2, 3]);
    next.blocked = vec![device_id(&identity(3).public())];
    assert_eq!(trust.check(&BOB, &next), Ok(Verdict::Same));
}

#[test]
fn only_signed_lists_of_this_account() {
    let (_dir, mut trust) = setup();
    let good = data(BOB, &identity(2), 1, 6, &[2]);
    assert_eq!(trust.check(&ALICE, &good), Err(Error::Invalid));
    assert_eq!(trust.check(&BOB, &IdentityData { sig: vec![0; 64], ..good.clone() }), Err(Error::Invalid));
    assert_eq!(trust.check(&BOB, &IdentityData { list: vec![], ..good.clone() }), Err(Error::Invalid));
    // signed by another identity than the one in it
    let foreign = IdentityData { sig: data(BOB, &identity(3), 1, 6, &[2]).sig, ..good };
    assert_eq!(trust.check(&BOB, &foreign), Err(Error::Invalid));
    assert_eq!(trust.state(&BOB).unwrap().unwrap().number, 5);
    assert_eq!(trust.state(&[1; 16]).unwrap(), None);
}

#[test]
fn a_changed_identity_waits_for_the_player() {
    let (_dir, mut trust) = setup();
    let number = trust.safety_number(&BOB).unwrap();
    trust.set_verified(&BOB, &number).unwrap();
    assert!(trust.state(&BOB).unwrap().unwrap().verified);

    let new = identity(7);
    assert_eq!(trust.check(&BOB, &data(BOB, &new, 2, 1, &[7])), Ok(CHANGED_VERIFIED));
    assert_eq!(trust.check(&BOB, &data(BOB, &new, 2, 2, &[7, 8])), Ok(CHANGED_VERIFIED));
    assert_eq!(trust.check(&BOB, &data(BOB, &new, 2, 1, &[7])), Ok(Verdict::Rollback));
    let state = trust.state(&BOB).unwrap().unwrap();
    assert_eq!((state.identity, state.number), (new.public(), 2));
    assert!(state.unaccepted && state.was_verified && !state.verified);
    assert_eq!(trust.list(&BOB), Err(Error::NotTrusted));

    // what the player compared before was about the old identity
    assert_eq!(trust.set_verified(&BOB, &number), Err(Error::NotTrusted));
    trust.accept(&BOB).unwrap();
    let state = trust.state(&BOB).unwrap().unwrap();
    assert!(!state.unaccepted && !state.was_verified && !state.verified);
    assert_eq!(trust.check(&BOB, &data(BOB, &new, 2, 2, &[7, 8])), Ok(Verdict::Same));
    // the old identity never comes back, whatever it signs
    assert_eq!(trust.check(&BOB, &data(BOB, &identity(2), 9, 9, &[2])), Ok(Verdict::Rollback));
    trust.accept(&BOB).unwrap();
    assert_eq!(trust.state(&BOB).unwrap().unwrap().identity, new.public());
}

#[test]
fn comparing_accepts_only_the_identity_that_was_shown() {
    let (_dir, mut trust) = setup();
    assert_eq!(trust.check(&BOB, &data(BOB, &identity(7), 2, 1, &[7])), Ok(CHANGED));
    let shown = trust.safety_number(&BOB).unwrap();
    // it changes again while the players still compare
    assert_eq!(trust.check(&BOB, &data(BOB, &identity(8), 3, 1, &[8])), Ok(CHANGED));
    assert_eq!(trust.set_verified(&BOB, &shown), Err(Error::NotTrusted));
    assert_eq!(trust.check(&BOB, &data(BOB, &identity(7), 4, 1, &[7])), Ok(Verdict::Rollback));

    let shown = trust.safety_number(&BOB).unwrap();
    trust.set_verified(&BOB, &shown).unwrap();
    let state = trust.state(&BOB).unwrap().unwrap();
    assert!(state.verified && !state.unaccepted);
    assert_eq!(state.identity, identity(8).public());
    trust.clear_verified(&BOB).unwrap();
    assert!(!trust.state(&BOB).unwrap().unwrap().verified);
}

/// The server forgets a deleted account, its next identity begins with 1 again.
#[test]
fn an_account_that_was_deleted_can_come_back() {
    let (_dir, mut trust) = setup();
    trust.check(&BOB, &data(BOB, &identity(7), 3, 9, &[7])).unwrap();
    trust.accept(&BOB).unwrap();
    assert_eq!(trust.check(&BOB, &data(BOB, &identity(8), 1, 1, &[8])), Ok(CHANGED));
    trust.accept(&BOB).unwrap();
    assert_eq!(trust.check(&BOB, &data(BOB, &identity(8), 1, 2, &[8])), Ok(Verdict::Same));
}

#[test]
fn numbers_need_the_own_accepted_identity() {
    let dir = tempfile::tempdir().unwrap();
    let mut trust = trust(&dir);
    trust.check(&BOB, &data(BOB, &identity(2), 1, 1, &[2])).unwrap();
    assert_eq!(trust.safety_number(&BOB), Err(Error::NotTrusted));
    trust.check(&ALICE, &data(ALICE, &identity(1), 1, 1, &[1])).unwrap();
    let number = trust.safety_number(&BOB).unwrap();
    assert_eq!(number, safety_number(&BOB, &identity(2).public(), &ALICE, &identity(1).public()));
    assert_eq!(trust.safety_number(&ALICE), Err(Error::Invalid));
    assert_eq!(trust.safety_number(&[7; 16]), Err(Error::NotTrusted));
    assert_eq!(trust.accept(&[7; 16]), Err(Error::NotTrusted));
    assert_eq!(trust.clear_verified(&[7; 16]), Err(Error::NotTrusted));
    // another own identity that was not made here
    assert_eq!(trust.check(&ALICE, &data(ALICE, &identity(9), 2, 1, &[9])), Ok(CHANGED));
    assert_eq!(trust.safety_number(&BOB), Err(Error::NotTrusted));
    assert_eq!(trust.set_verified(&BOB, &number), Err(Error::NotTrusted));
}

#[test]
fn launcher_and_game_share_it() {
    let (dir, mut launcher) = setup();
    let path = dir.path().join("trust.db");
    let mut game = Trust::open(&path, &db_key(), &ALICE).unwrap();
    assert_eq!(game.check(&BOB, &data(BOB, &identity(2), 1, 6, &[2, 3])), Ok(Verdict::NewDevices));
    assert_eq!(launcher.check(&BOB, &data(BOB, &identity(2), 1, 6, &[2, 3])), Ok(Verdict::Same));
    assert_eq!(launcher.check(&BOB, &data(BOB, &identity(2), 1, 5, &[2])), Ok(Verdict::Rollback));

    // both write at the same time, nothing gets lost
    let write = |mut trust: Trust, first: u8| {
        std::thread::spawn(move || {
            for n in 0..40u8 {
                let account = [first + n; 16];
                assert_eq!(trust.check(&account, &data(account, &identity(2), 1, 1, &[2])), Ok(Verdict::First));
            }
        })
    };
    let threads = [write(launcher, 1), write(game, 101)];
    threads.into_iter().for_each(|thread| thread.join().unwrap());
    let trust = Trust::open(&path, &db_key(), &ALICE).unwrap();
    assert!((1..41).chain(101..141).all(|n: u8| trust.state(&[n; 16]).unwrap().is_some()));
}

/// A server that was taken over for some minutes shows another identity; nobody accepts it.
#[test]
fn a_false_identity_does_not_burn_the_real_one() {
    let (_dir, mut trust) = setup();
    let number = trust.safety_number(&BOB).unwrap();
    trust.set_verified(&BOB, &number).unwrap();
    let real = |number, devices: &[u8]| data(BOB, &identity(2), 1, number, devices);
    let foreign = data(BOB, &identity(7), 2, 1, &[7]);
    assert_eq!(trust.check(&BOB, &foreign), Ok(CHANGED_VERIFIED));

    // the real one again: nothing is decided, and it is still protected against older lists
    assert_eq!(trust.check(&BOB, &real(5, &[2])), Ok(Verdict::Back));
    assert_eq!(trust.check(&BOB, &real(4, &[2])), Ok(Verdict::Rollback));
    assert_eq!(trust.check(&BOB, &real(5, &[3])), Ok(Verdict::Rollback));
    assert_eq!(trust.check(&BOB, &real(6, &[2, 3])), Ok(Verdict::Back));
    assert_eq!(trust.check(&BOB, &real(5, &[2])), Ok(Verdict::Rollback));
    assert_eq!(trust.check(&BOB, &foreign), Ok(CHANGED_VERIFIED));
    assert_eq!(trust.check(&BOB, &real(6, &[2, 3])), Ok(Verdict::Back));
    let state = trust.state(&BOB).unwrap().unwrap();
    assert!(state.unaccepted && state.was_verified && !state.verified);
    assert_eq!(trust.list(&BOB), Err(Error::NotTrusted));

    trust.keep(&BOB).unwrap();
    let state = trust.state(&BOB).unwrap().unwrap();
    assert!(state.verified && !state.unaccepted && !state.was_verified);
    assert_eq!((state.identity, state.number), (identity(2).public(), 6));
    assert_eq!(trust.safety_number(&BOB).unwrap(), number);
    // the device that came in between is told once
    assert_eq!(trust.check(&BOB, &real(6, &[2, 3])), Ok(Verdict::NewDevices));
    assert_eq!(trust.check(&BOB, &real(6, &[2, 3])), Ok(Verdict::Same));
    // the refused one never comes back
    assert_eq!(trust.check(&BOB, &data(BOB, &identity(7), 9, 9, &[7])), Ok(Verdict::Rollback));
    assert_eq!(trust.keep(&BOB), Err(Error::Invalid));
    assert_eq!(trust.keep(&[7; 16]), Err(Error::Invalid));
}

#[test]
fn the_new_identity_can_still_be_accepted() {
    let (_dir, mut trust) = setup();
    let (old, new) = (data(BOB, &identity(2), 1, 6, &[2, 3]), data(BOB, &identity(7), 2, 1, &[7]));
    trust.check(&BOB, &new).unwrap();
    assert_eq!(trust.check(&BOB, &old), Ok(Verdict::Back));
    trust.accept(&BOB).unwrap();
    assert_eq!(trust.check(&BOB, &new), Ok(Verdict::Same));
    assert_eq!(trust.check(&BOB, &old), Ok(Verdict::Rollback));
}

#[test]
fn the_own_identity_survives_a_false_one_too() {
    let (_dir, mut trust) = setup();
    let (own, number) = (data(ALICE, &identity(1), 1, 1, &[1]), trust.safety_number(&BOB).unwrap());
    // two of them, one after the other
    assert_eq!(trust.check(&ALICE, &data(ALICE, &identity(7), 2, 1, &[7])), Ok(CHANGED));
    assert_eq!(trust.check(&ALICE, &data(ALICE, &identity(8), 2, 1, &[8])), Ok(CHANGED));
    assert_eq!(trust.safety_number(&BOB), Err(Error::NotTrusted));
    // the list is there for whoever has its key
    assert_eq!(trust.list(&ALICE), Err(Error::NotTrusted));
    assert_eq!(trust.own_list(&identity(1)).unwrap().bytes(), own.list);
    assert_eq!(trust.own_list(&identity(8)).unwrap().identity, identity(8).public());
    assert_eq!(trust.own_list(&identity(7)), Err(Error::NotTrusted));
    assert_eq!(trust.check(&ALICE, &own), Ok(Verdict::Back));
    trust.keep(&ALICE).unwrap();
    assert_eq!(trust.check(&ALICE, &own), Ok(Verdict::Same));
    assert_eq!(trust.safety_number(&BOB).unwrap(), number);
    for refused in [7, 8] {
        assert_eq!(trust.check(&ALICE, &data(ALICE, &identity(refused), 3, 1, &[1])), Ok(Verdict::Rollback));
    }
}

/// The server hid the real identity, the player made another one, and still has the key of the first.
#[test]
fn an_own_identity_comes_back_with_its_key() {
    let (_dir, mut trust) = setup();
    let own = |by: u8, generation, number, devices: &[u8]| data(ALICE, &identity(by), generation, number, devices);
    trust.check(&ALICE, &own(1, 1, 3, &[1])).unwrap();
    let number = trust.safety_number(&BOB).unwrap();
    trust.check(&ALICE, &own(7, 2, 1, &[7])).unwrap();
    trust.accept(&ALICE).unwrap();
    trust.check(&ALICE, &own(8, 3, 1, &[8])).unwrap();
    assert_eq!(trust.check(&ALICE, &own(1, 1, 3, &[1])), Ok(Verdict::Rollback));

    let before = trust.state(&ALICE).unwrap();
    let mut refused = |by: u8, data: &IdentityData, error| {
        assert_eq!(trust.restore(&identity(by), data), Err(error));
        assert_eq!(trust.state(&ALICE).unwrap(), before);
        assert_eq!(trust.own_list(&identity(7)).unwrap().number, 1);
    };
    // not with the key of another one, not for another account, not with a broken signature
    refused(7, &own(1, 1, 3, &[1]), Error::Invalid);
    refused(2, &data(BOB, &identity(2), 1, 9, &[2]), Error::Invalid);
    refused(1, &IdentityData { sig: vec![0; 64], ..own(1, 1, 3, &[1]) }, Error::Invalid);
    // older than what was known before it was replaced
    refused(1, &own(1, 1, 2, &[1]), Error::NotTrusted);
    refused(1, &own(1, 1, 3, &[2]), Error::NotTrusted);

    trust.restore(&identity(1), &own(1, 1, 4, &[1, 2])).unwrap();
    assert_eq!(trust.check(&ALICE, &own(1, 1, 4, &[1, 2])), Ok(Verdict::Same));
    assert_eq!(trust.list(&ALICE).unwrap().number, 4);
    assert_eq!(trust.safety_number(&BOB).unwrap(), number);
    // both others are refused now
    assert_eq!(trust.check(&ALICE, &own(7, 9, 9, &[7])), Ok(Verdict::Rollback));
    assert_eq!(trust.check(&ALICE, &own(8, 9, 9, &[8])), Ok(Verdict::Rollback));
    trust.restore(&identity(7), &own(7, 2, 1, &[7])).unwrap();
    assert_eq!(trust.check(&ALICE, &own(1, 1, 5, &[1])), Ok(Verdict::Rollback));
    assert_eq!(trust.restore(&identity(1), &own(1, 1, 3, &[1])), Err(Error::NotTrusted));
    assert_eq!(trust.list(&ALICE).unwrap().identity, identity(7).public());
}

#[test]
fn restoring_the_accepted_identity_refuses_the_new_one() {
    let (_dir, mut trust) = setup();
    let own = data(ALICE, &identity(1), 1, 1, &[1]);
    trust.check(&ALICE, &data(ALICE, &identity(7), 2, 1, &[7])).unwrap();
    trust.restore(&identity(1), &own).unwrap();
    assert_eq!(trust.check(&ALICE, &own), Ok(Verdict::Same));
    assert_eq!(trust.check(&ALICE, &data(ALICE, &identity(7), 2, 2, &[7])), Ok(Verdict::Rollback));
}
