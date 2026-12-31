//! The bridge from the game to `lumora-e2ee`: class `dev.lumora.social.e2ee.Native`. Only numbers and bytes go through,
//! no private key ever does. Errors become an `E2eeException` with a fixed code, panics too: they must not end the game.

mod keys;

use std::collections::HashMap;
use std::path::Path;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, LazyLock, Mutex, Once};
use std::time::{Duration, Instant};

use jni::errors::ErrorPolicy;
use jni::objects::{JByteArray, JClass, JString};
use jni::strings::JNIStr;
use jni::sys::{jint, jlong};
use jni::{jni_str, Env, EnvUnowned};
use lumora_e2ee::{
    sealed_size, Account, Courier, Error, FileRef, IdentityData, Store, Trust, Verdict, MAX_COMMAND, MAX_FILE, MAX_LIST, MAX_PACKAGES,
};

#[cfg(all(not(feature = "cipher"), not(debug_assertions)))]
compile_error!("A release needs the feature `cipher`: without it no database can be opened");

/// Changes with every function or format of `Native`.
const ABI: jint = 4;
/// More IDs than a list has devices make no sense, a few old ones may be there.
const MAX_BLOCKED: usize = 64 * 16;
const MAX_PATH: usize = 4096;
/// What the command "file" gives back.
const MAX_FILE_REF: usize = 4096;
/// How long the game before this one may take to end.
const PATIENCE: Duration = Duration::from_secs(10);

struct Session {
    account: Account,
    store: Store,
    trust: Trust,
    courier: Courier,
    /// The safety numbers this game has shown: only what the player saw can be "compared".
    shown: HashMap<Account, String>,
}

type Sessions = HashMap<jlong, Arc<Mutex<Session>>>;

/// Java gets a number and never a pointer: an old or wrong one is an error and nothing worse.
static SESSIONS: LazyLock<Mutex<Sessions>> = LazyLock::new(Default::default);
static NEXT: AtomicI64 = AtomicI64::new(1);

/// What goes back to Java.
enum Failure {
    Known(Error),
    Jni,
}

impl From<Error> for Failure {
    fn from(error: Error) -> Self {
        Failure::Known(error)
    }
}

impl From<jni::errors::Error> for Failure {
    fn from(_: jni::errors::Error) -> Self {
        Failure::Jni
    }
}

type Result<T> = std::result::Result<T, Failure>;

struct Throw;

impl<T: Default> ErrorPolicy<T, Failure> for Throw {
    type Captures<'local: 'method, 'method> = ();

    fn on_error<'local: 'method, 'method>(env: &mut Env<'local>, _: &mut (), failure: Failure) -> jni::errors::Result<T> {
        let code = match failure {
            Failure::Known(Error::Unavailable) => jni_str!("unavailable"),
            Failure::Known(Error::Locked) => jni_str!("locked"),
            Failure::Known(Error::Newer) => jni_str!("newer"),
            Failure::Known(Error::Corrupt) => jni_str!("corrupt"),
            Failure::Known(Error::Invalid) => jni_str!("invalid"),
            Failure::Known(Error::NotTrusted) => jni_str!("not_trusted"),
            Failure::Known(Error::Io) | Failure::Jni => jni_str!("io"),
        };
        throw(env, code);
        Ok(T::default())
    }

    fn on_panic<'local: 'method, 'method>(
        env: &mut Env<'local>,
        _: &mut (),
        _: Box<dyn std::any::Any + Send + 'static>,
    ) -> jni::errors::Result<T> {
        throw(env, jni_str!("unavailable"));
        Ok(T::default())
    }
}

fn throw(env: &mut Env, code: &JNIStr) {
    if env.exception_check() {
        return;
    }
    // FindClass uses the class loader of Native; the one of the thread may know nothing of Lumora
    if let Ok(class) = env.find_class(jni_str!("dev/lumora/social/e2ee/E2eeException")) {
        let _ = env.throw_new(&class, code);
    }
}

