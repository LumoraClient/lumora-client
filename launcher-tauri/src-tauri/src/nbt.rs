//! Minimal reader for Minecraft's NBT format (level.dat, servers.dat), as the Java launcher's `library/Nbt`:
//! compounds, lists, numbers and strings; arrays are skipped. Only for reading display data: depth, list lengths
//! and sizes are capped, so a broken or hostile file cannot exhaust memory.

use std::collections::BTreeMap;
use std::io::{self, Read};
use std::path::Path;

pub const MAX_FILE_BYTES: u64 = 16 * 1024 * 1024;
const MAX_DEPTH: usize = 64;
const MAX_LIST: i32 = 1_000_000;

#[derive(Debug, Clone, PartialEq)]
pub enum Tag {
    Byte(i8),
    Short(i16),
    Int(i32),
    Long(i64),
    Float(f32),
    Double(f64),
    String(String),
    List(Vec<Tag>),
    Compound(BTreeMap<String, Tag>),
    /// Byte/int/long arrays (skipped) and the end tag.
    Skipped,
}

impl Tag {
    pub fn get(&self, key: &str) -> Option<&Tag> {
        match self {
            Tag::Compound(m) => m.get(key),
            _ => None,
        }
    }

    pub fn as_str(&self) -> Option<&str> {
        match self {
            Tag::String(s) => Some(s),
            _ => None,
        }
    }

    pub fn as_list(&self) -> Option<&[Tag]> {
        match self {
            Tag::List(l) => Some(l),
            _ => None,
        }
    }
}

fn bad(msg: impl Into<String>) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, msg.into())
}

/// Reads a gzip-compressed (level.dat) or uncompressed (servers.dat) file; returns the root compound.
pub fn read_file(file: &Path) -> io::Result<Tag> {
    if std::fs::metadata(file)?.len() > MAX_FILE_BYTES {
        return Err(bad("NBT file is too large"));
    }
    let data = std::fs::read(file)?;
    if data.len() < 2 {
        return Err(bad("NBT file is empty"));
    }
    if data[0] == 0x1f && data[1] == 0x8b {
        let mut out = Vec::new();
        flate2::read::GzDecoder::new(&data[..]).take(MAX_FILE_BYTES * 8 + 1).read_to_end(&mut out)?;
        if out.len() as u64 > MAX_FILE_BYTES * 8 {
            return Err(bad("NBT data exceeds size limit"));
        }
        read(&out)
    } else {
        read(&data)
    }
}

pub fn read(data: &[u8]) -> io::Result<Tag> {
    let mut r = Reader { data, pos: 0 };
    let ty = r.u8()?;
    if ty != 10 {
        return Err(bad(format!("NBT root is not a compound ({ty})")));
    }
    r.utf()?;
    r.payload(10, 0)
}

struct Reader<'a> {
    data: &'a [u8],
    pos: usize,
}

