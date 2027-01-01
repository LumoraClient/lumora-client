//! Extracts native jars (LWJGL, jinput, ... up to Minecraft 1.18.2) into the instance's natives folder, as the official
//! launcher does: the folder is emptied first (files a running game of the instance holds stay if identical),
//! `extract.exclude` prefixes are skipped and every entry path must stay inside the folder.

use std::io::Read;
use std::path::Path;

use super::error::GResult;
use super::mojang::{inside, NativeLibrary};

pub fn extract(natives: &[NativeLibrary], libraries: &Path, target: &Path) -> GResult<()> {
    if natives.is_empty() {
        return Ok(());
    }
    let in_use = clear(target).is_err();
    if in_use {
        log::info!("Natives in use by a running game, keeping identical files");
    }
    let (mut files, mut kept) = (0, 0);
    for n in natives {
        let jar = inside(libraries, &n.path)?;
        let mut zip = zip::ZipArchive::new(std::fs::File::open(&jar)?).map_err(|e| super::error::GameError::tech(format!("{}: {e}", jar.display())))?;
        for i in 0..zip.len() {
            let mut entry = zip.by_index(i).map_err(|e| super::error::GameError::tech(format!("{}: {e}", jar.display())))?;
            let name = entry.name().map_err(|e| super::error::GameError::tech(format!("{}: {e}", jar.display())))?.to_string();
            if entry.is_dir() || n.excludes.iter().any(|ex| name.starts_with(ex.as_str())) {
                continue;
            }
            let out = inside(target, &name)?;
            if let Some(parent) = out.parent() {
                std::fs::create_dir_all(parent)?;
            }
            let mut data = Vec::with_capacity(entry.size() as usize);
            entry.read_to_end(&mut data)?;
            if cfg!(target_os = "linux") && allow_any_version(&mut data, "SUNWprivate_1.1").is_some_and(|n| n > 0) {
                log::info!("{name}: loads with every Java version");
            }
            if in_use && std::fs::read(&out).is_ok_and(|old| old == data) {
                kept += 1;
                continue;
            }
            let tmp = out.with_file_name(format!("{}.tmp", out.file_name().and_then(|f| f.to_str()).unwrap_or("native")));
            std::fs::write(&tmp, &data)?;
            std::fs::rename(&tmp, &out)?;
            files += 1;
        }
    }
    log::info!("Extracted {files} native files from {} jars ({kept} in use kept)", natives.len());
    Ok(())
}

/// LWJGL 2 (up to Minecraft 1.12.2) asks for the version `SUNWprivate_1.1` of Java's libjawt.so. Java 21 has the same
/// functions without that version, and Linux then refuses to load LWJGL. Marks the requirement `version` as weak in a
/// 64-bit library (VER_FLG_WEAK: no error if it is missing). Returns the number of changes, None if `lib` is not such a file.
fn allow_any_version(lib: &mut [u8], version: &str) -> Option<usize> {
    fn bytes<const N: usize>(lib: &[u8], at: usize) -> Option<[u8; N]> {
        lib.get(at..at.checked_add(N)?)?.try_into().ok()
    }
    let u16_at = |lib: &[u8], at| bytes(lib, at).map(u16::from_le_bytes);
    let u32_at = |lib: &[u8], at| bytes(lib, at).map(|b| u32::from_le_bytes(b) as usize);
    let u64_at = |lib: &[u8], at| bytes(lib, at).and_then(|b| usize::try_from(u64::from_le_bytes(b)).ok());
    const VERNEED: usize = 0x6fff_fffe;
    const WEAK: u16 = 2;
    // 64 bit, little endian
    if !lib.starts_with(b"\x7fELF\x02\x01") {
        return None;
    }
    let (table, size, count) = (u64_at(lib, 0x28)?, usize::from(u16_at(lib, 0x3a)?), usize::from(u16_at(lib, 0x3c)?));
    let section = |i: usize| table.checked_add(i.checked_mul(size)?);
    let mut changes = 0;
    for i in 0..count {
        let s = section(i)?;
        if u32_at(lib, s + 4)? != VERNEED {
            continue;
        }
        let names = u64_at(lib, section(u32_at(lib, s + 0x28)?)? + 0x18)?;
        // one entry per library it needs, each with a list of versions
        let mut need = u64_at(lib, s + 0x18)?;
        for _ in 0..u32_at(lib, s + 0x2c)? {
            let mut aux = need.checked_add(u32_at(lib, need + 8)?)?;
            for _ in 0..u16_at(lib, need + 2)? {
                let name = lib.get(names.checked_add(u32_at(lib, aux + 8)?)?..)?;
                if name.strip_prefix(version.as_bytes()).is_some_and(|rest| rest.first() == Some(&0)) {
                    let flags = u16_at(lib, aux + 4)? | WEAK;
                    lib.get_mut(aux + 4..aux + 6)?.copy_from_slice(&flags.to_le_bytes());
                    changes += 1;
                }
                aux = aux.checked_add(u32_at(lib, aux + 12)?)?;
            }
            need = need.checked_add(u32_at(lib, need + 12)?)?;
        }
    }
    Some(changes)
}

