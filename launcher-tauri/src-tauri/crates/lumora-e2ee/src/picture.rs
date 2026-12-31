//! Pictures without what a camera or a program wrote about them: the place, the device, names, thumbnails. Only the parts
//! that are needed to show the picture stay, everything unknown goes. The picture itself is not decoded and not changed.

use serde::{Deserialize, Serialize};

/// Pixels of a side, and of all together: a small file can hold a picture that fills the memory.
pub const MAX_SIDE: u32 = 16_384;
pub const MAX_PIXELS: u64 = 50_000_000;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum FileKind {
    #[default]
    File,
    Png,
    Jpeg,
    Gif,
    Webp,
}

impl FileKind {
    pub(crate) const ALL: [FileKind; 5] = [FileKind::File, FileKind::Png, FileKind::Jpeg, FileKind::Gif, FileKind::Webp];

    /// From the first bytes, never from the name.
    pub fn of(data: &[u8]) -> Self {
        match data {
            [0x89, b'P', b'N', b'G', b'\r', b'\n', 0x1a, b'\n', ..] => Self::Png,
            [0xff, 0xd8, 0xff, ..] => Self::Jpeg,
            [b'G', b'I', b'F', b'8', b'7' | b'9', b'a', ..] => Self::Gif,
            [b'R', b'I', b'F', b'F', _, _, _, _, b'W', b'E', b'B', b'P', ..] => Self::Webp,
            _ => Self::File,
        }
    }
}

pub(crate) struct Picture {
    pub width: u16,
    pub height: u16,
    pub data: Vec<u8>,
}

/// None if it is damaged or too large.
pub(crate) fn clean(kind: FileKind, data: &[u8]) -> Option<Picture> {
    let (width, height, data) = match kind {
        FileKind::File => None,
        FileKind::Png => png(data),
        FileKind::Jpeg => jpeg(data),
        FileKind::Gif => gif(data),
        FileKind::Webp => webp(data),
    }?;
    let fits = (1..=MAX_SIDE).contains(&width) && (1..=MAX_SIDE).contains(&height) && u64::from(width) * u64::from(height) <= MAX_PIXELS;
    fits.then_some(Picture { width: width as u16, height: height as u16, data })
}

/// Bytes that are read one after the other; nothing is ever read beyond the end.
struct In<'a>(&'a [u8]);

impl<'a> In<'a> {
    fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        let (head, tail) = self.0.split_at_checked(n)?;
        self.0 = tail;
        Some(head)
    }

    fn array<const N: usize>(&mut self) -> Option<[u8; N]> {
        self.take(N)?.try_into().ok()
    }

    fn u8(&mut self) -> Option<u8> {
        self.array::<1>().map(|[byte]| byte)
    }
}

type Found = Option<(u32, u32, Vec<u8>)>;

fn png(data: &[u8]) -> Found {
    /// Without these it would look different.
    const KEPT: [&[u8; 4]; 17] = [
        b"IHDR", b"PLTE", b"IDAT", b"IEND", b"tRNS", b"gAMA", b"cHRM", b"sRGB", b"iCCP", b"cICP", b"sBIT", b"bKGD", b"pHYs", b"acTL", b"fcTL", b"fdAT",
        b"mDCV",
    ];
    let mut reader = In(data);
    let mut out = Vec::with_capacity(data.len());
    out.extend_from_slice(reader.take(8)?);
    let mut size = None;
    loop {
        let length = u32::from_be_bytes(reader.array()?);
        let kind: [u8; 4] = reader.array()?;
        let rest = reader.take(usize::try_from(length).ok()?.checked_add(4)?)?;
        if (&kind == b"IHDR") != size.is_none() {
            return None; // the first one, and only that
        }
        if &kind == b"IHDR" {
            let mut header = In(rest);
            size = Some((u32::from_be_bytes(header.array()?), u32::from_be_bytes(header.array()?)));
        }
        if KEPT.contains(&&kind) {
            out.extend_from_slice(&length.to_be_bytes());
            out.extend_from_slice(&kind);
            out.extend_from_slice(rest);
        }
        if &kind == b"IEND" {
            let (width, height) = size?;
            return Some((width, height, out));
        }
    }
}

