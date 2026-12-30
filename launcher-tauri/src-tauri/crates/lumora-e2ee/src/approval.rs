//! A new PC joins an account: it shows a code, the player types it on a PC that has the identity.
//!
//! The code has 80 bits. That is enough only while nobody else chooses what goes into it on both sides: a server that
//! could would find two sets of keys with the same code after about 2^40 tries. So the random part always comes from
//! the new PC, after the identity is fixed. The two types here leave no other way.

use subtle::ConstantTimeEq;
use zeroize::Zeroizing;

use crate::wire::{first, hash, random};
use crate::{Account, Device, DeviceId, DeviceKind, DeviceList, Error, Identity, PcId, PublicKey, Result};

/// Wrong codes until a request is dead.
const ATTEMPTS: u8 = 5;
/// Crockford: no I, L, O and U
const ALPHABET: &[u8; 32] = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const LENGTH: usize = 16;

/// The new PC. If the identity of the account changes while it waits, it has to begin again with a new request.
pub struct ApprovalRequest(Joining);

/// Everything the code covers.
struct Joining {
    account: Account,
    identity: PublicKey,
    pc: PcId,
    launcher_key: PublicKey,
    game_key: PublicKey,
    nonce: [u8; 32],
}

impl ApprovalRequest {
    /// `identity` is what the server says now; whether it is the right one, the code shows.
    pub fn new(account: &Account, identity: &PublicKey, pc: &PcId, launcher_key: &PublicKey, game_key: &PublicKey) -> Result<Self> {
        Ok(Self(Joining {
            account: *account,
            identity: *identity,
            pc: *pc,
            launcher_key: *launcher_key,
            game_key: *game_key,
            nonce: random()?,
        }))
    }

    #[cfg(test)]
    pub(crate) fn with_nonce(mut self, nonce: [u8; 32]) -> Self {
        self.0.nonce = nonce;
        self
    }

    /// For `device.register`. One that the server sends back is never used.
    pub fn nonce(&self) -> &[u8; 32] {
        &self.0.nonce
    }

    pub fn identity(&self) -> &PublicKey {
        &self.0.identity
    }

    /// `XXXX-XXXX-XXXX-XXXX`, to show to the player.
    pub fn code(&self) -> String {
        self.0.code()
    }

    /// The list after the approval: only from exactly this identity and with exactly the keys of this PC.
    pub fn accept(&self, list: &[u8], signature: &[u8]) -> Result<DeviceList> {
        let list = DeviceList::parse(list)?;
        list.verify(signature, &self.0.account)?;
        let ours = [(DeviceKind::Launcher, self.0.launcher_key), (DeviceKind::Game, self.0.game_key)];
        let complete = ours.iter().all(|(kind, key)| list.devices.iter().any(|d| d.pc == self.0.pc && d.kind == *kind && d.key == *key));
        if list.identity == self.0.identity && complete { Ok(list) } else { Err(Error::NotTrusted) }
    }
}

/// The waiting PC as the server describes it, on a PC that has the identity. Keep it as long as the request is the same:
/// it counts the wrong codes.
pub struct PendingPc {
    pc: PcId,
    launcher_key: PublicKey,
    game_key: PublicKey,
    nonce: [u8; 32],
    attempts: u8,
}

impl PendingPc {
    pub fn new(pc: &PcId, launcher_key: &PublicKey, game_key: &PublicKey, nonce: &[u8; 32]) -> Self {
        Self { pc: *pc, launcher_key: *launcher_key, game_key: *game_key, nonce: *nonce, attempts: ATTEMPTS }
    }

    /// 0: reject the PC.
    pub fn attempts_left(&self) -> u8 {
        self.attempts
    }

    /// Signs the next list with the waiting PC in it, if the player typed its code. `list` is the current one of the own
    /// account, `blocked` devices are left out of the next: show the player first which ones. `own` is the device that
    /// approves. The server alone says what is blocked, so it is `Invalid` if that is the PC of `own`: nobody signs
    /// himself away. `NotTrusted`: wrong code or too many of them.
    #[allow(clippy::too_many_arguments)]
    pub fn approve(
        &mut self,
        typed: &str,
        identity: &Identity,
        list: &DeviceList,
        own: &DeviceId,
        blocked: &[DeviceId],
        time: u64,
    ) -> Result<(DeviceList, Vec<u8>)> {
        if self.attempts == 0 {
            return Err(Error::NotTrusted);
        }
        // the account and the identity are the own ones, never what the server says about the waiting PC
        let joining = Joining {
            account: list.account,
            identity: identity.public(),
            pc: self.pc,
            launcher_key: self.launcher_key,
            game_key: self.game_key,
            nonce: self.nonce,
        };
        let here = list.device(own).map(|device| device.pc);
        let own_blocked = blocked.iter().any(|id| id == own || here.is_some() && list.device(id).map(|device| device.pc) == here);
        if list.identity != joining.identity || own_blocked {
            return Err(Error::Invalid);
        }
        if !matches(typed, &joining.code()) {
            self.attempts -= 1;
            return Err(Error::NotTrusted);
        }
        let mut devices: Vec<Device> = list.devices.iter().filter(|device| !blocked.contains(&device.id)).cloned().collect();
        devices.push(Device::new(self.pc, DeviceKind::Launcher, self.launcher_key, time));
        devices.push(Device::new(self.pc, DeviceKind::Game, self.game_key, time));
        let next = list.next(time, devices)?;
        let signature = identity.sign_list(&next)?;
        Ok((next, signature))
    }
}

impl Joining {
    fn code(&self) -> String {
        let content = [self.account.as_slice(), &self.identity, &self.pc, &self.launcher_key, &self.game_key, &self.nonce].concat();
        let bytes: [u8; 10] = first(&hash("ApprovalCode", &content));
        let bits = bytes.iter().fold(0u128, |bits, byte| bits << 8 | u128::from(*byte));
        let mut code = String::with_capacity(LENGTH + 3);
        for i in 0..LENGTH {
            if i > 0 && i % 4 == 0 {
                code.push('-');
            }
            code.push(ALPHABET[(bits >> (5 * (LENGTH - 1 - i)) & 31) as usize] as char);
        }
        code
    }
}

/// Small letters, dashes and spaces do not matter, O is 0, I and L are 1.
pub(crate) fn matches(typed: &str, code: &str) -> bool {
    match (normal(typed), normal(code)) {
        (Some(typed), Some(code)) => bool::from(typed.as_slice().ct_eq(code.as_slice())),
        _ => false,
    }
}

fn normal(text: &str) -> Option<Zeroizing<[u8; LENGTH]>> {
    let mut out = Zeroizing::new([0; LENGTH]);
    let mut n = 0;
    for c in text.chars().filter(|c| *c != '-' && !c.is_whitespace()) {
        let c = match c.to_ascii_uppercase() {
            'O' => '0',
            'I' | 'L' => '1',
            c => c,
        };
        let symbol = ALPHABET.iter().position(|a| *a as char == c)?;
        *out.get_mut(n)? = symbol as u8;
        n += 1;
    }
    (n == LENGTH).then_some(out)
}
