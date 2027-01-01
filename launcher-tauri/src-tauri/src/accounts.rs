//! Several Microsoft/Minecraft accounts, compatible with the Java launcher's `AccountStore`:
//! `auth/accounts.json` holds only non-secret data (active account, names, UUIDs, times in epoch millis);
//! each session with its tokens lives encrypted in `auth/accounts/<uuid without dashes>.bin`.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use zeroize::Zeroize;

use crate::fsutil;
use crate::secret;

/// Signed-in session. Tokens are secrets: never log or send this struct to the web view.
#[derive(Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct Session {
    pub username: String,
    pub uuid: String,
    #[serde(default)]
    pub xuid: Option<String>,
    #[serde(default)]
    pub access_token: Option<String>,
    /// Epoch seconds, 0 = unknown.
    #[serde(default)]
    pub access_token_expires_at: i64,
    #[serde(default)]
    pub ms_refresh_token: Option<String>,
}

impl Drop for Session {
    fn drop(&mut self) {
        if let Some(t) = self.access_token.as_mut() {
            t.zeroize();
        }
        if let Some(t) = self.ms_refresh_token.as_mut() {
            t.zeroize();
        }
    }
}

impl std::fmt::Debug for Session {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Session").field("username", &self.username).field("uuid", &self.uuid).finish_non_exhaustive()
    }
}

/// Non-secret account entry, safe to show in the UI.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Account {
    pub uuid: String,
    pub username: String,
    #[serde(default)]
    pub added: i64,
    #[serde(default)]
    pub last_used: i64,
}

#[derive(Default, Serialize, Deserialize)]
struct Index {
    #[serde(default)]
    active: Option<String>,
    #[serde(default)]
    accounts: Vec<Account>,
}

#[derive(Clone, Debug, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct AccountList {
    pub active: Option<String>,
    pub accounts: Vec<Account>,
}

pub struct AccountStore {
    dir: PathBuf,
    index_file: PathBuf,
    lock: Mutex<()>,
}

fn valid_uuid(s: &str) -> bool {
    let hex = |c: char| c.is_ascii_hexdigit();
    (s.len() == 32 && s.chars().all(hex))
        || (s.len() == 36 && s.chars().enumerate().all(|(i, c)| if [8, 13, 18, 23].contains(&i) { c == '-' } else { hex(c) }))
}

fn now_millis() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

impl AccountStore {
    pub fn new(auth_dir: &Path) -> Self {
        Self { dir: auth_dir.join("accounts"), index_file: auth_dir.join("accounts.json"), lock: Mutex::new(()) }
    }

