use openmls::prelude::{tls_codec::DeserializeBytes, *};
use openmls_rust_crypto::RustCrypto;

use crate::{Account, Device, DeviceId, DeviceList, Error, Result};

/// Bytes of the longest KeyPackage anyone may send.
pub const MAX_KEY_PACKAGE: usize = 4096;
pub(crate) const SUITE: Ciphersuite = Ciphersuite::MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519;
/// Seconds a KeyPackage is valid, from the beginning of the day (UTC) it was made on.
pub(crate) const LIFETIME: u64 = 30 * DAY;
/// Seconds it is valid before it was made, for clocks that are wrong.
pub(crate) const MARGIN: u64 = DAY;
pub(crate) const DAY: u64 = 24 * 60 * 60;

/// A KeyPackage that passed every check.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct KeyPackageInfo {
    pub device: Device,
    pub last_resort: bool,
    /// Milliseconds since 1970
    pub expires: u64,
}

pub(crate) fn credential(account: &Account, device: &DeviceId) -> Vec<u8> {
    [&[1], account.as_slice(), device].concat()
}

/// Checks a KeyPackage from the server: form, both signatures, suite, lifetime, and that its key is the one of a device
/// in this list. The list has to come from [`Trust`](crate::Trust); `blocked` devices count as not there.
pub fn verify_key_package(bytes: &[u8], list: &DeviceList, blocked: &[DeviceId]) -> Result<KeyPackageInfo> {
    Ok(key_package(bytes, list, blocked)?.1)
}

/// The same with the package itself, to put it into a group.
pub(crate) fn key_package(bytes: &[u8], list: &DeviceList, blocked: &[DeviceId]) -> Result<(KeyPackage, KeyPackageInfo)> {
    // before parsing: nothing deep or long ever reaches the parser
    if bytes.len() > MAX_KEY_PACKAGE {
        return Err(Error::Invalid);
    }
    let package = KeyPackageIn::tls_deserialize_exact_bytes(bytes).map_err(|_| Error::Invalid)?;
    let package = package.validate(&RustCrypto::default(), ProtocolVersion::Mls10).map_err(|_| Error::Invalid)?;
    let leaf = package.leaf_node();
    let lifetime = package.life_time();
    let credential = BasicCredential::try_from(leaf.credential().clone()).map_err(|_| Error::Invalid)?;
    let device = list.devices.iter().find(|device| device.key == leaf.signature_key().as_slice()).ok_or(Error::NotTrusted)?;
    if blocked.contains(&device.id) {
        return Err(Error::NotTrusted);
    }
    if package.ciphersuite() != SUITE
        || credential.identity() != self::credential(&list.account, &device.id)
        || lifetime.not_after().saturating_sub(lifetime.not_before()) > LIFETIME + MARGIN
    {
        return Err(Error::Invalid);
    }
    let expires = lifetime.not_after().saturating_mul(1000);
    let info = KeyPackageInfo { device: device.clone(), last_resort: package.last_resort(), expires };
    Ok((package, info))
}
