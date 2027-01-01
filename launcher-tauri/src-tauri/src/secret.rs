//! Encrypted files: a 4-byte magic followed by a DPAPI blob (Windows: CryptProtectData, bound to the current user, the
//! format of the Java launcher), by data encrypted with a key from the user's Keychain (macOS) or, on other systems, by
//! the plain bytes in an owner-only file, unless the envelope forbids that ([`Envelope::plain`]). On macOS nothing is ever
//! written or read in plain text: without the Keychain saving and loading fail. Secrets are zeroed after use where
//! possible and never logged.

use std::fs;
use std::io;
use std::path::Path;

use zeroize::Zeroizing;

/// Envelope of one file kind: magic for DPAPI, for the plain and for the Keychain variant, and the DPAPI entropy, which
/// is also the name of the key in the macOS Keychain.
#[derive(Clone, Copy)]
#[allow(dead_code)] // each system reads its own fields
pub struct Envelope {
    pub magic_dpapi: [u8; 4],
    pub magic_plain: [u8; 4],
    pub magic_keychain: [u8; 4],
    pub entropy: &'static str,
    pub description: &'static str,
    /// Whether a system without encryption may keep the bytes as they are. The keys of the end-to-end encryption never.
    pub plain: bool,
}

/// Microsoft/Minecraft session files (`SessionStore` in the Java launcher).
pub const SESSION: Envelope = Envelope {
    magic_dpapi: *b"LMD1",
    magic_plain: *b"LMP1",
    magic_keychain: *b"LMK1",
    entropy: "dev.lumora.launcher.session",
    description: "Lumora session",
    plain: true,
};

/// The player's own CurseForge API key (`SecretStore` "curseforge" in the Java launcher, `auth/curseforge.bin`).
pub const CURSEFORGE: Envelope = Envelope {
    magic_dpapi: *b"LMS1",
    magic_plain: *b"LMQ1",
    magic_keychain: *b"LMT1",
    entropy: "dev.lumora.launcher.curseforge",
    description: "Lumora secret",
    plain: true,
};

/// The identity key of the end-to-end encryption (`e2ee/<account>/identity.bin`).
pub const E2EE_IDENTITY: Envelope = Envelope {
    magic_dpapi: *b"LEI1",
    magic_plain: *b"LEIx",
    magic_keychain: *b"LEJ1",
    entropy: "dev.lumora.e2ee.identity",
    description: "Lumora encryption identity",
    plain: false,
};

/// The keys of its databases (`e2ee/<account>/keys.bin`).
pub const E2EE_KEYS: Envelope = Envelope {
    magic_dpapi: *b"LEK1",
    magic_plain: *b"LEKx",
    magic_keychain: *b"LEL1",
    entropy: "dev.lumora.e2ee.keys",
    description: "Lumora encryption keys",
    plain: false,
};

/// This system can keep the keys of the end-to-end encryption.
pub const ENCRYPTS: bool = cfg!(any(windows, target_os = "macos"));

/// Writes `plain` encrypted to `file` (atomically).
pub fn save(file: &Path, env: &Envelope, plain: &[u8]) -> io::Result<()> {
    let out = Zeroizing::new(platform::seal(env, plain)?);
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
    platform::open(env, magic, payload).map(Some)
}

fn unknown_format() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, "unknown file format")
}

#[cfg(windows)]
mod platform {
    use super::*;

    pub fn seal(env: &Envelope, plain: &[u8]) -> io::Result<Vec<u8>> {
        let mut out = env.magic_dpapi.to_vec();
        out.extend_from_slice(&dpapi::protect(plain, env.entropy.as_bytes(), env.description)?);
        Ok(out)
    }

    pub fn open(env: &Envelope, magic: &[u8], payload: &[u8]) -> io::Result<Zeroizing<Vec<u8>>> {
        if magic != env.magic_dpapi {
            return Err(unknown_format());
        }
        Ok(Zeroizing::new(dpapi::unprotect(payload, env.entropy.as_bytes())?))
    }
}

#[cfg(target_os = "macos")]
mod platform {
    use super::*;

    pub fn seal(env: &Envelope, plain: &[u8]) -> io::Result<Vec<u8>> {
        sealed::seal(&key(env, true)?, env, plain)
    }

    pub fn open(env: &Envelope, magic: &[u8], payload: &[u8]) -> io::Result<Zeroizing<Vec<u8>>> {
        if magic != env.magic_keychain {
            return Err(unknown_format());
        }
        sealed::open(&key(env, false)?, env, payload)
    }