fn jpeg(data: &[u8]) -> Found {
    let mut reader = In(data);
    let mut out = Vec::with_capacity(data.len());
    out.extend_from_slice(reader.take(2)?);
    let mut size = None;
    let mut turned = 1;
    loop {
        if reader.u8()? != 0xff {
            return None;
        }
        let mut marker = reader.u8()?;
        while marker == 0xff {
            marker = reader.u8()?;
        }
        if marker == 0xd9 {
            out.extend_from_slice(&[0xff, 0xd9]);
            // what follows is no part of the picture: phones put films there
            let (width, height) = size?;
            return Some(if turned > 4 { (height, width, out) } else { (width, height, out) });
        }
        if matches!(marker, 0x00 | 0x01 | 0xd0..=0xd8) {
            return None;
        }
        let length: [u8; 2] = reader.array()?;
        let body = reader.take(usize::from(u16::from_be_bytes(length)).checked_sub(2)?)?;
        let keep = match marker {
            0xe0 if body.starts_with(b"JFIF\0") && body.len() >= 14 => {
                // without its small preview, which can show more than the picture
                out.extend_from_slice(&[0xff, 0xe0, 0, 16]);
                out.extend_from_slice(&body[..12]);
                out.extend_from_slice(&[0, 0]);
                false
            }
            0xe1 => {
                if let Some(way) = body.strip_prefix(b"Exif\0\0").and_then(orientation).filter(|_| turned == 1) {
                    turned = way;
                    // the only thing that stays of it, or photos would lie on their side
                    out.extend_from_slice(&[0xff, 0xe1, 0, 34]);
                    out.extend_from_slice(b"Exif\0\0MM\0\x2a\0\0\0\x08\0\x01\x01\x12\0\x03\0\0\0\x01\0");
                    out.extend_from_slice(&[way, 0, 0, 0, 0, 0, 0]);
                }
                false
            }
            0xe2 => body.starts_with(b"ICC_PROFILE\0"),
            0xee => body.starts_with(b"Adobe"),
            0xe0..=0xef | 0xfe => false,
            _ => true,
        };
        if matches!(marker, 0xc0..=0xcf) && !matches!(marker, 0xc4 | 0xc8 | 0xcc) {
            let [_, h1, h2, w1, w2, ..] = *body else { return None };
            if size.replace((u32::from(u16::from_be_bytes([w1, w2])), u32::from(u16::from_be_bytes([h1, h2])))).is_some() {
                return None;
            }
        }
        if keep {
            out.extend_from_slice(&[0xff, marker]);
            out.extend_from_slice(&length);
            out.extend_from_slice(body);
        }
        if marker == 0xda {
            // the picture itself goes on until a marker that is none of its own
            let end = reader.0.windows(2).position(|pair| pair[0] == 0xff && !matches!(pair[1], 0x00 | 0xd0..=0xd7))?;
            out.extend_from_slice(reader.take(end)?);
        }
    }
}

/// How the picture has to be turned, if it has to be.
fn orientation(tiff: &[u8]) -> Option<u8> {
    let big = match tiff.get(..4)? {
        b"MM\0\x2a" => true,
        b"II\x2a\0" => false,
        _ => return None,
    };
    let u16_at = |at: usize| {
        let bytes = tiff.get(at..at.checked_add(2)?)?.try_into().ok()?;
        Some(if big { u16::from_be_bytes(bytes) } else { u16::from_le_bytes(bytes) })
    };
    let first: [u8; 4] = tiff.get(4..8)?.try_into().ok()?;
    let first = usize::try_from(if big { u32::from_be_bytes(first) } else { u32::from_le_bytes(first) }).ok()?;
    let entries = usize::from(u16_at(first)?);
    let entry = (0..entries).map(|i| first + 2 + 12 * i).find(|at| u16_at(*at) == Some(0x0112))?;
    u8::try_from(u16_at(entry + 8)?).ok().filter(|way| (2..=8).contains(way))
}

