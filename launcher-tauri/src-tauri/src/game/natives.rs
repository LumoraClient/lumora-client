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
