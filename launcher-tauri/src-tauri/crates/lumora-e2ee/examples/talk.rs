//! One device of a player for `E2eeTalkTest`: the test has the connection to the real server, this has the keys and does
//! what a client does with them. One JSON command per line in, one answer per line out; see e2ee.yml.
//! `cargo run --example talk -- <empty folder> <account> <pc>`

use std::io::{BufRead, Write};
use std::path::Path;
use std::time::Instant;

use base64::prelude::{Engine, BASE64_STANDARD as B64};
use lumora_e2ee::*;
use serde_json::{json, Value};

type Outcome<T> = std::result::Result<T, Box<dyn std::error::Error>>;

fn blob(command: &Value, key: &str) -> Outcome<Vec<u8>> {
    Ok(B64.decode(command[key].as_str().ok_or(key.to_string())?)?)
}

fn id(text: &str) -> Outcome<[u8; 16]> {
    Ok(hex::decode(text)?.as_slice().try_into()?)
}

fn main() -> Outcome<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let [dir, account, pc] = &args[..] else { return Err("a folder, an account and a PC".into()) };
    let (dir, account, pc) = (Path::new(dir), id(account)?, id(pc)?);
    let (store_key, trust_key) = (random_key()?, random_key()?);
    let mut store = Store::create(&dir.join("game.db"), &store_key, &account)?;
    let mut trust = Trust::create(&dir.join("trust.db"), &trust_key, &account)?;
    let mut courier = Courier::new();
    let packages: Vec<String> = store.key_packages(5)?.iter().map(|package| B64.encode(package)).collect();
    let hello = json!({"key": B64.encode(store.device().public), "packages": packages, "lastResort": B64.encode(store.last_resort()?)});

    let started = Instant::now();
    let mut out = std::io::stdout().lock();
    writeln!(out, "{hello}")?;
    out.flush()?;
    for line in std::io::stdin().lock().lines() {
        let mut command: Value = serde_json::from_str(&line?)?;
        let now = started.elapsed().as_millis() as u64 + 1;
        let answer = match command["do"].as_str().unwrap_or_default() {
            "DeviceHello" => json!({"sig": B64.encode(store.sign_hello(&blob(&command, "challenge")?.as_slice().try_into()?)?)}),
            "DeviceRegister" => {
                let challenge = blob(&command, "challenge")?.as_slice().try_into()?;
                json!({"sig": B64.encode(store.sign_register(&pc, DeviceKind::Game, &challenge)?)})
            }
            // what the server shows as the identity of a player
            "identity" => {
                let data = IdentityData { list: blob(&command, "list")?, sig: blob(&command, "sig")?, blocked: vec![] };
                trust.check(&id(command["uuid"].as_str().unwrap_or_default())?, &data)?;
                command["do"] = "trusted".into();
                run(&mut courier, &mut store, &trust, &command, now)?
            }
            "seal" => {
                let sealed = seal_file(command["name"].as_str().unwrap_or_default(), blob(&command, "data")?)?;
                json!({"file": sealed.file.json(), "data": B64.encode(&sealed.data)})
            }
            "unseal" => json!({"data": B64.encode(&*open_file(&FileRef::from_json(&command["file"])?, &blob(&command, "data")?)?)}),
            // as after the end of the program: what is not on the disk is gone
            "reopen" => {
                drop((store, trust));
                store = Store::open(&dir.join("game.db"), &store_key, &account)?;
                trust = Trust::open(&dir.join("trust.db"), &trust_key, &account)?;
                courier = Courier::new();
                json!({})
            }
            _ => run(&mut courier, &mut store, &trust, &command, now)?,
        };
        writeln!(out, "{answer}")?;
        out.flush()?;
    }
    Ok(())
}