fn gif(data: &[u8]) -> Found {
    /// The parts of a block, up to the empty one at the end.
    fn parts<'a>(reader: &mut In<'a>) -> Option<&'a [u8]> {
        let all = reader.0;
        loop {
            let n = reader.u8()?;
            if n == 0 {
                return Some(&all[..all.len() - reader.0.len()]);
            }
            reader.take(usize::from(n))?;
        }
    }
    let table = |flags: u8| if flags & 0x80 != 0 { 3 << ((flags & 7) + 1) } else { 0 };
    let mut reader = In(data);
    let mut out = Vec::with_capacity(data.len());
    out.extend_from_slice(reader.take(6)?);
    let screen: [u8; 7] = reader.array()?;
    out.extend_from_slice(&screen);
    out.extend_from_slice(reader.take(table(screen[4]))?);
    let mut pictures = 0;
    loop {
        match reader.u8()? {
            0x21 => {
                let label = reader.u8()?;
                let body = parts(&mut reader)?;
                // how long a picture is shown, and whether it starts again
                if label == 0xf9 || label == 0xff && (body.starts_with(b"\x0bNETSCAPE2.0") || body.starts_with(b"\x0bANIMEXTS1.0")) {
                    out.extend_from_slice(&[0x21, label]);
                    out.extend_from_slice(body);
                }
            }
            0x2c => {
                let place: [u8; 9] = reader.array()?;
                out.push(0x2c);
                out.extend_from_slice(&place);
                // its colours, and how the first number is written
                out.extend_from_slice(reader.take(table(place[8]) + 1)?);
                out.extend_from_slice(parts(&mut reader)?);
                pictures += 1;
            }
            0x3b if pictures > 0 => {
                out.push(0x3b);
                let side = |a, b| u32::from(u16::from_le_bytes([a, b]));
                return Some((side(screen[0], screen[1]), side(screen[2], screen[3]), out));
            }
            _ => return None,
        }
    }
}

fn webp(data: &[u8]) -> Found {
    let mut reader = In(data);
    reader.take(4)?;
    let length = usize::try_from(u32::from_le_bytes(reader.array()?)).ok()?;
    let mut reader = In(reader.take(length)?);
    reader.take(4)?;
    let mut out = b"RIFF\0\0\0\0WEBP".to_vec();
    let mut size = None;
    while !reader.0.is_empty() {
        let kind: [u8; 4] = reader.array()?;
        let length: [u8; 4] = reader.array()?;
        let n = usize::try_from(u32::from_le_bytes(length)).ok()?;
        let body = reader.take(n)?;
        if n % 2 == 1 && !reader.0.is_empty() {
            reader.take(1)?;
        }
        let mut body = body.to_vec();
        match &kind {
            b"VP8X" => {
                let [flags, _, _, _, w0, w1, w2, h0, h1, h2] = body[..] else { return None };
                // says that there is nothing about the camera any more
                body[0] = flags & !0x0c;
                let side = |a, b, c| u32::from_le_bytes([a, b, c, 0]) + 1;
                size = size.or(Some((side(w0, w1, w2), side(h0, h1, h2))));
            }
            b"VP8 " => {
                let [_, _, _, 0x9d, 0x01, 0x2a, w0, w1, h0, h1, ..] = body[..] else { return None };
                let side = |a, b| u32::from(u16::from_le_bytes([a, b]) & 0x3fff);
                size = size.or(Some((side(w0, w1), side(h0, h1))));
            }
            b"VP8L" => {
                let [0x2f, b0, b1, b2, b3, ..] = body[..] else { return None };
                let bits = u32::from_le_bytes([b0, b1, b2, b3]);
                size = size.or(Some(((bits & 0x3fff) + 1, (bits >> 14 & 0x3fff) + 1)));
            }
            b"ALPH" | b"ANIM" | b"ANMF" | b"ICCP" => {}
            _ => continue,
        }
        out.extend_from_slice(&kind);
        out.extend_from_slice(&length);
        out.append(&mut body);
        if n % 2 == 1 {
            out.push(0);
        }
    }
    let (width, height) = size?;
    let length = u32::try_from(out.len() - 8).ok()?;
    out[4..8].copy_from_slice(&length.to_le_bytes());
    Some((width, height, out))
}
