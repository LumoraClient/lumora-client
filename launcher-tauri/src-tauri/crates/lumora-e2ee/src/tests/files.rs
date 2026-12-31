//! Files and pictures: what leaves this computer, and what is taken from others.

use super::*;
use crate::content::Parsed;

fn chunk(kind: &[u8; 4], body: &[u8]) -> Vec<u8> {
    // nobody here looks at the checksum
    [&(body.len() as u32).to_be_bytes()[..], kind, body, &[0; 4]].concat()
}

fn png(width: u32, height: u32) -> Vec<u8> {
    let header = [&width.to_be_bytes()[..], &height.to_be_bytes(), &[8, 6, 0, 0, 0]].concat();
    [
        b"\x89PNG\r\n\x1a\n".to_vec(),
        chunk(b"IHDR", &header),
        chunk(b"tEXt", b"Author\0SECRET"),
        chunk(b"eXIf", b"MM SECRET"),
        chunk(b"IDAT", b"pixels"),
        chunk(b"tIME", b"SECRET."),
        chunk(b"IEND", b""),
        b"SECRET behind the end".to_vec(),
    ]
    .concat()
}

fn segment(marker: u8, body: &[u8]) -> Vec<u8> {
    [&[0xff, marker], &(body.len() as u16 + 2).to_be_bytes()[..], body].concat()
}

/// `turned`: the camera was held upright.
fn jpeg(turned: bool) -> Vec<u8> {
    let way = if turned { 6 } else { 1 };
    let exif = [&b"Exif\0\0II\x2a\0\x08\0\0\0\x02\0\x0f\x01\x02\0\x07\0\0\0SECR\x12\x01\x03\0\x01\0\0\0"[..], &[way, 0, 0, 0], b"\0\0\0\0SECRET"].concat();
    [
        vec![0xff, 0xd8],
        segment(0xe0, b"JFIF\0\x01\x02\0\0\x01\0\x01\x01\x01SEC"),
        segment(0xe1, &exif),
        segment(0xe1, b"http://ns.adobe.com/xap/1.0/\0SECRET"),
        segment(0xed, b"Photoshop 3.0\0SECRET"),
        segment(0xfe, b"SECRET"),
        segment(0xdb, &[0; 65]),
        segment(0xc0, &[8, 0, 20, 0, 30, 1, 1, 0x11, 0]),
        segment(0xda, &[1, 1, 0, 0, 63, 0]),
        b"pix\xff\x00els\xff\xd0more".to_vec(),
        vec![0xff, 0xd9],
        b"SECRET film".to_vec(),
    ]
    .concat()
}

fn gif() -> Vec<u8> {
    [
        &b"GIF89a\x05\0\x04\0\x80\0\0abcdef"[..],
        b"\x21\xff\x0bNETSCAPE2.0\x03\x01\0\0\0",
        b"\x21\xfe\x06SECRET\0",
        b"\x21\xff\x0bXMP DataXMP\x06SECRET\0",
        b"\x21\xf9\x04\0\x0a\0\0\0",
        b"\x2c\0\0\0\0\x05\0\x04\0\0\x02\x02\x4c\x01\0",
        b"\x3bSECRET",
    ]
    .concat()
}

fn webp() -> Vec<u8> {
    let part = |kind: &[u8; 4], body: &[u8]| [kind, &(body.len() as u32).to_le_bytes()[..], body, &vec![0; body.len() % 2]].concat();
    let parts = [
        &b"WEBP"[..],
        &part(b"VP8X", &[0x0c, 0, 0, 0, 9, 0, 0, 6, 0, 0]),
        &part(b"VP8L", &[0x2f, 9, 0x80, 1, 0, 1, 2]),
        &part(b"EXIF", b"SECRET1"),
        &part(b"XMP ", b"SECRET"),
    ]
    .concat();
    [b"RIFF", &(parts.len() as u32).to_le_bytes()[..], &parts, b"SECRET"].concat()
}

fn contains(data: &[u8], part: &[u8]) -> bool {
    data.windows(part.len()).any(|window| window == part)
}

#[test]
fn pictures_lose_what_is_written_about_them() {
    for (name, data, kind, size) in [
        ("png", png(3, 2), FileKind::Png, (3, 2)),
        ("jpeg", jpeg(false), FileKind::Jpeg, (30, 20)),
        ("turned jpeg", jpeg(true), FileKind::Jpeg, (20, 30)),
        ("gif", gif(), FileKind::Gif, (5, 4)),
        ("webp", webp(), FileKind::Webp, (10, 7)),
    ] {
        assert!(contains(&data, b"SEC"), "{name}");
        let sealed = seal_file("bild", data).unwrap();
        assert_eq!((sealed.file.kind, (sealed.file.width, sealed.file.height)), (kind, size), "{name}");
        let clean = open_file(&sealed.file, &sealed.data).unwrap();
        assert!(!contains(&clean, b"SEC"), "{name}: {:?}", String::from_utf8_lossy(&clean));
        // clean already: nothing changes any more
        assert!(open_picture(&sealed.file, &sealed.data).unwrap() == *clean, "{name}");
    }
    let upright = seal_file("bild", jpeg(true)).unwrap();
    let upright = open_file(&upright.file, &upright.data).unwrap();
    assert!(contains(&upright, b"Exif\0\0MM") && contains(&upright, b"pix\xff\x00els\xff\xd0more\xff\xd9"));
    let sealed = seal_file("bild", gif()).unwrap();
    assert!(contains(&open_file(&sealed.file, &sealed.data).unwrap(), b"NETSCAPE2.0"), "it still moves");
}