impl Reader<'_> {
    fn take(&mut self, n: usize) -> io::Result<&[u8]> {
        let end = self.pos.checked_add(n).filter(|e| *e <= self.data.len()).ok_or_else(|| bad("NBT data ends early"))?;
        let s = &self.data[self.pos..end];
        self.pos = end;
        Ok(s)
    }

    fn u8(&mut self) -> io::Result<u8> {
        Ok(self.take(1)?[0])
    }

    fn arr<const N: usize>(&mut self) -> io::Result<[u8; N]> {
        Ok(self.take(N)?.try_into().expect("length checked"))
    }

    fn i32(&mut self) -> io::Result<i32> {
        Ok(i32::from_be_bytes(self.arr()?))
    }

    /// Java's modified UTF-8 (DataInput.readUTF).
    fn utf(&mut self) -> io::Result<String> {
        let len = u16::from_be_bytes(self.arr()?) as usize;
        let bytes = self.take(len)?;
        let mut units: Vec<u16> = Vec::with_capacity(len);
        let mut i = 0;
        while i < bytes.len() {
            let a = bytes[i] as u16;
            if a < 0x80 {
                units.push(a);
                i += 1;
            } else if a & 0xe0 == 0xc0 && i + 1 < bytes.len() {
                units.push(((a & 0x1f) << 6) | (bytes[i + 1] as u16 & 0x3f));
                i += 2;
            } else if a & 0xf0 == 0xe0 && i + 2 < bytes.len() {
                units.push(((a & 0x0f) << 12) | ((bytes[i + 1] as u16 & 0x3f) << 6) | (bytes[i + 2] as u16 & 0x3f));
                i += 3;
            } else {
                return Err(bad("malformed NBT string"));
            }
        }
        Ok(String::from_utf16_lossy(&units))
    }

    fn skip_array(&mut self, element: usize) -> io::Result<Tag> {
        let n = self.i32()?;
        if n < 0 || (n as u64) * element as u64 > MAX_FILE_BYTES * 8 {
            return Err(bad(format!("invalid NBT array length {n}")));
        }
        self.take(n as usize * element)?;
        Ok(Tag::Skipped)
    }

    fn payload(&mut self, ty: u8, depth: usize) -> io::Result<Tag> {
        if depth > MAX_DEPTH {
            return Err(bad("NBT nested too deeply"));
        }
        Ok(match ty {
            1 => Tag::Byte(self.u8()? as i8),
            2 => Tag::Short(i16::from_be_bytes(self.arr()?)),
            3 => Tag::Int(self.i32()?),
            4 => Tag::Long(i64::from_be_bytes(self.arr()?)),
            5 => Tag::Float(f32::from_be_bytes(self.arr()?)),
            6 => Tag::Double(f64::from_be_bytes(self.arr()?)),
            7 => self.skip_array(1)?,
            8 => Tag::String(self.utf()?),
            9 => {
                let element = self.u8()?;
                let n = self.i32()?;
                if !(0..=MAX_LIST).contains(&n) {
                    return Err(bad(format!("invalid NBT list length {n}")));
                }
                let mut list = Vec::with_capacity((n as usize).min(1024));
                for _ in 0..n {
                    list.push(self.payload(element, depth + 1)?);
                }
                Tag::List(list)
            }
            10 => {
                let mut map = BTreeMap::new();
                loop {
                    let t = self.u8()?;
                    if t == 0 {
                        break;
                    }
                    let name = self.utf()?;
                    let v = self.payload(t, depth + 1)?;
                    map.insert(name, v);
                }
                Tag::Compound(map)
            }
            11 => self.skip_array(4)?,
            12 => self.skip_array(8)?,
            0 => Tag::Skipped,
            t => return Err(bad(format!("unknown NBT tag {t}"))),
        })
    }
}

/// One entry of a game folder's server list (`servers.dat`).
#[derive(Debug, Clone, PartialEq, serde::Serialize)]
pub struct Server {
    pub name: String,
    pub address: String,
    /// Base64 PNG the game stored (the server's favicon).
    #[serde(skip)]
    pub icon_png_base64: Option<String>,
}

/// The servers of `<game dir>/servers.dat`, as the Java launcher's `InstanceLibrary.servers`; empty when unreadable.
pub fn servers(game_dir: &Path) -> Vec<Server> {
    let file = game_dir.join("servers.dat");
    if !file.is_file() {
        return Vec::new();
    }
    let root = match read_file(&file) {
        Ok(r) => r,
        Err(e) => {
            log::warn!("Could not read {}: {e}", file.display());
            return Vec::new();
        }
    };
    let Some(list) = root.get("servers").and_then(Tag::as_list) else {
        return Vec::new();
    };
    list.iter()
        .filter_map(|s| {
            let ip = s.get("ip")?.as_str()?.trim();
            if ip.is_empty() {
                return None;
            }
            let name = s.get("name").and_then(Tag::as_str).filter(|n| !n.trim().is_empty()).unwrap_or(ip);
            Some(Server {
                name: name.to_string(),
                address: ip.to_string(),
                icon_png_base64: s.get("icon").and_then(Tag::as_str).map(str::to_string),
            })
        })
        .collect()
}

/// One world of a game folder (`saves/<folder>/level.dat`).
#[derive(Debug, Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct World {
    pub folder: String,
    pub name: String,
    /// Epoch milliseconds.
    pub last_played: Option<i64>,
    /// survival, creative, adventure, spectator, unknown
    pub mode: &'static str,
    pub hardcore: bool,
    #[serde(skip)]
    pub dir: std::path::PathBuf,
    /// The world's icon as a PNG data URL.
    pub icon: Option<String>,
}

