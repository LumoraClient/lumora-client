//! Encrypted files in the format of the Java launcher: a 4-byte magic followed by a DPAPI blob
//! (CryptProtectData, bound to the current Windows user) or, on other systems, the plain bytes in an owner-only file.
//! Secrets are zeroed after use where possible and never logged.

use std::fs;
use std::io;
use std::path::Path;

use zeroize::Zeroizing;

/// Envelope of one file kind: magic for DPAPI, magic for the plain variant, and the DPAPI entropy.
#[derive(Clone, Copy)]
pub struct Envelope {
    pub magic_dpapi: [u8; 4],
    pub magic_plain: [u8; 4],
    pub entropy: &'static str,
    pub description: &'static str,
}

/// Microsoft/Minecraft session files (`SessionStore` in the Java launcher).
pub const SESSION: Envelope = Envelope {
    magic_dpapi: *b"LMD1",
    magic_plain: *b"LMP1",
    entropy: "dev.lumora.launcher.session",
    description: "Lumora session",
};

/// The player's own CurseForge API key (`SecretStore` "curseforge" in the Java launcher, `auth/curseforge.bin`).
pub const CURSEFORGE: Envelope = Envelope {
    magic_dpapi: *b"LMS1",
    magic_plain: *b"LMQ1",
    entropy: "dev.lumora.launcher.curseforge",
    description: "Lumora secret",
};

/// Writes `plain` encrypted to `file` (atomically).
pub fn save(file: &Path, env: &Envelope, plain: &[u8]) -> io::Result<()> {
    let mut out = Vec::with_capacity(plain.len() + 256);
    if cfg!(windows) {
        out.extend_from_slice(&env.magic_dpapi);
        out.extend_from_slice(&dpapi::protect(plain, env.entropy.as_bytes(), env.description)?);
    } else {
        out.extend_from_slice(&env.magic_plain);
        out.extend_from_slice(plain);
    }
    let out = Zeroizing::new(out);
    crate::fsutil::write_atomically(file, &out)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(file, fs::Permissions::from_mode(0o600))?;
    }
    Ok(())
}

/// Reads and decrypts `file`. `Ok(None)` if it does not exist.
pub fn load(file: &Path, env: &Envelope) -> io::Result<Option<Zeroizing<Vec<u8>>>> {
    let data = match fs::read(file) {
        Ok(d) => d,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(e),
    };
    if data.len() < 5 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "truncated"));
    }
    let (magic, payload) = data.split_at(4);
    if cfg!(windows) && magic == env.magic_dpapi {
        Ok(Some(Zeroizing::new(dpapi::unprotect(payload, env.entropy.as_bytes())?)))
    } else if !cfg!(windows) && magic == env.magic_plain {
        Ok(Some(Zeroizing::new(payload.to_vec())))
    } else {
        Err(io::Error::new(io::ErrorKind::InvalidData, "unknown file format"))
    }
}

#[cfg(windows)]
mod dpapi {
    use std::io;

    use windows::core::PCWSTR;
    use windows::Win32::Foundation::{LocalFree, HLOCAL};
    use windows::Win32::Security::Cryptography::{
        CryptProtectData, CryptUnprotectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
    };

    fn blob(data: &[u8]) -> CRYPT_INTEGER_BLOB {
        CRYPT_INTEGER_BLOB { cbData: data.len() as u32, pbData: data.as_ptr() as *mut u8 }
    }

    fn take(out: CRYPT_INTEGER_BLOB) -> Vec<u8> {
        // SAFETY: on success the API returns a LocalAlloc'd buffer of cbData bytes that we copy and free.
        unsafe {
            let v = std::slice::from_raw_parts(out.pbData, out.cbData as usize).to_vec();
            std::ptr::write_bytes(out.pbData, 0, out.cbData as usize);
            let _ = LocalFree(Some(HLOCAL(out.pbData as *mut _)));
            v
        }
    }

    pub fn protect(plain: &[u8], entropy: &[u8], description: &str) -> io::Result<Vec<u8>> {
        let input = blob(plain);
        let ent = blob(entropy);
        let desc: Vec<u16> = description.encode_utf16().chain(std::iter::once(0)).collect();
        let mut out = CRYPT_INTEGER_BLOB::default();
        // SAFETY: all pointers are valid for the duration of the call.
        unsafe {
            CryptProtectData(&input, PCWSTR(desc.as_ptr()), Some(&ent), None, None, CRYPTPROTECT_UI_FORBIDDEN, &mut out)
        }
        .map_err(|e| io::Error::other(format!("DPAPI protect failed: {}", e.code())))?;
        Ok(take(out))
    }

    pub fn unprotect(data: &[u8], entropy: &[u8]) -> io::Result<Vec<u8>> {
        let input = blob(data);
        let ent = blob(entropy);
        let mut out = CRYPT_INTEGER_BLOB::default();
        // SAFETY: all pointers are valid for the duration of the call.
        unsafe { CryptUnprotectData(&input, None, Some(&ent), None, None, CRYPTPROTECT_UI_FORBIDDEN, &mut out) }
            .map_err(|e| io::Error::other(format!("DPAPI unprotect failed: {}", e.code())))?;
        Ok(take(out))
    }
}

#[cfg(not(windows))]
mod dpapi {
    use std::io;

    pub fn protect(_: &[u8], _: &[u8], _: &str) -> io::Result<Vec<u8>> {
        Err(io::Error::other("DPAPI is only available on Windows"))
    }

    pub fn unprotect(_: &[u8], _: &[u8]) -> io::Result<Vec<u8>> {
        Err(io::Error::other("DPAPI is only available on Windows"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip() {
        let dir = tempfile::tempdir().unwrap();
        let f = dir.path().join("s.bin");
        save(&f, &SESSION, b"{\"username\":\"x\"}").unwrap();
        let raw = fs::read(&f).unwrap();
        assert_eq!(&raw[..4], if cfg!(windows) { b"LMD1" } else { b"LMP1" });
        assert_eq!(load(&f, &SESSION).unwrap().unwrap().as_slice(), b"{\"username\":\"x\"}");
    }

    #[test]
    fn missing_is_none_and_garbage_is_error() {
        let dir = tempfile::tempdir().unwrap();
        assert!(load(&dir.path().join("nope"), &SESSION).unwrap().is_none());
        let f = dir.path().join("bad");
        fs::write(&f, b"XXXX12345").unwrap();
        assert!(load(&f, &SESSION).is_err());
    }
}
