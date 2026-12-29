//! Plays the launcher for the load test of the game's library (e2ee.yml): makes the databases of an account, the bytes
//! for the standard input and signed lists of two players. `cargo run --example probe -- <folder>`

use std::path::Path;

use lumora_e2ee::*;

const PC: PcId = [7; 16];

fn list(account: Account, identity: &Identity, key: PublicKey) -> Result<(Vec<u8>, Vec<u8>)> {
    let list = DeviceList::first(account, 1, identity.public(), 1, vec![Device::new(PC, DeviceKind::Game, key, 1)])?;
    Ok((list.bytes(), identity.sign_list(&list)?))
}

fn main() -> std::result::Result<(), Box<dyn std::error::Error>> {
    let dir = std::env::args().nth(1).ok_or("folder missing")?;
    let dir = Path::new(&dir);
    std::fs::create_dir_all(dir)?;
    if !self_test() {
        return Err("self test failed".into());
    }
    let (own, friend): (Account, Account) = ([0x11; 16], [0x22; 16]);
    let (game_key, trust_key) = (random_key()?, random_key()?);
    let game = Store::create(&dir.join("game.db"), &game_key, &own)?;
    Trust::create(&dir.join("trust.db"), &trust_key, &own)?;
    std::fs::write(dir.join("stdin.bin"), [b"LE2K\x01", own.as_slice(), game_key.as_slice(), trust_key.as_slice()].concat())?;
    std::fs::write(dir.join("device.key"), game.device().public)?;

    let mut files = vec![("own", list(own, &Identity::create()?, game.device().public)?)];
    // a friend, and the same friend with another identity
    for name in ["friend", "changed"] {
        let device = Identity::create()?.public();
        files.push((name, list(friend, &Identity::create()?, device)?));
    }
    for (name, (list, sig)) in files {
        std::fs::write(dir.join(format!("{name}.list")), list)?;
        std::fs::write(dir.join(format!("{name}.sig")), sig)?;
    }
    Ok(())
}