fn session(handle: jlong) -> Result<Arc<Mutex<Session>>> {
    let sessions = SESSIONS.lock().map_err(|_| Error::Unavailable)?;
    Ok(sessions.get(&handle).ok_or(Error::Unavailable)?.clone())
}

/// Runs one operation; after a panic the session stays closed, its state is not known any more.
fn with<T>(handle: jlong, run: impl FnOnce(&mut Session) -> Result<T>) -> Result<T> {
    let session = session(handle)?;
    let mut session = session.lock().map_err(|_| Error::Unavailable)?;
    run(&mut session)
}

/// The length is checked before anything is copied.
fn bytes(env: &Env, array: &JByteArray, max: usize) -> Result<Vec<u8>> {
    if array.is_null() || array.len(env)? > max {
        return Err(Error::Invalid.into());
    }
    Ok(env.convert_byte_array(array)?)
}

fn fixed<const N: usize>(env: &Env, array: &JByteArray) -> Result<[u8; N]> {
    bytes(env, array, N)?.try_into().map_err(|_| Error::Invalid.into())
}

/// Tries again while another process has the database: the keys can be read only once, so Java cannot.
fn patient<T>(limit: Duration, mut open: impl FnMut() -> std::result::Result<T, Error>) -> std::result::Result<T, Error> {
    let end = Instant::now() + limit;
    loop {
        match open() {
            Err(Error::Locked) if Instant::now() < end => std::thread::sleep(Duration::from_millis(100)),
            result => return result,
        }
    }
}