#[test]
fn damaged_or_huge_pictures_are_refused() {
    for data in [png(3, 2), jpeg(true), gif(), webp()] {
        let clean = seal_file("bild", data.clone()).unwrap().file.size as usize;
        assert!(seal_file("bild", data[..clean / 2].to_vec()).is_err());
    }
    assert!(seal_file("bild", png(MAX_SIDE + 1, 1)).is_err());
    assert!(seal_file("bild", png(MAX_SIDE, MAX_SIDE)).is_err(), "too many pixels");
    assert!(seal_file("bild", png(0, 5)).is_err());
}

#[test]
fn only_the_receiver_can_open_a_file() {
    let data = b"Hallo Welt".repeat(1000);
    let sealed = seal_file("notiz.txt", data.clone()).unwrap();
    assert!(sealed.file.kind == FileKind::File && sealed.file.size == 10_000 && !contains(&sealed.data, b"Hallo"));
    assert!(*open_file(&sealed.file, &sealed.data).unwrap() == data);
    // the same file twice looks different
    assert!(seal_file("notiz.txt", data).unwrap().data != sealed.data);
    let mut wrong = sealed.data.clone();
    wrong[5] ^= 1;
    assert!(open_file(&sealed.file, &wrong).is_err());
    assert!(open_file(&sealed.file, &sealed.data[1..]).is_err());
    let mut other = sealed.file.clone();
    other.key[0] ^= 1;
    assert!(open_file(&other, &sealed.data).is_err());
    let mut longer = sealed.file.clone();
    longer.size += 1;
    // filled up to the same size: then there is only a zero more
    assert!(open_file(&longer, &sealed.data).is_ok_and(|data| data.last() == Some(&0)));
    assert!(open_picture(&sealed.file, &sealed.data).is_err(), "no picture");
}

#[test]
fn the_server_does_not_learn_the_size() {
    for size in [1, 511, 512, 513, 10_000, 1_000_000, 3_333_333, MAX_FILE] {
        let sealed = sealed_size(size) - 16;
        assert!(sealed >= size && (size < 512 || sealed as f64 <= size as f64 * 1.12), "{size}: {sealed}");
        assert_eq!(sealed_size(sealed), sealed + 16, "filled up already");
    }
    assert_eq!((sealed_size(1), sealed_size(512)), (528, 528));
    assert!(seal_file("leer", vec![]).is_err() && seal_file("riesig", vec![0; MAX_FILE + 1]).is_err());
}

#[test]
fn names_are_only_names() {
    for (dirty, expected) in [
        ("Foto.png", "Foto.png"),
        ("../../etc/passwd", "_.._etc_passwd"),
        ("C:\\Windows\\x.dll", "C__Windows_x.dll"),
        ("  . ", "file"),
        ("", "file"),
        ("CON", "_CON"),
        ("nul.txt", "_nul.txt"),
        ("com1.log", "_com1.log"),
        ("Comic.txt", "Comic.txt"),
        ("a\nb\0c.txt.", "a bc.txt"),
        ("harmlos\u{202e}gnp.exe", "harmlosgnp.exe"),
    ] {
        assert_eq!(file_name(dirty), expected, "{dirty:?}");
    }
    let long = file_name(&("ü".repeat(400) + ".tar.gz"));
    assert!(long.chars().count() == MAX_FILE_NAME && long.ends_with("ü.gz"));
    assert_eq!(file_name(&long), long);
}

#[test]
fn a_message_with_files_and_a_link() {
    let file = |n: u8| FileRef { id: [n; 16], ..seal_file(&"ü".repeat(MAX_FILE_NAME), png(3, 2)).unwrap().file };
    let link = Page { url: "https://example.com/a?b=c".into(), title: "Titel".into(), description: "Ein Text\nüber zwei Zeilen".into() };
    let words = Text { files: (0..MAX_FILES as u8).map(file).collect(), link: Some(link.clone()), ..Text::default() };
    // the longest one there can be
    let most = Text {
        text: "\u{1f600}".repeat(MAX_TEXT),
        quote: Some([1; 16]),
        mentions: vec![BOB; MAX_MENTIONS],
        files: words.files.iter().map(|file| FileRef { name: "\u{1f600}".repeat(MAX_FILE_NAME), ..file.clone() }).collect(),
        link: Some(Page { url: format!("https://example.com/{}", "x".repeat(MAX_ADDRESS - 20)), title: "\u{1f600}".repeat(MAX_TITLE), description: "\u{1f600}".repeat(MAX_DESCRIPTION) }),
        ..Text::default()
    };
    for words in [words.clone(), most] {
        let Ok(Content::Text(checked)) = Content::Text(words).checked() else { panic!("fine") };
        let bytes = Content::Text(checked.clone()).bytes(&[7; 16]).unwrap();
        assert!(matches!(Content::parse(&bytes), Ok(Parsed::Known(_, Content::Text(read))) if read == checked));
        assert!(Content::parse(&bytes[..bytes.len() - 1]).is_err());
    }
    let shown = serde_json::to_string(&words.files[0]).unwrap();
    assert!(!shown.contains("key") && !shown.contains("hash"), "{shown}");
    assert!(FileRef::from_json(&words.files[0].json()).unwrap() == words.files[0]);

    let refused = |text: Text| Content::Text(text).checked().is_err();
    assert!(refused(Text { files: vec![file(1); MAX_FILES + 1], ..Text::default() }));
    assert!(refused(Text { link: Some(link.clone()), ..Text::default() }), "no words at all");
    for url in ["ftp://example.com/", "https://", "https://bank.de@böse.de/", "https://bank.de@evil.de/", "javascript:alert(1)", "https://a b/", "https://a/\"<x>"] {
        assert!(refused(Text { text: "x".into(), link: Some(Page { url: url.into(), ..link.clone() }), ..Text::default() }), "{url}");
    }
}
