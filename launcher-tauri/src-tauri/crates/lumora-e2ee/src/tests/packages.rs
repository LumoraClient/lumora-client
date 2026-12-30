//! KeyPackages that a server or another player could send. They are made with OpenMLS directly, `Store` makes only good ones.

use openmls::prelude::{tls_codec::Serialize as _, *};
use openmls_basic_credential::SignatureKeyPair;
use openmls_rust_crypto::OpenMlsRustCrypto;

use super::{identity, ALICE, BOB};
use crate::package::{credential, LIFETIME, MARGIN, SUITE};
use crate::{verify_key_package, wire, Device, DeviceKind, DeviceList, Error, KeyPackageInfo};

const DAY: u64 = 24 * 60 * 60;

struct Player {
    signer: SignatureKeyPair,
    list: DeviceList,
}

impl Player {
    fn new() -> Self {
        let signer = SignatureKeyPair::new(SUITE.signature_algorithm()).unwrap();
        let device = Device::new([1; 16], DeviceKind::Game, signer.public().try_into().unwrap(), 1);
        let list = DeviceList::first(ALICE, 1, identity(1).public(), 1, vec![device]).unwrap();
        Self { signer, list }
    }

    fn package(&self, owner: Credential, lifetime: Lifetime, last_resort: bool) -> Vec<u8> {
        let mut builder = KeyPackage::builder().key_package_lifetime(lifetime);
        if last_resort {
            builder = builder.mark_as_last_resort();
        }
        let owner = CredentialWithKey { credential: owner, signature_key: self.signer.public().into() };
        let bundle = builder.build(SUITE, &OpenMlsRustCrypto::default(), &self.signer, owner).unwrap();
        bundle.key_package().tls_serialize_detached().unwrap()
    }

    fn check(&self, owner: Vec<u8>, lifetime: Lifetime) -> crate::Result<KeyPackageInfo> {
        verify_key_package(&self.package(BasicCredential::new(owner).into(), lifetime, false), &self.list, &[])
    }

    fn owner(&self) -> Vec<u8> {
        credential(&ALICE, &self.list.devices[0].id)
    }
}

fn now() -> u64 {
    wire::now_ms() / 1000
}

fn usual() -> Lifetime {
    Lifetime::init(now() - MARGIN, now() + LIFETIME)
}

pub fn valid() -> (Vec<u8>, DeviceList) {
    let player = Player::new();
    (player.package(BasicCredential::new(player.owner()).into(), usual(), false), player.list)
}

#[test]
fn a_package_says_whose_it_is() {
    let player = Player::new();
    let info = player.check(player.owner(), usual()).unwrap();
    assert_eq!(info.device, player.list.devices[0]);
    assert!(!info.last_resort && info.expires > (now() + LIFETIME - 60) * 1000);
    let last = player.package(BasicCredential::new(player.owner()).into(), usual(), true);
    assert!(verify_key_package(&last, &player.list, &[]).unwrap().last_resort);
}

#[test]
fn only_devices_in_the_list() {
    let (player, other) = (Player::new(), Player::new());
    let package = other.package(BasicCredential::new(other.owner()).into(), usual(), false);
    assert_eq!(verify_key_package(&package, &player.list, &[]), Err(Error::NotTrusted));
    // the name of a listed device with another key
    let package = other.package(BasicCredential::new(player.owner()).into(), usual(), false);
    assert_eq!(verify_key_package(&package, &player.list, &[]), Err(Error::NotTrusted));
    // blocked by the server, but still in the list
    let package = player.package(BasicCredential::new(player.owner()).into(), usual(), false);
    assert_eq!(verify_key_package(&package, &player.list, &[player.list.devices[0].id]), Err(Error::NotTrusted));
}

#[test]
fn the_credential_has_to_fit() {
    let player = Player::new();
    let owner = player.owner();
    let refused = [
        vec![],
        credential(&BOB, &player.list.devices[0].id),
        credential(&ALICE, &[0; 16]),
        owner[..32].to_vec(),
        [owner.as_slice(), &[0]].concat(),
        [&[2], &owner[1..]].concat(),
    ];
    for owner in refused {
        assert_eq!(player.check(owner, usual()), Err(Error::Invalid));
    }
}

#[test]
fn the_lifetime_has_to_fit() {
    let player = Player::new();
    let n = now();
    let refused = [
        ("expired", n - 5 * DAY, n - 60),
        ("not yet", n + 3600, n + 5 * DAY),
        ("too long", n - DAY - 60, n + LIFETIME),
        ("for ever", 0, u64::MAX),
        ("backwards", n + 60, n - 60),
    ];
    for (name, from, until) in refused {
        assert_eq!(player.check(player.owner(), Lifetime::init(from, until)), Err(Error::Invalid), "{name}");
    }
    // a clock of another player that is wrong by some hours
    assert!(player.check(player.owner(), Lifetime::init(n + 5 * 3600 - MARGIN, n + 5 * 3600 + LIFETIME)).is_ok());
}