    #[cfg(not(test))]
    fn key(env: &Envelope, create: bool) -> io::Result<sealed::Key> {
        keychain::key(env.entropy, env.description, create)
    }

    /// Tests must not touch the user's Keychain (and a build server may have none): a fixed key per envelope. The
    /// Keychain code itself is tested with a temporary keychain file.
    #[cfg(test)]
    fn key(env: &Envelope, _create: bool) -> io::Result<sealed::Key> {
        use sha2::Digest;
        Ok(Zeroizing::new(sha2::Sha256::digest(env.entropy.as_bytes()).into()))
    }
}

#[cfg(not(any(windows, target_os = "macos")))]
mod platform {
    use super::*;

    fn refused() -> io::Error {
        io::Error::new(io::ErrorKind::Unsupported, "no protected storage on this system")
    }

    pub fn seal(env: &Envelope, plain: &[u8]) -> io::Result<Vec<u8>> {
        if !env.plain {
            return Err(refused());
        }
        // the whole size at once: growing would leave copies of the secret behind
        let mut out = Vec::with_capacity(plain.len() + 4);
        out.extend_from_slice(&env.magic_plain);
        out.extend_from_slice(plain);
        Ok(out)
    }

    pub fn open(env: &Envelope, magic: &[u8], payload: &[u8]) -> io::Result<Zeroizing<Vec<u8>>> {
        if !env.plain {
            return Err(refused());
        }
        if magic != env.magic_plain {
            return Err(unknown_format());
        }
        Ok(Zeroizing::new(payload.to_vec()))
    }
}

/// File content under a 256-bit key: magic, 24-byte random nonce, XChaCha20-Poly1305 ciphertext with its tag. Magic and
/// envelope name are authenticated, so a file cannot pass for one of another kind.
#[cfg(any(target_os = "macos", test))]
mod sealed {
    use chacha20poly1305::aead::{Aead, KeyInit, Payload};
    use chacha20poly1305::{XChaCha20Poly1305, XNonce};

    use super::*;

    pub type Key = Zeroizing<[u8; 32]>;
    const NONCE: usize = 24;

    fn bound_to(env: &Envelope) -> Vec<u8> {
        [&env.magic_keychain[..], env.entropy.as_bytes()].concat()
    }

    pub fn seal(key: &Key, env: &Envelope, plain: &[u8]) -> io::Result<Vec<u8>> {
        let nonce: [u8; NONCE] = rand::random();
        let secret = XChaCha20Poly1305::new((&**key).into())
            .encrypt(&XNonce::from(nonce), Payload { msg: plain, aad: &bound_to(env) })
            .map_err(|_| io::Error::other("encryption failed"))?;
        Ok([&env.magic_keychain[..], &nonce, &secret].concat())
    }

    /// `payload` is the file without its magic.
    pub fn open(key: &Key, env: &Envelope, payload: &[u8]) -> io::Result<Zeroizing<Vec<u8>>> {
        let bad = |what| io::Error::new(io::ErrorKind::InvalidData, what);
        let (nonce, secret) = payload.split_first_chunk::<NONCE>().ok_or_else(|| bad("truncated"))?;
        XChaCha20Poly1305::new((&**key).into())
            .decrypt(&XNonce::from(*nonce), Payload { msg: secret, aad: &bound_to(env) })
            .map(Zeroizing::new)
            .map_err(|_| bad("damaged, or encrypted with another key"))
    }
}

/// The file keys in the user's Keychain: one random key per envelope, made at the first save. A Keychain that is locked
/// or refused is an error; the key is only made when the Keychain says that there is none, and never replaced.
#[cfg(target_os = "macos")]
mod keychain {
    use std::sync::Mutex;

    use security_framework::os::macos::keychain::SecKeychain;

    use super::sealed::Key;
    use super::*;

    const ACCOUNT: &str = "Lumora Launcher";
    const ITEM_NOT_FOUND: i32 = -25300;
    const DUPLICATE_ITEM: i32 = -25299;

    /// Keys of this session, so macOS asks the player at most once per key.
    #[cfg_attr(test, allow(dead_code))]
    static KEYS: Mutex<Vec<(&str, Key)>> = Mutex::new(Vec::new());

