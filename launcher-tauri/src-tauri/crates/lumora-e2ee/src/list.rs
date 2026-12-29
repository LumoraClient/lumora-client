use crate::wire::{device_id, verify_signature, Reader};
use crate::{Account, DeviceId, Error, PcId, PublicKey, Result};

pub const MAX_PCS: usize = 4;
pub const MAX_DEVICES: usize = 2 * MAX_PCS;
const HEAD: usize = 1 + 16 + 4 + 32 + 8 + 8 + 1;
const ENTRY: usize = 16 + 16 + 1 + 32 + 8;
/// Bytes of the longest list.
pub const MAX_LIST: usize = HEAD + MAX_DEVICES * ENTRY;
pub(crate) const LABEL: &str = "DeviceList";

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum DeviceKind {
    Launcher = 1,
    Game = 2,
}

impl TryFrom<u8> for DeviceKind {
    type Error = Error;

    fn try_from(value: u8) -> Result<Self> {
        match value {
            1 => Ok(DeviceKind::Launcher),
            2 => Ok(DeviceKind::Game),
            _ => Err(Error::Invalid),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Device {
    pub id: DeviceId,
    pub pc: PcId,
    pub kind: DeviceKind,
    pub key: PublicKey,
    /// Milliseconds since 1970
    pub since: u64,
}

impl Device {
    pub fn new(pc: PcId, kind: DeviceKind, key: PublicKey, since: u64) -> Self {
        Device { id: device_id(&key), pc, kind, key, since }
    }
}

/// Every device of an account, signed as a whole by its identity.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DeviceList {
    pub account: Account,
    /// Counts the identities of the account.
    pub generation: u32,
    pub identity: PublicKey,
    /// Counts the lists of this identity.
    pub number: u64,
    /// Milliseconds since 1970
    pub time: u64,
    pub devices: Vec<Device>,
}

impl DeviceList {
    /// The first list of an identity.
    pub fn first(account: Account, generation: u32, identity: PublicKey, time: u64, devices: Vec<Device>) -> Result<Self> {
        Self { account, generation, identity, number: 1, time, devices }.checked()
    }

    /// The list after this one, with exactly these devices.
    pub fn next(&self, time: u64, devices: Vec<Device>) -> Result<Self> {
        Self { number: self.number.checked_add(1).ok_or(Error::Invalid)?, time, devices, ..*self }.checked()
    }

    fn checked(mut self) -> Result<Self> {
        self.devices.sort_by_key(|device| device.id);
        if self.devices.len() > MAX_DEVICES {
            return Err(Error::Invalid);
        }
        // one place for all rules: what is made here must also be readable
        Self::parse(&self.bytes())
    }

    /// Accepts exactly what [`bytes`](Self::bytes) writes.
    pub fn parse(bytes: &[u8]) -> Result<Self> {
        if bytes.len() > MAX_LIST {
            return Err(Error::Invalid);
        }
        let mut reader = Reader(bytes);
        if reader.u8()? != 1 {
            return Err(Error::Invalid);
        }
        let account = reader.take()?;
        let generation = reader.u32()?;
        let identity = reader.take()?;
        let number = reader.u64()?;
        let time = reader.u64()?;
        let count = usize::from(reader.u8()?);
        if generation == 0 || number == 0 || !(1..=MAX_DEVICES).contains(&count) {
            return Err(Error::Invalid);
        }
        let mut devices: Vec<Device> = Vec::with_capacity(count);
        for _ in 0..count {
            let id = reader.take()?;
            let pc = reader.take()?;
            let kind = DeviceKind::try_from(reader.u8()?)?;
            let device = Device::new(pc, kind, reader.take()?, reader.u64()?);
            let ordered = devices.last().is_none_or(|last| last.id < id);
            if device.id != id || !ordered || devices.iter().any(|d| d.pc == pc && d.kind == kind) {
                return Err(Error::Invalid);
            }
            devices.push(device);
        }
        reader.end()?;
        let mut pcs: Vec<PcId> = devices.iter().map(|device| device.pc).collect();
        pcs.sort_unstable();
        pcs.dedup();
        if pcs.len() > MAX_PCS {
            return Err(Error::Invalid);
        }
        Ok(Self { account, generation, identity, number, time, devices })
    }

    pub fn bytes(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(HEAD + self.devices.len() * ENTRY);
        out.push(1);
        out.extend_from_slice(&self.account);
        out.extend_from_slice(&self.generation.to_be_bytes());
        out.extend_from_slice(&self.identity);
        out.extend_from_slice(&self.number.to_be_bytes());
        out.extend_from_slice(&self.time.to_be_bytes());
        out.push(self.devices.len() as u8);
        for device in &self.devices {
            out.extend_from_slice(&device.id);
            out.extend_from_slice(&device.pc);
            out.push(device.kind as u8);
            out.extend_from_slice(&device.key);
            out.extend_from_slice(&device.since.to_be_bytes());
        }
        out
    }

    /// Belongs to this account and is signed by the identity in it. Whether that identity is the right one, only
    /// [`Trust`](crate::Trust) knows.
    pub fn verify(&self, signature: &[u8], account: &Account) -> Result<()> {
        if self.account != *account {
            return Err(Error::Invalid);
        }
        verify_signature(&self.identity, LABEL, &self.bytes(), signature)
    }

    pub fn device(&self, id: &DeviceId) -> Option<&Device> {
        self.devices.iter().find(|device| device.id == *id)
    }
}
