//! KeyPackages between this library and Java (`E2eeExchangeTest` with BouncyCastle), in both directions; see e2ee.yml.
//! `cargo run --example exchange -- make <folder>`, then the test in Java, then `... -- check <folder>`

use std::path::Path;

use lumora_e2ee::*;

const ACCOUNT: Account = [0x11; 16];
const PC: PcId = [7; 16];

type Outcome = std::result::Result<(), Box<dyn std::error::Error>>;

fn make(dir: &Path) -> Outcome {
    std::fs::create_dir_all(dir)?;
    let mut store = Store::create(&dir.join("exchange.db"), &random_key()?, &ACCOUNT)?;
    std::fs::write(dir.join("rust.key"), store.device().public)?;
    for (n, package) in store.key_packages(5)?.iter().enumerate() {
        std::fs::write(dir.join(format!("rust-{n}.package")), package)?;
    }
    std::fs::write(dir.join("rust-last.package"), store.last_resort()?)?;
    Ok(())
}

/// `java-*` have to be accepted, `java-last*` as emergency packages, and `bad-*` refused.
fn check(dir: &Path) -> Outcome {
    let key: PublicKey = std::fs::read(dir.join("java.key"))?.as_slice().try_into()?;
    let device = Device::new(PC, DeviceKind::Game, key, 1);
    let list = DeviceList::first(ACCOUNT, 1, Identity::create()?.public(), 1, vec![device.clone()])?;
    let (mut good, mut bad) = (0, 0);
    for file in std::fs::read_dir(dir)? {
        let path = file?.path();
        let name = path.file_name().unwrap_or_default().to_string_lossy().into_owned();
        if !name.ends_with(".package") || name.starts_with("rust-") {
            continue;
        }
        let bytes = std::fs::read(&path)?;
        let result = verify_key_package(&bytes, &list, &[]);
        if name.starts_with("bad-") {
            if result.is_ok() {
                return Err(format!("{name} was accepted").into());
            }
            bad += 1;
        } else {
            let info = result.map_err(|e| format!("{name} was refused: {e:?}"))?;
            if info.device != device || info.last_resort != name.starts_with("java-last") {
                return Err(format!("{name} is read as something else").into());
            }
            if verify_key_package(&bytes, &list, &[device.id]).is_ok() {
                return Err(format!("{name} of a blocked device was accepted").into());
            }
            good += 1;
        }
    }
    println!("{good} packages accepted, {bad} refused");
    if good < 5 || bad < 5 { Err("the test in Java did not run".into()) } else { Ok(()) }
}

fn main() -> Outcome {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.iter().map(String::as_str).collect::<Vec<_>>()[..] {
        ["make", dir] => make(Path::new(dir)),
        ["check", dir] => check(Path::new(dir)),
        _ => Err("make or check, and a folder".into()),
    }
}