    fn session_file(&self, uuid: &str) -> io::Result<PathBuf> {
        if !valid_uuid(uuid) {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, "invalid account id"));
        }
        fsutil::resolve_inside(&self.dir, &format!("{}.bin", uuid.replace('-', "")))
    }

    fn read_index(&self) -> Index {
        let Ok(text) = fs::read_to_string(&self.index_file) else {
            return Index::default();
        };
        match serde_json::from_str::<Index>(&text) {
            Ok(mut i) => {
                i.accounts.retain(|a| valid_uuid(&a.uuid));
                i
            }
            Err(e) => {
                log::warn!("Account list unreadable, starting empty: {e}");
                Index::default()
            }
        }
    }

    fn write_index(&self, i: &Index) -> io::Result<()> {
        let json = serde_json::to_vec_pretty(i).map_err(io::Error::other)?;
        fsutil::write_atomically(&self.index_file, &json)
    }

    pub fn list(&self) -> AccountList {
        let _g = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        let i = self.read_index();
        AccountList { active: i.active, accounts: i.accounts }
    }

    /// Session of the active account, or `None` (none, or not decryptable for this user).
    pub fn active_session(&self) -> Option<Session> {
        let _g = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        let active = self.read_index().active?;
        let file = self.session_file(&active).ok()?;
        match secret::load(&file, &secret::SESSION) {
            Ok(Some(plain)) => match serde_json::from_slice::<Session>(&plain) {
                Ok(s) if !s.username.is_empty() && !s.uuid.is_empty() => Some(s),
                _ => {
                    log::warn!("Stored session incomplete, sign-in required");
                    None
                }
            },
            Ok(None) => None,
            Err(e) => {
                log::warn!("Stored session unreadable, sign-in required: {e}");
                None
            }
        }
    }

    /// Encrypts the sessions of all accounts that are still only protected by file permissions, when this system has a
    /// keyring by now ([`secret::load`] does it). The launcher itself reads only the one of the active account.
    #[cfg(target_os = "linux")]
    pub fn protect(&self) {
        for a in self.list().accounts {
            let _g = self.lock.lock().unwrap_or_else(|e| e.into_inner());
            if let Err(e) = self.session_file(&a.uuid).and_then(|f| secret::load(&f, &secret::SESSION)) {
                log::warn!("A stored session is unreadable: {e}");
            }
        }
    }

    /// Adds or updates the account of this session and makes it the active one.
    pub fn save(&self, s: &Session) -> io::Result<()> {
        let _g = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        let file = self.session_file(&s.uuid)?;
        let mut plain = serde_json::to_vec(s).map_err(io::Error::other)?;
        let r = secret::save(&file, &secret::SESSION, &plain);
        plain.zeroize();
        r?;
        let mut i = self.read_index();
        let now = now_millis();
        match i.accounts.iter_mut().find(|a| a.uuid.eq_ignore_ascii_case(&s.uuid)) {
            Some(a) => {
                a.username = s.username.clone();
                a.last_used = now;
            }
            None => i.accounts.push(Account { uuid: s.uuid.clone(), username: s.username.clone(), added: now, last_used: now }),
        }
        i.active = i.accounts.iter().find(|a| a.uuid.eq_ignore_ascii_case(&s.uuid)).map(|a| a.uuid.clone());
        self.write_index(&i)
    }

    pub fn set_active(&self, uuid: &str) -> io::Result<()> {
        let _g = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        let mut i = self.read_index();
        if !i.accounts.iter().any(|a| a.uuid == uuid) {
            return Err(io::Error::new(io::ErrorKind::NotFound, "unknown account"));
        }
        i.active = Some(uuid.to_string());
        self.write_index(&i)
    }

    /// Removes the account and its encrypted session; another account becomes active if there is one.
    pub fn remove(&self, uuid: &str) -> io::Result<()> {
        let _g = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        match fs::remove_file(self.session_file(uuid)?) {
            Err(e) if e.kind() != io::ErrorKind::NotFound => return Err(e),
            _ => {}
        }
        let mut i = self.read_index();
        i.accounts.retain(|a| a.uuid != uuid);
        if i.active.as_deref() == Some(uuid) {
            i.active = i.accounts.first().map(|a| a.uuid.clone());
        }
        self.write_index(&i)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const U1: &str = "0123456789abcdef0123456789abcdef";
    const U2: &str = "fedcba98-7654-3210-fedc-ba9876543210";

    fn session(uuid: &str, name: &str) -> Session {
        let mut s = Session::default();
        s.username = name.into();
        s.uuid = uuid.into();
        s.access_token = Some("token".into());
        s.access_token_expires_at = 42;
        s
    }

    #[test]
    fn save_list_switch_remove() {
        let d = tempfile::tempdir().unwrap();
        let s = AccountStore::new(d.path());
        assert_eq!(s.list().accounts.len(), 0);
        s.save(&session(U1, "Alex")).unwrap();
        s.save(&session(U2, "Steve")).unwrap();
        let l = s.list();
        assert_eq!(l.active.as_deref(), Some(U2));
        assert_eq!(l.accounts.len(), 2);
        assert_eq!(s.active_session().unwrap().username, "Steve");
        s.set_active(U1).unwrap();
        assert_eq!(s.active_session().unwrap().access_token.as_deref(), Some("token"));
        s.remove(U1).unwrap();
        assert_eq!(s.list().active.as_deref(), Some(U2));
        assert!(!d.path().join("accounts").join(format!("{U1}.bin")).exists());
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn an_old_sign_in_moves_to_the_keyring_for_every_account() {
        let d = tempfile::tempdir().unwrap();
        let s = AccountStore::new(d.path());
        let magic = |uuid: &str| fs::read(s.session_file(uuid).unwrap()).unwrap()[..4].to_vec();
        for (uuid, name) in [(U1, "Alex"), (U2, "Steve")] {
            s.save(&session(uuid, name)).unwrap();
            // as the launcher wrote it before it used the keyring
            let plain = serde_json::to_vec(&session(uuid, name)).unwrap();
            fs::write(s.session_file(uuid).unwrap(), [&b"LMP1"[..], &plain].concat()).unwrap();
        }
        s.protect();
        assert_eq!((magic(U1), magic(U2)), (b"LMK1".to_vec(), b"LMK1".to_vec()));
        assert_eq!(s.active_session().unwrap().username, "Steve");
        s.set_active(U1).unwrap();
        assert_eq!(s.active_session().unwrap().access_token.as_deref(), Some("token"));
    }

    #[test]
    fn reads_java_launcher_index() {
        let d = tempfile::tempdir().unwrap();
        fs::write(
            d.path().join("accounts.json"),
            format!(r#"{{"active":"{U1}","accounts":[{{"uuid":"{U1}","username":"Alex","added":1,"lastUsed":2}},{{"uuid":"../x","username":"bad"}}]}}"#),
        )
        .unwrap();
        let l = AccountStore::new(d.path()).list();
        assert_eq!(l.accounts, vec![Account { uuid: U1.into(), username: "Alex".into(), added: 1, last_used: 2 }]);
    }

    #[test]
    fn rejects_bad_ids() {
        let d = tempfile::tempdir().unwrap();
        let s = AccountStore::new(d.path());
        assert!(s.save(&session("../../evil", "x")).is_err());
        assert!(s.remove("..").is_err());
    }

    #[test]
    fn debug_hides_tokens() {
        assert!(!format!("{:?}", session(U1, "Alex")).contains("token"));
    }
}

/// Cross-check with the Java launcher: `LUMORA_COMPAT_AUTH=<auth dir written by the Java AccountStore> cargo test -- --ignored`.
#[cfg(test)]
mod java_compat {
    use super::*;

    #[test]
    #[ignore]
    fn reads_and_writes_java_accounts() {
        let dir = std::env::var("LUMORA_COMPAT_AUTH").expect("LUMORA_COMPAT_AUTH");
        let s = AccountStore::new(Path::new(&dir));
        let l = s.list();
        assert_eq!(l.accounts.len(), 2);
        assert_eq!(l.active.as_deref(), Some("fedcba9876543210fedcba9876543210"));
        let steve = s.active_session().expect("decrypt Java session");
        assert_eq!(steve.username, "CompatSteve");
        assert_eq!(steve.access_token.as_deref(), Some("fake-access-2"));
        s.set_active("0123456789abcdef0123456789abcdef").unwrap();
        let alex = s.active_session().expect("decrypt Java session");
        assert_eq!((alex.xuid.as_deref(), alex.access_token_expires_at), (Some("x1"), 1900000000));
        assert_eq!(alex.ms_refresh_token.as_deref(), Some("fake-refresh"));
        // Written by Rust, read back by Java afterwards.
        let mut sam = Session::default();
        sam.username = "RustSam".into();
        sam.uuid = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".into();
        sam.access_token = Some("fake-access-3".into());
        s.save(&sam).unwrap();
    }
}