/// A panic message could contain anything and would go to the log of the game.
fn silence() {
    static ONCE: Once = Once::new();
    ONCE.call_once(|| std::panic::set_hook(Box::new(|_| {})));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_abi(_env: EnvUnowned, _class: JClass) -> jint {
    ABI
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_selfTest(_env: EnvUnowned, _class: JClass) -> bool {
    silence();
    std::panic::catch_unwind(lumora_e2ee::self_test).unwrap_or(false)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_open<'l>(mut env: EnvUnowned<'l>, _class: JClass<'l>, dir: JString<'l>) -> jlong {
    silence();
    env.with_env(|env| -> Result<jlong> {
        if dir.is_null() {
            return Err(Error::Invalid.into());
        }
        let dir = dir.try_to_string(env)?;
        let dir = Path::new(&dir);
        if dir.as_os_str().len() > MAX_PATH || !dir.is_absolute() {
            return Err(Error::Invalid.into());
        }
        let keys = keys::read()?;
        let store = patient(PATIENCE, || Store::open(&dir.join("game.db"), &keys.game, &keys.account))?;
        let trust = Trust::open(&dir.join("trust.db"), &keys.trust, &keys.account)?;
        let handle = NEXT.fetch_add(1, Ordering::Relaxed);
        let session = Session { account: keys.account, store, trust, courier: Courier::new(), shown: HashMap::new() };
        SESSIONS.lock().map_err(|_| Error::Unavailable)?.insert(handle, Arc::new(Mutex::new(session)));
        Ok(handle)
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_close<'l>(mut env: EnvUnowned<'l>, _class: JClass<'l>, handle: jlong) {
    env.with_env(|_| -> Result<()> {
        // a call that is still running keeps the session until it ends
        let closed = SESSIONS.lock().map_err(|_| Error::Unavailable)?.remove(&handle);
        drop(closed);
        Ok(())
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_account<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<_> {
        let account = with(handle, |session| Ok(session.account))?;
        Ok(env.byte_array_from_slice(&account)?)
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_deviceId<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<_> {
        let id = with(handle, |session| Ok(session.store.device().id))?;
        Ok(env.byte_array_from_slice(&id)?)
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_signHello<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    challenge: JByteArray<'l>,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<_> {
        let challenge = fixed(env, &challenge)?;
        let signature = with(handle, |session| Ok(session.store.sign_hello(&challenge)?))?;
        Ok(env.byte_array_from_slice(&signature)?)
    })
    .resolve::<Throw>()
}

/// Also deletes what has expired: whoever fills up the packages comes by regularly.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_keyPackages<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    n: jint,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<_> {
        let n = usize::try_from(n).ok().filter(|n| (1..=MAX_PACKAGES).contains(n)).ok_or(Error::Invalid)?;
        let packages = with(handle, |session| {
            session.store.drop_expired(now_ms())?;
            Ok(session.store.key_packages(n)?)
        })?;
        let mut out = Vec::with_capacity(packages.iter().map(|package| 4 + package.len()).sum());
        for package in &packages {
            out.extend_from_slice(&(package.len() as u32).to_be_bytes());
            out.extend_from_slice(package);
        }
        Ok(env.byte_array_from_slice(&out)?)
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_lastResort<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<_> {
        let package = with(handle, |session| Ok(session.store.last_resort()?))?;
        Ok(env.byte_array_from_slice(&package)?)
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_packageCount<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
) -> jint {
    env.with_env(|_| -> Result<jint> {
        let count = with(handle, |session| Ok(session.store.package_count()?))?;
        Ok(jint::try_from(count).unwrap_or(jint::MAX))
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_trustCheck<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    uuid: JByteArray<'l>,
    list: JByteArray<'l>,
    sig: JByteArray<'l>,
    blocked: JByteArray<'l>,
) -> jint {
    env.with_env(|env| -> Result<jint> {
        let uuid = fixed(env, &uuid)?;
        let (blocked, rest) = {
            let ids = bytes(env, &blocked, MAX_BLOCKED)?;
            let (ids, rest) = ids.as_chunks::<16>();
            (ids.to_vec(), rest.len())
        };
        if rest != 0 {
            return Err(Error::Invalid.into());
        }
        let data = IdentityData { list: bytes(env, &list, MAX_LIST)?, sig: fixed::<64>(env, &sig)?.to_vec(), blocked };
        Ok(match with(handle, |session| Ok(session.trust.check(&uuid, &data)?))? {
            Verdict::First => 0,
            Verdict::Same => 1,
            Verdict::NewDevices => 2,
            Verdict::Changed { was_verified: false } => 3,
            Verdict::Changed { was_verified: true } => 4,
            Verdict::Rollback => 5,
            Verdict::Back => 6,
        })
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_trustAccept<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    uuid: JByteArray<'l>,
) {
    env.with_env(|env| -> Result<()> {
        let uuid = fixed(env, &uuid)?;
        with(handle, |session| {
            // whether the own identity may change is for the launcher to decide
            if uuid == session.account {
                return Err(Error::NotTrusted.into());
            }
            Ok(session.trust.accept(&uuid)?)
        })
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_trustKeep<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    uuid: JByteArray<'l>,
) {
    env.with_env(|env| -> Result<()> {
        let uuid = fixed(env, &uuid)?;
        with(handle, |session| {
            // like trustAccept
            if uuid == session.account {
                return Err(Error::NotTrusted.into());
            }
            Ok(session.trust.keep(&uuid)?)
        })
    })
    .resolve::<Throw>()
}

/// `true` needs a `safetyNumber` of this player before, and it must still be the same.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_trustVerified<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    uuid: JByteArray<'l>,
    verified: bool,
) {
    env.with_env(|env| -> Result<()> {
        let uuid = fixed(env, &uuid)?;
        with(handle, |session| {
            if !verified {
                return Ok(session.trust.clear_verified(&uuid)?);
            }
            let number = session.shown.get(&uuid).ok_or(Error::NotTrusted)?;
            Ok(session.trust.set_verified(&uuid, number)?)
        })
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_trustState<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    uuid: JByteArray<'l>,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<_> {
        let uuid = fixed(env, &uuid)?;
        let state = with(handle, |session| Ok(session.trust.state(&uuid)?))?;
        let state = state.map(|contact| {
            let bits = u8::from(contact.verified) | u8::from(contact.unaccepted) << 1 | u8::from(contact.was_verified) << 2;
            [1, bits]
        });
        Ok(env.byte_array_from_slice(state.as_ref().map_or(&[][..], |state| state))?)
    })
    .resolve::<Throw>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_safetyNumber<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    uuid: JByteArray<'l>,
) -> JString<'l> {
    env.with_env(|env| -> Result<_> {
        let uuid = fixed(env, &uuid)?;
        let number = with(handle, |session| {
            let number = session.trust.safety_number(&uuid)?;
            session.shown.insert(uuid, number.clone());
            Ok(number)
        })?;
        Ok(env.new_string(number)?)
    })
    .resolve::<Throw>()
}

/// Everything about the chats, see `lumora_e2ee::run`: JSON in UTF-8 on both sides.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_chat<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    handle: jlong,
    command: JByteArray<'l>,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<_> {
        let command = serde_json::from_slice(&bytes(env, &command, MAX_COMMAND)?).map_err(|_| Error::Invalid)?;
        let answer = with(handle, |session| {
            let Session { store, trust, courier, .. } = session;
            Ok(lumora_e2ee::run(courier, store, trust, &command, uptime_ms())?)
        })?;
        Ok(env.byte_array_from_slice(&serde_json::to_vec(&answer).map_err(|_| Error::Io)?)?)
    })
    .resolve::<Throw>()
}

/// Encrypts a file for the server: `u32 length · what a message has to say about it as JSON · the encrypted file`. Needs no
/// session, so nothing waits for a big one.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_sealFile<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    name: JByteArray<'l>,
    data: JByteArray<'l>,
) -> JByteArray<'l> {
    silence();
    env.with_env(|env| -> Result<_> {
        let name = String::from_utf8(bytes(env, &name, MAX_PATH)?).map_err(|_| Error::Invalid)?;
        let sealed = lumora_e2ee::seal_file(&name, bytes(env, &data, MAX_FILE)?)?;
        let about = serde_json::to_vec(&sealed.file.json()).map_err(|_| Error::Io)?;
        let mut out = Vec::with_capacity(4 + about.len() + sealed.data.len());
        out.extend_from_slice(&(about.len() as u32).to_be_bytes());
        out.extend_from_slice(&about);
        out.extend_from_slice(&sealed.data);
        Ok(env.byte_array_from_slice(&out)?)
    })
    .resolve::<Throw>()
}

/// Decrypts what the server sent. `file`: what the command "file" gave back. `picture`: only if it is one, and nothing else in it.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_lumora_social_e2ee_Native_openFile<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    file: JByteArray<'l>,
    data: JByteArray<'l>,
    picture: bool,
) -> JByteArray<'l> {
    silence();
    env.with_env(|env| -> Result<_> {
        let file = serde_json::from_slice(&bytes(env, &file, MAX_FILE_REF)?).map_err(|_| Error::Invalid)?;
        let file = FileRef::from_json(&file)?;
        let data = bytes(env, &data, sealed_size(MAX_FILE))?;
        Ok(if picture {
            env.byte_array_from_slice(&lumora_e2ee::open_picture(&file, &data)?)?
        } else {
            env.byte_array_from_slice(&lumora_e2ee::open_file(&file, &data)?)?
        })
    })
    .resolve::<Throw>()
}

/// Not the clock of the computer, which the player can change.
fn uptime_ms() -> u64 {
    static START: LazyLock<Instant> = LazyLock::new(Instant::now);
    START.elapsed().as_millis() as u64
}

fn now_ms() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |time| time.as_millis() as u64)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn waits_only_for_another_process() {
        let mut tries = 0;
        let opened = patient(PATIENCE, || {
            tries += 1;
            if tries < 3 { Err(Error::Locked) } else { Ok(tries) }
        });
        assert_eq!(opened, Ok(3));
        assert_eq!(patient(Duration::from_millis(250), || Err::<(), _>(Error::Locked)), Err(Error::Locked));
        let mut tries = 0;
        let broken = patient(PATIENCE, || {
            tries += 1;
            Err::<(), _>(Error::Corrupt)
        });
        assert_eq!((broken, tries), (Err(Error::Corrupt), 1));
    }
}
