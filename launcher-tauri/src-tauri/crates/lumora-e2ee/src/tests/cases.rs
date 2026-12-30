//! `docs/social-e2ee/cases.json`: the same values as in the Java tests.

use base64::prelude::{Engine, BASE64_STANDARD};
use serde_json::Value;

use crate::*;

fn cases() -> Value {
    serde_json::from_str(include_str!("../../../../../../docs/social-e2ee/cases.json")).unwrap()
}

fn each(value: &Value) -> std::slice::Iter<'_, Value> {
    let all = value.as_array().unwrap();
    assert!(!all.is_empty());
    all.iter()
}

fn text(value: &Value) -> &str {
    value.as_str().unwrap()
}

fn bytes(value: &Value) -> Vec<u8> {
    BASE64_STANDARD.decode(text(value)).unwrap()
}

fn fixed<const N: usize>(value: &Value) -> [u8; N] {
    bytes(value).try_into().unwrap()
}

fn id(value: &Value) -> [u8; 16] {
    hex::decode(text(value)).unwrap().try_into().unwrap()
}

fn identity(seed: &Value) -> Identity {
    Identity::from_seed(&Zeroizing::new(fixed(seed)))
}

fn kind(value: &Value) -> DeviceKind {
    DeviceKind::try_from(value.as_u64().unwrap() as u8).unwrap()
}

#[test]
fn hashes_and_ids() {
    let all = cases();
    for case in each(&all["labeled"]) {
        let content = vec![0x61; case["length"].as_u64().unwrap() as usize];
        assert_eq!(wire::hash(text(&case["label"]), &content), fixed(&case["sha256"]), "{case}");
    }
    for case in each(&all["devices"]) {
        assert_eq!(identity(&case["seed"]).public(), fixed(&case["key"]));
        assert_eq!(device_id(&fixed(&case["key"])), id(&case["id"]));
    }
}

#[test]
fn lists() {
    let all = cases();
    let seeds: Vec<Identity> = each(&all["identities"]).map(|case| identity(&case["seed"])).collect();
    for case in each(&all["lists"]["valid"]) {
        let devices = each(&case["devices"])
            .map(|d| Device::new(id(&d["pc"]), kind(&d["kind"]), fixed(&d["key"]), d["since"].as_u64().unwrap()))
            .rev()
            .collect();
        let number = |name: &str| case[name].as_u64().unwrap();
        let (account, public) = (id(&case["account"]), fixed(&case["identity"]));
        let mut list = DeviceList::first(account, number("generation") as u32, public, number("time"), devices).unwrap();
        list.number = number("number");
        assert_eq!(list.bytes(), bytes(&case["bytes"]), "{}", case["name"]);
        assert_eq!(DeviceList::parse(&bytes(&case["bytes"])).unwrap(), list);
        list.verify(&bytes(&case["signature"]), &account).unwrap();
        assert_eq!(list.verify(&bytes(&case["signature"]), &[0; 16]), Err(Error::Invalid));
        let signer = seeds.iter().find(|identity| identity.public() == public).unwrap();
        assert_eq!(signer.sign_list(&list).unwrap(), bytes(&case["signature"]));
        for other in seeds.iter().filter(|identity| identity.public() != public) {
            assert_eq!(other.sign_list(&list), Err(Error::Invalid));
        }
    }
    for case in each(&all["lists"]["malformed"]) {
        assert_eq!(DeviceList::parse(&bytes(&case["bytes"])), Err(Error::Invalid), "{}", case["name"]);
    }
    for case in each(&all["lists"]["forged"]) {
        let list = DeviceList::parse(&bytes(&case["bytes"])).unwrap();
        assert_eq!(list.verify(&bytes(&case["signature"]), &list.account), Err(Error::Invalid), "{}", case["name"]);
    }
}

#[test]
fn the_next_list() {
    let all = cases();
    let list = |i: usize| DeviceList::parse(&bytes(&all["lists"]["valid"][i]["bytes"])).unwrap();
    let (first, second) = (list(0), list(1));
    assert_eq!(first.next(second.time, second.devices.clone()).unwrap(), second);
    assert_eq!(first.next(1, vec![]), Err(Error::Invalid));
    assert_eq!(first.next(1, vec![first.devices[0].clone(); 300]), Err(Error::Invalid));
}

