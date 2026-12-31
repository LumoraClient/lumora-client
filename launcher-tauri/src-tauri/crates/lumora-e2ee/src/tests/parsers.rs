//! Whatever arrives: an error or exactly what was meant, never a panic.

use super::*;

/// Random, but the same on every run: a failure can be repeated.
struct Random(u64);

impl Random {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }

    fn below(&mut self, n: usize) -> usize {
        (self.next() % n as u64) as usize
    }

    fn bytes(&mut self, max: usize) -> Vec<u8> {
        (0..self.below(max + 1)).map(|_| self.next() as u8).collect()
    }

    /// Something close to valid: bits flipped, parts cut out, doubled or replaced.
    fn damage(&mut self, good: &[u8]) -> Vec<u8> {
        let mut out = good.to_vec();
        for _ in 0..1 + self.below(4) {
            if out.is_empty() {
                break;
            }
            let (at, len) = (self.below(out.len()), 1 + self.below(40));
            let end = (at + len).min(out.len());
            match self.below(5) {
                0 => out[at] ^= 1 << self.below(8),
                1 => out[at] = [0, 1, 0x3f, 0x40, 0x7f, 0x80, 0xbf, 0xff][self.below(8)],
                2 => drop(out.drain(at..end)),
                3 => out.extend_from_within(at..end),
                _ => {
                    let new = self.bytes(40);
                    out.splice(at..end, new);
                }
            }
        }
        out
    }
}

#[test]
fn messages() {
    let mut random = Random(0x9e37_79b9_7f4a_7c15);
    let good = Content::Text(Text {
        text: "Hallo Welt, wie geht es dir?".into(),
        quote: Some([1; 16]),
        forwarded: true,
        files: vec![seal_file("notiz.txt", vec![7; 100]).unwrap().file],
        link: Some(Page { url: "https://example.com/".into(), title: "Beispiel".into(), description: "Text".into() }),
        ..Text::default()
    });
    let good = good.bytes(&[2; 16]).unwrap();
    for round in 0..20_000 {
        let bytes = if round % 2 == 0 { random.bytes(200) } else { random.damage(&good) };
        let _ = Content::parse(&bytes);
    }
}

#[test]
fn lists() {
    let mut random = Random(0x1234_5678_9abc_def1);
    let good = data(ALICE, &identity(1), 1, 3, &[1, 2, 3, 4]);
    for round in 0..20_000 {
        let bytes = if round % 2 == 0 { random.bytes(MAX_LIST + 40) } else { random.damage(&good.list) };
        if let Ok(list) = DeviceList::parse(&bytes) {
            assert_eq!(list.bytes(), bytes);
            assert_eq!(list.verify(&good.sig, &ALICE).is_ok(), bytes == good.list);
        }
    }
}

#[test]
fn recovery_keys_and_blobs() {
    let mut random = Random(0x0dd0_0dd0_1357_2468);
    let (key, own) = (RecoveryKey::create().unwrap(), identity(1));
    let text = key.text();
    let blob = key.seal(&ALICE, 1, &own).unwrap();
    for _ in 0..20_000 {
        let typed = String::from_utf8_lossy(&random.damage(text.as_bytes())).into_owned();
        if let Ok(parsed) = RecoveryKey::parse(&typed) {
            let plain: String = typed.chars().filter(|c| !c.is_whitespace()).collect();
            assert!(plain.eq_ignore_ascii_case(&parsed.text()));
        }
        let _ = RecoveryKey::parse(&String::from_utf8_lossy(&random.bytes(300)));
        let damaged = random.damage(&blob);
        assert_eq!(key.open(&ALICE, 1, &own.public(), &damaged).is_ok(), damaged == blob);
    }
}