/// The worlds of a game folder, last played first (Java `InstanceLibrary.worlds`).
pub fn worlds(game_dir: &Path) -> Vec<World> {
    let Ok(read) = std::fs::read_dir(game_dir.join("saves")) else { return Vec::new() };
    let mut out = Vec::new();
    for e in read.flatten() {
        let dir = e.path();
        let level = dir.join("level.dat");
        if !dir.is_dir() || !level.is_file() {
            continue;
        }
        let folder = e.file_name().to_string_lossy().into_owned();
        let modified = std::fs::metadata(&level).and_then(|m| m.modified()).ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_millis() as i64);
        let mut w = World { name: folder.clone(), folder, last_played: modified, mode: "unknown", hardcore: false, dir: dir.clone(), icon: None };
        match read_file(&level) {
            Ok(root) => {
                if let Some(data) = root.get("Data") {
                    if let Some(n) = data.get("LevelName").and_then(Tag::as_str).filter(|n| !n.trim().is_empty()) {
                        w.name = n.to_string();
                    }
                    if let Some(Tag::Long(lp)) = data.get("LastPlayed") {
                        if *lp > 0 {
                            w.last_played = Some(*lp);
                        }
                    }
                    if let Some(Tag::Int(gt)) = data.get("GameType") {
                        w.mode = match gt {
                            0 => "survival",
                            1 => "creative",
                            2 => "adventure",
                            3 => "spectator",
                            _ => "unknown",
                        };
                    }
                    w.hardcore = matches!(data.get("hardcore"), Some(Tag::Byte(b)) if *b != 0);
                }
            }
            Err(err) => log::warn!("Could not read {}: {err}", level.display()),
        }
        w.icon = std::fs::read(dir.join("icon.png")).ok().and_then(|b| crate::content::installed::png_url(&b));
        out.push(w);
    }
    out.sort_by_key(|w| std::cmp::Reverse(w.last_played));
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn utf(out: &mut Vec<u8>, s: &str) {
        out.extend_from_slice(&(s.len() as u16).to_be_bytes());
        out.extend_from_slice(s.as_bytes());
    }

    fn string_tag(out: &mut Vec<u8>, name: &str, value: &str) {
        out.push(8);
        utf(out, name);
        utf(out, value);
    }

    /// servers.dat as the game writes it: root { servers: [ {name, ip, icon?}, … ] }.
    fn servers_dat(entries: &[(&str, &str)]) -> Vec<u8> {
        let mut d = vec![10];
        utf(&mut d, "");
        d.push(9);
        utf(&mut d, "servers");
        d.push(10);
        d.extend_from_slice(&(entries.len() as i32).to_be_bytes());
        for (name, ip) in entries {
            string_tag(&mut d, "name", name);
            string_tag(&mut d, "ip", ip);
            d.push(1);
            utf(&mut d, "acceptTextures");
            d.push(1);
            d.push(0);
        }
        d.push(0);
        d
    }

    #[test]
    fn reads_the_server_list() {
        let dir = std::env::temp_dir().join(format!("lumora-nbt-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("servers.dat"), servers_dat(&[("Lumora Testserver", "play.example.net"), ("", "10.0.0.2:25566"), ("x", " ")]))
            .unwrap();
        let s = servers(&dir);
        assert_eq!(s.len(), 2);
        assert_eq!(s[0].name, "Lumora Testserver");
        assert_eq!(s[0].address, "play.example.net");
        assert_eq!(s[1].name, "10.0.0.2:25566");
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn refuses_broken_data() {
        assert!(read(&[10, 0, 0, 9, 0, 1, b'a', 10, 0x7f, 0xff, 0xff, 0xff]).is_err());
        assert!(read(&[8, 0, 0]).is_err());
        assert!(read(&[10, 0]).is_err());
        let mut deep = vec![10, 0, 0];
        for _ in 0..100 {
            deep.extend_from_slice(&[10, 0, 1, b'a']);
        }
        assert!(read(&deep).is_err());
    }
}