fn clear(dir: &Path) -> std::io::Result<()> {
    if !dir.is_dir() {
        return std::fs::create_dir_all(dir);
    }
    for e in std::fs::read_dir(dir)? {
        let p = e?.path();
        if p.is_dir() {
            std::fs::remove_dir_all(&p)?;
        } else {
            std::fs::remove_file(&p)?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    /// A library that needs two versions: only the named one becomes weak.
    #[test]
    fn a_required_version_becomes_weak() {
        let mut lib = vec![0u8; 0x200];
        let mut put = |at: usize, b: &[u8]| lib[at..at + b.len()].copy_from_slice(b);
        put(0, b"\x7fELF\x02\x01");
        put(0x28, &0x40u64.to_le_bytes());
        put(0x3a, &0x40u16.to_le_bytes());
        put(0x3c, &2u16.to_le_bytes());
        // section 0: the names, section 1: the versions
        put(0x40 + 0x18, &0x180u64.to_le_bytes());
        put(0x80 + 4, &0x6fff_fffeu32.to_le_bytes());
        put(0x80 + 0x18, &0x100u64.to_le_bytes());
        put(0x80 + 0x2c, &1u32.to_le_bytes());
        put(0x100 + 2, &2u16.to_le_bytes());
        put(0x100 + 8, &16u32.to_le_bytes());
        put(0x110 + 8, &1u32.to_le_bytes());
        put(0x110 + 12, &16u32.to_le_bytes());
        put(0x120 + 8, &13u32.to_le_bytes());
        put(0x180, b"\0GLIBC_2.2.5\0SUNWprivate_1.1\0");
        let before = lib.clone();
        assert_eq!(allow_any_version(&mut lib, "SUNWprivate_1"), Some(0));
        assert_eq!(lib, before);
        assert_eq!(allow_any_version(&mut lib, "SUNWprivate_1.1"), Some(1));
        let changed: Vec<usize> = (0..lib.len()).filter(|i| lib[*i] != before[*i]).collect();
        assert_eq!((changed, lib[0x124]), (vec![0x124], 2));
        // other files and broken ones stay as they are
        assert_eq!(allow_any_version(&mut b"MZ".to_vec(), "x"), None);
        assert_eq!(allow_any_version(&mut before[..0x118].to_vec(), "SUNWprivate_1.1"), None);
    }

    #[test]
    fn extracts_with_excludes_and_refuses_traversal() {
        let d = tempfile::tempdir().unwrap();
        let libs = d.path().join("libs");
        std::fs::create_dir_all(&libs).unwrap();
        let mut w = zip::ZipWriter::new(std::fs::File::create(libs.join("n.jar")).unwrap());
        let opt = zip::write::SimpleFileOptions::default();
        w.start_file("lwjgl.dll", opt).unwrap();
        w.write_all(b"dll").unwrap();
        w.start_file("META-INF/MANIFEST.MF", opt).unwrap();
        w.write_all(b"m").unwrap();
        w.finish().unwrap();
        let n = NativeLibrary { name: "x".into(), path: "n.jar".into(), url: String::new(), sha1: None, size: 0, excludes: vec!["META-INF/".into()] };
        let target = d.path().join("natives");
        std::fs::create_dir_all(&target).unwrap();
        std::fs::write(target.join("stale.dll"), b"old").unwrap();
        extract(std::slice::from_ref(&n), &libs, &target).unwrap();
        assert_eq!(std::fs::read(target.join("lwjgl.dll")).unwrap(), b"dll");
        assert!(!target.join("META-INF").exists());
        assert!(!target.join("stale.dll").exists());

        let mut w = zip::ZipWriter::new(std::fs::File::create(libs.join("evil.jar")).unwrap());
        w.start_file("../escape.dll", opt).unwrap();
        w.write_all(b"x").unwrap();
        w.finish().unwrap();
        let evil = NativeLibrary { path: "evil.jar".into(), excludes: vec![], ..n };
        assert!(extract(&[evil], &libs, &target).is_err());
        assert!(!d.path().join("escape.dll").exists());
    }
}