#[test]
fn proofs() {
    let all = cases();
    for case in each(&all["proofs"]["register"]) {
        let (account, pc, kind) = (id(&case["account"]), id(&case["pc"]), kind(&case["kind"]));
        check_proof(case, &[account.as_slice(), &pc, &[kind as u8], &bytes(&case["key"]), &bytes(&case["challenge"])].concat());
    }
    for case in each(&all["proofs"]["hello"]) {
        check_proof(case, &[id(&case["account"]).as_slice(), &id(&case["device"]), &bytes(&case["challenge"])].concat());
    }
    for case in each(&all["proofs"]["resetCancel"]) {
        let (own, account) = (identity(&case["seed"]), id(&case["account"]));
        check_proof(case, &[account.as_slice(), &own.public(), &bytes(&case["challenge"])].concat());
        assert_eq!(own.sign_reset_cancel(&account, &fixed(&case["challenge"])), bytes(&case["signature"]));
    }
    for case in each(&all["proofs"]["login"]) {
        let (own, account) = (identity(&case["seed"]), id(&case["account"]));
        check_proof(case, &[account.as_slice(), &own.public(), &bytes(&case["challenge"])].concat());
        assert_eq!(own.sign_login(&account, &fixed(&case["challenge"])), bytes(&case["signature"]));
    }
}

fn check_proof(case: &Value, content: &[u8]) {
    assert_eq!(content, bytes(&case["content"]));
    let (key, label, signature) = (fixed(&case["key"]), text(&case["label"]), bytes(&case["signature"]));
    verify_signature(&key, label, content, &signature).unwrap();
    for other in ["DeviceList", "Recovery", ""] {
        assert_eq!(verify_signature(&key, other, content, &signature), Err(Error::Invalid));
    }
}

/// The store has a random key, so its proofs are checked against the forms above.
#[test]
#[cfg(feature = "cipher")]
fn a_store_signs_these_forms() {
    let dir = tempfile::tempdir().unwrap();
    let account = [9; 16];
    let store = Store::create(&dir.path().join("game.db"), &random_key().unwrap(), &account).unwrap();
    let (device, pc, challenge) = (store.device(), [8; 16], [7; 32]);
    let hello = [account.as_slice(), &device.id, &challenge].concat();
    verify_signature(&device.public, "DeviceHello", &hello, &store.sign_hello(&challenge).unwrap()).unwrap();
    let register = [account.as_slice(), &pc, &[2], &device.public, &challenge].concat();
    let signature = store.sign_register(&pc, DeviceKind::Game, &challenge).unwrap();
    verify_signature(&device.public, "DeviceRegister", &register, &signature).unwrap();
}

#[test]
fn approval_codes() {
    for case in each(&cases()["approval"]) {
        let (launcher, game) = (fixed(&case["launcherKey"]), fixed(&case["gameKey"]));
        let request = ApprovalRequest::new(&id(&case["account"]), &fixed(&case["identity"]), &id(&case["pc"]), &launcher, &game).unwrap();
        let request = request.with_nonce(fixed(&case["nonce"]));
        let code = text(&case["code"]);
        assert_eq!(request.code(), code);
        for typed in each(&case["accepted"]) {
            assert!(approval::matches(text(typed), code), "{typed}");
        }
        for typed in each(&case["refused"]) {
            assert!(!approval::matches(text(typed), code), "{typed}");
        }
    }
}

#[test]
fn a_new_pc_joins_with_its_code() {
    let all = cases();
    let own = identity(&all["identities"][0]["seed"]);
    let list = DeviceList::parse(&bytes(&all["lists"]["valid"][0]["bytes"])).unwrap();
    let here = list.devices[0].id;
    let (pc, launcher, game) = ([9; 16], [1; 32], [2; 32]);
    let request = ApprovalRequest::new(&list.account, &own.public(), &pc, &launcher, &game).unwrap();
    let pending = |game_key| PendingPc::new(&pc, &launcher, game_key, request.nonce());

    let (next, sig) = pending(&game).approve(&request.code(), &own, &list, &here, &[], 5).unwrap();
    assert_eq!((next.number, next.devices.len()), (list.number + 1, 4));
    assert_eq!(request.accept(&next.bytes(), &sig).unwrap(), next);
    // blocked devices are gone in the next list
    let two = DeviceList::parse(&bytes(&all["lists"]["valid"][1]["bytes"])).unwrap();
    let away = two.devices.iter().find(|device| device.pc != two.device(&here).unwrap().pc).unwrap().id;
    let (without, _) = pending(&game).approve(&request.code(), &own, &two, &here, &[away, [0; 16]], 5).unwrap();
    assert_eq!(without.devices.len(), 5);
    assert!(without.device(&away).is_none());
    // but nobody signs his own PC away, and it does not cost a try
    let mut waiting = pending(&game);
    for device in &list.devices {
        assert_eq!(waiting.approve(&request.code(), &own, &two, &here, &[away, device.id], 5), Err(Error::Invalid));
    }
    assert_eq!(waiting.attempts_left(), 5);

    // a list without this PC, or from another identity
    assert_eq!(request.accept(&list.bytes(), &own.sign_list(&list).unwrap()), Err(Error::NotTrusted));
    let other = identity(&all["identities"][1]["seed"]);
    let foreign = DeviceList { identity: other.public(), ..next.clone() };
    assert_eq!(request.accept(&foreign.bytes(), &other.sign_list(&foreign).unwrap()), Err(Error::NotTrusted));
    assert_eq!(pending(&game).approve(&request.code(), &other, &list, &here, &[], 5), Err(Error::Invalid));

    // a server that puts in its own key: the real code does not fit, and after five tries nothing does
    let mut attacked = pending(&[3; 32]);
    for left in (0..5).rev() {
        assert_eq!(attacked.approve(&request.code(), &own, &list, &here, &[], 5), Err(Error::NotTrusted));
        assert_eq!(attacked.attempts_left(), left);
    }
    let mut dead = pending(&game);
    for _ in 0..5 {
        assert_eq!(dead.approve("0000-0000-0000-0000", &own, &list, &here, &[], 5), Err(Error::NotTrusted));
    }
    assert_eq!(dead.approve(&request.code(), &own, &list, &here, &[], 5), Err(Error::NotTrusted));
}