    #[cfg_attr(test, allow(dead_code))]
    pub fn key(service: &'static str, what: &str, create: bool) -> io::Result<Key> {
        let mut keys = KEYS.lock().unwrap_or_else(|e| e.into_inner());
        if let Some((_, k)) = keys.iter().find(|(s, _)| *s == service) {
            return Ok(k.clone());
        }
        let chain = SecKeychain::default().map_err(|e| failed(what, e))?;
        let k = key_in(&chain, service, what, create)?;
        keys.push((service, k.clone()));
        Ok(k)
    }

    pub fn key_in(chain: &SecKeychain, service: &str, what: &str, create: bool) -> io::Result<Key> {
        if let Some(k) = read(chain, service, what)? {
            return Ok(k);
        }
        if create {
            let new: Key = Zeroizing::new(rand::random());
            match chain.add_generic_password(service, ACCOUNT, &new[..]) {
                Ok(()) => log::info!("{what}: new key in the Keychain"),
                // another launcher process was faster: its key counts
                Err(e) if e.code() == DUPLICATE_ITEM => {}
                Err(e) => return Err(failed(what, e)),
            }
        }
        // read again: only a key that is really stored may encrypt anything
        read(chain, service, what)?.ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, format!("{what}: no key in the Keychain")))
    }

    fn read(chain: &SecKeychain, service: &str, what: &str) -> io::Result<Option<Key>> {
        match chain.find_generic_password(service, ACCOUNT) {
            Ok((k, _)) => match k.as_ref().try_into() {
                Ok(k) => Ok(Some(Zeroizing::new(k))),
                Err(_) => Err(io::Error::new(io::ErrorKind::InvalidData, format!("{what}: the key in the Keychain is damaged"))),
            },
            Err(e) if e.code() == ITEM_NOT_FOUND => Ok(None),
            Err(e) => Err(failed(what, e)),
        }
    }

    fn failed(what: &str, e: security_framework::base::Error) -> io::Error {
        io::Error::new(io::ErrorKind::PermissionDenied, format!("{what}: Keychain not available: {e} ({})", e.code()))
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
            .map_err(|e| {
                let kind = if lost(e.code().0 as u32) { io::ErrorKind::InvalidData } else { io::ErrorKind::Other };
                io::Error::new(kind, format!("DPAPI unprotect failed: {}", e.code()))
            })?;
        Ok(take(out))
    }

    /// Trying again does not help: damaged, or the key of the user is gone (password reset by an administrator, a copied
    /// profile). Everything else may be over soon, like a service that is not running yet.
    pub fn lost(code: u32) -> bool {
        const NOT_FOUND: u32 = 0x8007_0002;
        const INVALID_DATA: u32 = 0x8007_000D;
        const DECRYPTION_FAILED: u32 = 0x8007_1771;
        const BAD_DATA: u32 = 0x8009_0005;
        const BAD_KEY_STATE: u32 = 0x8009_000B;
        matches!(code, NOT_FOUND | INVALID_DATA | DECRYPTION_FAILED | BAD_DATA | BAD_KEY_STATE)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const PLAIN: &[u8] = b"{\"username\":\"x\"}";

    #[test]
    fn round_trip() {
        let dir = tempfile::tempdir().unwrap();
        for (env, name) in [(&SESSION, "s.bin"), (&CURSEFORGE, "c.bin")] {
            let f = dir.path().join(name);
            save(&f, env, PLAIN).unwrap();
            let raw = fs::read(&f).unwrap();
            let encrypted = cfg!(any(windows, target_os = "macos"));
            let magic = if cfg!(windows) { env.magic_dpapi } else if encrypted { env.magic_keychain } else { env.magic_plain };
            assert_eq!(raw[..4], magic);
            assert_eq!(raw.windows(PLAIN.len()).any(|w| w == PLAIN), !encrypted, "no plain text where encryption exists");
            assert_eq!(load(&f, env).unwrap().unwrap().as_slice(), PLAIN);
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                assert_eq!(fs::metadata(&f).unwrap().permissions().mode() & 0o777, 0o600);
            }
        }
        assert!(load(&dir.path().join("s.bin"), &CURSEFORGE).is_err(), "a file of another kind");
    }

    /// Where there is no protected storage, the keys of the encryption are refused and nothing is written.
    #[test]
    fn encryption_keys_are_never_stored_in_plain_text() {
        let dir = tempfile::tempdir().unwrap();
        for (env, other) in [(&E2EE_IDENTITY, &E2EE_KEYS), (&E2EE_KEYS, &E2EE_IDENTITY)] {
            let f = dir.path().join(env.entropy);
            if ENCRYPTS {
                save(&f, env, PLAIN).unwrap();
                assert!(!fs::read(&f).unwrap().windows(PLAIN.len()).any(|w| w == PLAIN));
                assert_eq!(load(&f, env).unwrap().unwrap().as_slice(), PLAIN);
                assert!(load(&f, other).is_err());
            } else {
                assert_eq!(save(&f, env, PLAIN).unwrap_err().kind(), io::ErrorKind::Unsupported);
                assert!(!f.exists());
            }
            fs::write(&f, [&env.magic_plain[..], PLAIN].concat()).unwrap();
            assert!(load(&f, env).is_err());
        }
    }

    #[test]
    fn missing_is_none_and_garbage_is_error() {
        let dir = tempfile::tempdir().unwrap();
        assert!(load(&dir.path().join("nope"), &SESSION).unwrap().is_none());
        let f = dir.path().join("bad");
        fs::write(&f, b"XXXX12345").unwrap();
        assert!(load(&f, &SESSION).is_err());
        if cfg!(any(windows, target_os = "macos")) {
            fs::write(&f, [&SESSION.magic_plain[..], PLAIN].concat()).unwrap();
            assert!(load(&f, &SESSION).is_err(), "plain text is refused");
        }
    }

    #[cfg(windows)]
    #[test]
    fn only_a_lost_key_counts_as_damaged() {
        let f = tempfile::tempdir().unwrap();
        let f = f.path().join("k.bin");
        save(&f, &E2EE_KEYS, PLAIN).unwrap();
        let mut raw = fs::read(&f).unwrap();
        *raw.last_mut().unwrap() ^= 1;
        fs::write(&f, raw).unwrap();
        assert_eq!(load(&f, &E2EE_KEYS).unwrap_err().kind(), io::ErrorKind::InvalidData);
        assert!(dpapi::lost(0x8009_000B) && !dpapi::lost(0x8007_06BA), "the service that is not there yet comes back");
    }

    #[test]
    fn sealed_files_open_only_with_their_key_and_kind() {
        let key = Zeroizing::new([7u8; 32]);
        let a = sealed::seal(&key, &SESSION, PLAIN).unwrap();
        assert_eq!(a[..4], SESSION.magic_keychain);
        assert_eq!(a.len(), 4 + 24 + PLAIN.len() + 16);
        assert_ne!(a, sealed::seal(&key, &SESSION, PLAIN).unwrap(), "a new nonce every time");
        assert_eq!(sealed::open(&key, &SESSION, &a[4..]).unwrap().as_slice(), PLAIN);
        assert!(sealed::open(&Zeroizing::new([8u8; 32]), &SESSION, &a[4..]).is_err());
        assert!(sealed::open(&key, &CURSEFORGE, &a[4..]).is_err());
        assert!(sealed::open(&key, &SESSION, &a[4..20]).is_err());
        for i in 4..a.len() {
            let mut bad = a.clone();
            bad[i] ^= 1;
            assert!(sealed::open(&key, &SESSION, &bad[4..]).is_err(), "changed byte {i}");
        }
    }

    /// With a keychain file of its own: works without a login Keychain and leaves the user's one alone.
    #[cfg(target_os = "macos")]
    #[test]
    fn key_lives_in_the_keychain_and_a_locked_one_is_an_error() {
        use security_framework::os::macos::keychain::{CreateOptions, SecKeychain};
        let _no_dialogs = SecKeychain::disable_user_interaction().unwrap();
        let dir = tempfile::tempdir().unwrap();
        let file = dir.path().join("lumora-test.keychain");
        let chain = CreateOptions::new().password("test").create(&file).unwrap();
        let get = |service: &str, create| keychain::key_in(&chain, service, "test", create);

        assert!(get("lumora.test.a", false).is_err(), "reading never makes a key");
        let a = get("lumora.test.a", true).unwrap();
        assert_eq!(*get("lumora.test.a", true).unwrap(), *a, "the key stays");
        assert_eq!(*get("lumora.test.a", false).unwrap(), *a);
        assert_ne!(*get("lumora.test.b", true).unwrap(), *a, "one key per envelope");

        let locked = std::process::Command::new("/usr/bin/security").arg("lock-keychain").arg(&file).status().unwrap();
        assert!(locked.success());
        for (service, create) in [("lumora.test.a", false), ("lumora.test.a", true), ("lumora.test.c", true)] {
            assert_eq!(get(service, create).unwrap_err().kind(), io::ErrorKind::PermissionDenied, "{service} {create}");
        }
    }
}