#[test]
fn typed_codes() {
    let mut random = Random(0x7777_1111_3333_5555);
    let request = ApprovalRequest::new(&ALICE, &[2; 32], &[3; 16], &[4; 32], &[5; 32]).unwrap();
    let code = request.code();
    for _ in 0..20_000 {
        let typed = String::from_utf8_lossy(&random.damage(code.as_bytes())).into_owned();
        // whoever is right typed at least these letters
        if approval::matches(&typed, &code) {
            assert!(typed.chars().filter(|c| c.is_ascii_alphanumeric()).count() == 16);
        }
        assert!(!approval::matches(&String::from_utf8_lossy(&random.bytes(60)), &code));
    }
}

#[test]
fn signatures() {
    let mut random = Random(0x2468_1357_9bdf_ace1);
    let own = identity(1);
    let good = data(ALICE, &own, 1, 1, &[1]);
    for _ in 0..2_000 {
        let damaged = random.damage(&good.sig);
        assert_eq!(verify_signature(&own.public(), "DeviceList", &good.list, &damaged).is_ok(), damaged == good.sig);
        let key = random.damage(&own.public());
        if let Ok(key) = <PublicKey>::try_from(key) {
            assert_eq!(verify_signature(&key, "DeviceList", &good.list, &good.sig).is_ok(), key == own.public());
        }
    }
}

#[test]
fn key_packages() {
    let mut random = Random(0x5a5a_a5a5_1234_4321);
    let (good, list) = packages::valid();
    assert!(verify_key_package(&good, &list, &[]).is_ok());
    for n in 0..good.len() {
        assert!(verify_key_package(&good[..n], &list, &[]).is_err());
        let mut damaged = good.clone();
        damaged[n] ^= 1 << (n % 8);
        assert!(verify_key_package(&damaged, &list, &[]).is_err(), "byte {n}");
    }
    for round in 0..10_000 {
        let bytes = if round % 4 == 0 { random.bytes(MAX_KEY_PACKAGE + 10) } else { random.damage(&good) };
        assert_eq!(verify_key_package(&bytes, &list, &[]).is_ok(), bytes == good);
    }
    // long lists inside of lists, as deep as they fit
    for byte in [0, 1, 0x40, 0x7f, 0x80, 0xbf, 0xff] {
        assert!(verify_key_package(&[byte; MAX_KEY_PACKAGE], &list, &[]).is_err());
    }
}

/// Everybody can send a picture.
#[test]
fn pictures() {
    let mut random = Random(0x7777_1234_abcd_0001);
    let good: [&[u8]; 4] = [
        b"\x89PNG\r\n\x1a\n\0\0\0\x0dIHDR\0\0\0\x03\0\0\0\x02\x08\x06\0\0\0crc!\0\0\0\x02IDATxycrc!\0\0\0\0IENDcrc!",
        b"\xff\xd8\xff\xe1\0\x22Exif\0\0MM\0\x2a\0\0\0\x08\0\x01\x01\x12\0\x03\0\0\0\x01\0\x06\0\0\0\0\0\0\xff\xc0\0\x0b\x08\0\x14\0\x1e\x01\x01\x11\0\xff\xda\0\x08\x01\x01\0\0\x3f\0pix\xff\xd9",
        b"GIF89a\x05\0\x04\0\x80\0\0abcdef\x21\xf9\x04\0\x0a\0\0\0\x2c\0\0\0\0\x05\0\x04\0\0\x02\x02\x4c\x01\0\x3b",
        b"RIFF\x14\0\0\0WEBPVP8L\x07\0\0\0\x2f\x09\x80\x01\0\x01\x02\0",
    ];
    for data in good {
        assert!(crate::picture::clean(FileKind::of(data), data).is_some());
    }
    for round in 0..40_000 {
        let start = good[round % 4];
        let bytes = random.damage(start);
        if let Some(clean) = crate::picture::clean(FileKind::of(start), &bytes) {
            let again = crate::picture::clean(FileKind::of(start), &clean.data).expect("it was fine before");
            assert!(again.data == clean.data);
        }
    }
}