#[test]
fn every_request_has_its_own_code() {
    let request = || ApprovalRequest::new(&[1; 16], &[2; 32], &[3; 16], &[4; 32], &[5; 32]).unwrap();
    assert_ne!(request().nonce(), request().nonce());
    assert_ne!(request().code(), request().code());
}

#[test]
fn recovery() {
    let all = cases();
    let case = &all["recovery"];
    for typed in each(&case["accepted"]) {
        assert_eq!(RecoveryKey::parse(text(typed)).unwrap().text().as_str(), text(&case["text"]), "{typed}");
    }
    for typed in each(&case["refused"]) {
        assert_eq!(RecoveryKey::parse(text(typed)).err(), Some(Error::Invalid), "{typed}");
    }
    let key = RecoveryKey::parse(text(&case["text"])).unwrap();
    let (account, public, blob) = (id(&case["account"]), fixed(&case["identity"]), bytes(&case["blob"]));
    let own = identity(&case["identitySeed"]);
    assert_eq!(key.seal_with(&account, 1, &own, &fixed(&case["salt"]), &fixed(&case["nonce"])).unwrap(), blob);
    assert_eq!(key.open(&account, 1, &public, &blob).unwrap().seed(), own.seed());

    // everything around it belongs to it
    let refused = |account: &Account, generation, public: &PublicKey, blob: &[u8]| {
        assert_eq!(key.open(account, generation, public, blob).err(), Some(Error::Invalid));
    };
    refused(&[0; 16], 1, &public, &blob);
    refused(&account, 2, &public, &blob);
    refused(&account, 1, &fixed(&all["identities"][1]["key"]), &blob);
    for damaged in each(&case["refusedBlobs"]) {
        refused(&account, 1, &public, &bytes(damaged));
    }
    for i in 0..blob.len() {
        let mut damaged = blob.clone();
        damaged[i] ^= 0x10;
        refused(&account, 1, &public, &damaged);
    }
    assert_eq!(RecoveryKey::create().unwrap().open(&account, 1, &public, &blob).err(), Some(Error::Invalid));

    let proof = &case["proof"];
    assert_eq!(own.sign_recovery(&account, 1, &blob, &fixed(&proof["challenge"])), bytes(&proof["signature"]));
}

#[test]
fn safety_numbers() {
    let all = cases();
    for case in each(&all["safetyNumbers"]) {
        let number = safety_number(&id(&case["own"]), &fixed(&case["ownIdentity"]), &id(&case["other"]), &fixed(&case["otherIdentity"]));
        assert_eq!(number, text(&case["number"]));
    }
    // the values published with libsignal: its keys have a byte for their kind in front, its IDs are phone numbers
    let signal = &all["signal"];
    let half = |who: &str| number::half(text(&signal[who]["id"]).as_bytes(), &bytes(&signal[who]["identity"]), 5200);
    assert_eq!(number::combine(half("alice"), half("bob")), text(&signal["number"]));
    assert_eq!(number::combine(half("bob"), half("alice")), text(&signal["number"]));
}

/// Keys that would make almost any signature valid, and second forms of the same number.
#[test]
fn weak_keys_verify_nothing() {
    let mut keys = vec![[0; 32], [0xff; 32]];
    let mut one = [0; 32];
    one[0] = 1;
    keys.push(one);
    let mut prime = [0xff; 32];
    (prime[0], prime[31]) = (0xee, 0x7f);
    keys.push(prime);
    for key in keys {
        let signature = [key.as_slice(), &[0; 32]].concat();
        for content in 0..64u8 {
            assert_eq!(verify_signature(&key, "DeviceList", &[content], &signature), Err(Error::Invalid));
        }
    }
}
