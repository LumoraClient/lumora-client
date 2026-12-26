//! The whole way from the release server to the installed build, against a local HTTP server.

use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use base64::{engine::general_purpose::STANDARD as B64, Engine};
use ed25519_dalek::{Signer, SigningKey};
use lumora_builds::manager::Sources;
use lumora_builds::*;
use serde_json::json;
use sha2::{Digest, Sha256};
use wiremock::matchers::{header, method, path};
use wiremock::{Mock, MockServer, Request, ResponseTemplate};

const P: Channel = Channel::Production;

fn key(seed: u8) -> SigningKey {
    SigningKey::from_bytes(&[seed; 32])
}

fn public(k: &SigningKey) -> String {
    let mut der = vec![0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00];
    der.extend(k.verifying_key().to_bytes());
    B64.encode(der)
}

fn sha(data: &[u8]) -> String {
    hex::encode(Sha256::digest(data))
}

fn all() -> Selection {
    Selection::version("26.3", None)
}

struct Server {
    http: MockServer,
    builds: Mutex<Vec<serde_json::Value>>,
}

impl Server {
    async fn start() -> Self {
        Self { http: MockServer::start().await, builds: Mutex::default() }
    }

    fn signed(channel: Channel, id: &str, number: u64, files: &[(&str, &[u8])], k: &SigningKey) -> (Vec<u8>, String) {
        let files: Vec<_> = files.iter().map(|(p, d)| {
            let mut f = json!({"path": p, "sha256": sha(d), "size": d.len()});
            if let Some(mc) = p.strip_prefix("client-") {
                f["minecraft"] = json!([mc.trim_end_matches(".jar")]);
            }
            f
        }).collect();
        let m = json!({"manifestVersion": 1, "channel": channel.id(), "buildId": id, "buildNumber": number, "version": id,
            "created": "2026-12-23T00:00:00Z", "dataSchemaVersion": 1, "files": files});
        let bytes = serde_json::to_vec(&m).unwrap();
        let sig = B64.encode(k.sign(&bytes).to_bytes());
        (bytes, sig)
    }

    async fn publish(&self, id: &str, number: u64, files: &[(&str, &[u8])]) {
        let (bytes, sig) = Self::signed(P, id, number, files, &key(1));
        self.manifest(id, bytes, sig).await;
        for (_, d) in files {
            self.file(d).await;
        }
        self.builds.lock().unwrap().push(json!({"buildId": id, "buildNumber": number, "version": id, "status": "active"}));
    }

    async fn manifest(&self, id: &str, bytes: Vec<u8>, sig: String) {
        Mock::given(method("GET")).and(path(format!("/api/v1/builds/production/{id}/manifest")))
            .respond_with(ResponseTemplate::new(200).set_body_json(json!({"manifest": B64.encode(bytes), "signature": sig})))
            .mount(&self.http).await;
    }

    async fn file(&self, data: &[u8]) {
        let body = data.to_vec();
        Mock::given(method("GET")).and(path(format!("/api/v1/files/{}", sha(data))))
            .respond_with(move |r: &Request| {
                let from = r.headers.get("range").and_then(|v| v.to_str().ok()?.strip_prefix("bytes=")?.strip_suffix('-')?.parse::<usize>().ok());
                match from {
                    Some(n) => ResponseTemplate::new(206).insert_header("Content-Range", format!("bytes {n}-{}/{}", body.len() - 1, body.len())).set_body_bytes(&body[n..]),
                    None => ResponseTemplate::new(200).set_body_bytes(body.clone()),
                }
            })
            .mount(&self.http).await;
    }

    fn status(&self, id: &str, status: &str) {
        for b in self.builds.lock().unwrap().iter_mut().filter(|b| b["buildId"] == id) {
            b["status"] = json!(status);
        }
    }

    /// Serves the current list; call after every change.
    async fn list(&self) {
        let body = json!({"builds": *self.builds.lock().unwrap()});
        Mock::given(method("GET")).and(path("/api/v1/builds")).respond_with(ResponseTemplate::new(200).set_body_json(body))
            .with_priority(self.next()).mount(&self.http).await;
    }

    fn next(&self) -> u8 {
        static N: std::sync::atomic::AtomicU8 = std::sync::atomic::AtomicU8::new(250);
        N.fetch_sub(1, std::sync::atomic::Ordering::Relaxed)
    }

    fn api(&self) -> ReleaseApi {
        ReleaseApi::new(reqwest::Client::new(), &format!("{}/api/v1/", self.http.uri())).unwrap()
    }

    async fn loaded(&self) -> Vec<String> {
        let reqs = self.http.received_requests().await.unwrap();
        reqs.iter().filter_map(|r| r.url.path().strip_prefix("/api/v1/files/").map(Into::into)).collect()
    }
}

fn manager(dir: &Path) -> BuildManager {
    let keys = Keys::new(&[&public(&key(1))], &[&public(&key(2))]).unwrap();
    BuildManager::open(Layout::new(dir), keys, "0.4.0")
        .with_downloads(DownloadManager::new(Layout::new(dir).downloads()).with_backoff(Duration::from_millis(1)))
}

fn from(api: &ReleaseApi) -> Sources<'_> {
    Sources { api: Some(api), ..Default::default() }
}

#[tokio::test]
async fn update_loads_only_what_changed_and_keeps_the_old_build() {
    let (s, d) = (Server::start().await, tempfile::tempdir().unwrap());
    let (voice, old, new, other) = (b"voice, unchanged".as_slice(), b"client 0.3.3".as_slice(), b"client 0.3.4!".as_slice(), b"other version".as_slice());
    s.publish("0.3.3", 33, &[("voice.jar", voice), ("client-26.3.jar", old)]).await;
    s.list().await;
    let (m, api) = (manager(d.path()), s.api());
    let settings = d.path().join("data/shared/config/lumora-client.json");
    std::fs::create_dir_all(settings.parent().unwrap()).unwrap();
    std::fs::write(&settings, "mine").unwrap();
    assert_eq!(m.update(P, &all(), &from(&api)).await.unwrap().as_deref(), Some("0.3.3"));
    assert_eq!(s.loaded().await.len(), 2);

    s.publish("0.3.4", 34, &[("voice.jar", voice), ("client-26.3.jar", new), ("client-1.8.9.jar", other)]).await;
    s.list().await;
    let seen = Arc::new(Mutex::new(Progress::default()));
    let to = seen.clone();
    let src = Sources { progress: Some(Arc::new(move |p| *to.lock().unwrap() = p)), ..from(&api) };
    assert_eq!(m.update(P, &all(), &src).await.unwrap().as_deref(), Some("0.3.4"));
    assert_eq!(s.loaded().await[2..], [sha(new)], "neither the unchanged file nor another Minecraft version");
    assert_eq!(*seen.lock().unwrap(), Progress { done: new.len() as u64, total: new.len() as u64 });
    assert_eq!(m.update(P, &all(), &from(&api)).await.unwrap(), None, "already up to date");

    let ids: Vec<_> = m.installed(P).into_iter().map(|b| (b.manifest.build_id, b.active)).collect();
    assert_eq!(ids, [("0.3.4".to_string(), true), ("0.3.3".to_string(), false)]);
    m.choose(P, "0.3.3", &all()).await.unwrap();
    let (_, files) = m.ready(P, "0.3.3", &all()).await.unwrap();
    assert_eq!(std::fs::read(files.join("client-26.3.jar")).unwrap(), old);
    assert_eq!(m.update(P, &all(), &from(&api)).await.unwrap(), None, "the player's choice stays");
    assert_eq!(s.loaded().await.len(), 3, "going back loads nothing");
    assert_eq!(std::fs::read_to_string(&settings).unwrap(), "mine");
    // the choice survives a restart
    assert_eq!(manager(d.path()).channel(P).active.as_deref(), Some("0.3.3"));
}

#[tokio::test]
async fn failed_update_leaves_the_old_build_active() {
    let (s, d) = (Server::start().await, tempfile::tempdir().unwrap());
    s.publish("1.0.0", 1, &[("a.jar", b"one")]).await;
    s.list().await;
    let (m, api) = (manager(d.path()), s.api());
    m.update(P, &all(), &from(&api)).await.unwrap();
    // the server delivers something else than the manifest says
    let (bytes, sig) = Server::signed(P, "1.0.1", 2, &[("a.jar", b"two"), ("b.jar", b"three")], &key(1));
    s.manifest("1.0.1", bytes, sig).await;
    s.file(b"three").await;
    Mock::given(path(format!("/api/v1/files/{}", sha(b"two")))).respond_with(ResponseTemplate::new(200).set_body_bytes(b"bad".as_slice())).mount(&s.http).await;
    s.builds.lock().unwrap().push(json!({"buildId": "1.0.1", "buildNumber": 2, "status": "active"}));
    s.list().await;
    assert!(matches!(m.update(P, &all(), &from(&api)).await, Err(Error::Checksum(f)) if f == "a.jar"));
    assert_eq!(m.channel(P).active.as_deref(), Some("1.0.0"));
    assert_eq!(m.installed(P).len(), 1, "nothing half installed is offered");
    m.ready(P, "1.0.0", &all()).await.unwrap();
}

#[tokio::test]
async fn refuses_wrong_signatures_channels_and_changed_builds() {
    let d = tempfile::tempdir().unwrap();
    let m = manager(d.path());
    std::fs::create_dir_all(d.path().join("shipped")).unwrap();
    std::fs::write(d.path().join("shipped/a.jar"), b"one").unwrap();
    let src = Sources { folders: vec![d.path().join("shipped")], ..Default::default() };
    let files: &[(&str, &[u8])] = &[("a.jar", b"one")];
    let try_install = |ch: Channel, id: &'static str, signed: (Vec<u8>, String)| {
        let (m, src) = (&m, &src);
        async move { m.install(ch, id, (&signed.0, &signed.1), &all(), src).await }
    };
    // the snapshot key cannot sign a production build
    assert!(matches!(try_install(P, "1.0", Server::signed(P, "1.0", 1, files, &key(2))).await, Err(Error::Signature)));
    // correctly signed, but another build or channel than asked for
    assert!(matches!(try_install(P, "1.1", Server::signed(P, "1.0", 1, files, &key(1))).await, Err(Error::Manifest(_))));
    assert!(matches!(try_install(P, "abc12", Server::signed(Channel::Snapshot, "abc12", 1, files, &key(1))).await, Err(Error::Manifest(_))));
    let mut changed = Server::signed(P, "1.0", 1, files, &key(1));
    changed.0.push(b' ');
    assert!(matches!(try_install(P, "1.0", changed).await, Err(Error::Signature)));
    assert!(matches!(try_install(P, "1.0", Server::signed(P, "1.0", 1, &[("../a.jar", b"one")], &key(1))).await, Err(Error::Manifest(_))));
    assert!(matches!(try_install(P, "1.0", Server::signed(P, "1.0", 1, &[("a.jar", b"one"), ("A.jar", b"one")], &key(1))).await, Err(Error::Manifest(_))));
    // shipped files need no server
    try_install(P, "1.0", Server::signed(P, "1.0", 1, files, &key(1))).await.unwrap();
    assert!(matches!(try_install(P, "1.0", Server::signed(P, "1.0", 9, files, &key(1))).await, Err(Error::Changed(_))));
    try_install(Channel::Snapshot, "abc12", Server::signed(Channel::Snapshot, "abc12", 1, files, &key(2))).await.unwrap();
    assert_eq!((m.installed(P).len(), m.installed(Channel::Snapshot).len()), (1, 1));
}

#[tokio::test]
async fn resumes_an_interrupted_download() {
    let (s, d) = (Server::start().await, tempfile::tempdir().unwrap());
    let data: Vec<u8> = (0..200_000u32).map(|i| (i % 251) as u8).collect();
    s.publish("1.0", 1, &[("big.jar", &data)]).await;
    s.list().await;
    let parts = Layout::new(d.path()).downloads();
    std::fs::create_dir_all(&parts).unwrap();
    std::fs::write(parts.join(format!("{}.part", sha(&data))), &data[..150_000]).unwrap();
    let (m, api) = (manager(d.path()), s.api());
    m.update(P, &all(), &from(&api)).await.unwrap();
    let reqs = s.http.received_requests().await.unwrap();
    let file = reqs.iter().find(|r| r.url.path().contains("/files/")).unwrap();
    assert_eq!(file.headers.get("range").unwrap(), "bytes=150000-");
    assert_eq!(std::fs::read_dir(parts).unwrap().count(), 0);
}

#[tokio::test]
async fn a_damaged_part_is_loaded_again() {
    let (s, d) = (Server::start().await, tempfile::tempdir().unwrap());
    s.publish("1.0", 1, &[("a.jar", b"0123456789")]).await;
    s.list().await;
    let parts = Layout::new(d.path()).downloads();
    std::fs::create_dir_all(&parts).unwrap();
    std::fs::write(parts.join(format!("{}.part", sha(b"0123456789"))), b"xxxx").unwrap();
    let (m, api) = (manager(d.path()), s.api());
    m.update(P, &all(), &from(&api)).await.unwrap();
    m.ready(P, "1.0", &all()).await.unwrap();
}

#[tokio::test]
async fn repairs_damaged_files_and_adds_another_version() {
    let (s, d) = (Server::start().await, tempfile::tempdir().unwrap());
    s.publish("1.0", 1, &[("a.jar", b"common"), ("client-26.3.jar", b"new"), ("client-1.8.9.jar", b"old")]).await;
    s.list().await;
    let (m, api) = (manager(d.path()), s.api());
    m.update(P, &all(), &from(&api)).await.unwrap();
    let (_, files) = m.ready(P, "1.0", &all()).await.unwrap();
    // also changes the linked file in the store
    std::fs::write(files.join("a.jar"), b"COMMON").unwrap();
    assert!(matches!(m.ready(P, "1.0", &all()).await, Err(Error::NotInstalled(_))));
    let info = m.refresh(&api, P).await.unwrap().remove(0);
    m.install_from_server(P, &info, &all(), &from(&api)).await.unwrap();
    m.ready(P, "1.0", &all()).await.unwrap();
    let old = Selection::version("1.8.9", None);
    assert!(m.ready(P, "1.0", &old).await.is_err());
    m.install_from_server(P, &info, &old, &from(&api)).await.unwrap();
    m.ready(P, "1.0", &old).await.unwrap();
}

#[tokio::test]
async fn withdrawn_and_blocked_builds() {
    let (s, d) = (Server::start().await, tempfile::tempdir().unwrap());
    s.publish("1.0", 1, &[("a.jar", b"one")]).await;
    s.list().await;
    let (m, api) = (manager(d.path()), s.api());
    m.update(P, &all(), &from(&api)).await.unwrap();
    s.publish("1.1", 2, &[("a.jar", b"two")]).await;
    s.list().await;
    m.update(P, &all(), &from(&api)).await.unwrap();
    s.status("1.1", "blocked");
    s.list().await;
    let builds = m.refresh(&api, P).await.unwrap();
    assert!(matches!(m.ready(P, "1.1", &all()).await, Err(Error::Blocked(_))));
    // still known after a restart without a connection
    assert!(matches!(manager(d.path()).ready(P, "1.1", &all()).await, Err(Error::Blocked(_))));
    let back = m.fallback(P, "1.1", &builds).unwrap();
    assert_eq!((back.build_id.as_str(), back.installed), ("1.0", true));
    assert_eq!(m.update(P, &all(), &from(&api)).await.unwrap().as_deref(), Some("1.0"), "a central rollback needs no player");
}

#[tokio::test]
async fn removing_keeps_shared_and_active_files() {
    let (s, d) = (Server::start().await, tempfile::tempdir().unwrap());
    let (m, api) = (manager(d.path()), s.api());
    for (i, id) in ["1.0", "1.1", "1.2"].into_iter().enumerate() {
        s.publish(id, i as u64, &[("same.jar", b"same"), ("a.jar", id.as_bytes())]).await;
        s.list().await;
        m.update(P, &all(), &from(&api)).await.unwrap();
    }
    assert!(matches!(m.remove(P, "1.2", &[]).await, Err(Error::Kept(_))), "active");
    assert!(matches!(m.remove(P, "1.1", &["1.1".into()]).await, Err(Error::Kept(_))), "used");
    assert!(m.remove(P, "../1.1", &[]).await.is_err());
    m.remove(P, "1.1", &[]).await.unwrap();
    let mut left: Vec<_> = FileStore::new(Layout::new(d.path()).store()).list().into_iter().map(|f| f.0).collect();
    left.sort();
    let mut want = vec![sha(b"same"), sha(b"1.0"), sha(b"1.2")];
    want.sort();
    assert_eq!(left, want);
    m.ready(P, "1.0", &all()).await.unwrap();
}

#[tokio::test]
async fn the_open_snapshot_goes_on_under_its_id() {
    const SNAP: Channel = Channel::Snapshot;
    let (s, d) = (Server::start().await, tempfile::tempdir().unwrap());
    let (m, api) = (manager(d.path()), s.api());
    let info = |n| BuildInfo { build_id: "abc12".into(), build_number: n, status: Status::Active, ..Default::default() };
    for f in [b"same".as_slice(), b"first", b"second"] {
        s.file(f).await;
    }
    let one = Server::signed(SNAP, "abc12", 5, &[("same.jar", b"same"), ("a.jar", b"first")], &key(2));
    let two = Server::signed(SNAP, "abc12", 7, &[("same.jar", b"same"), ("a.jar", b"second")], &key(2));
    m.install(SNAP, "abc12", (&one.0, &one.1), &all(), &from(&api)).await.unwrap();
    m.activate(SNAP, "abc12", &all()).await.unwrap();
    m.failed(SNAP, "abc12").unwrap();
    assert!(m.in_use(SNAP, &info(5)) && !m.replaced(SNAP, &info(5)));
    assert!(!m.in_use(SNAP, &info(7)) && m.replaced(SNAP, &info(7)), "newer content under the same id");

    m.install(SNAP, "abc12", (&two.0, &two.1), &all(), &from(&api)).await.unwrap();
    let (manifest, files) = m.ready(SNAP, "abc12", &all()).await.unwrap();
    assert_eq!((manifest.build_number, std::fs::read(files.join("a.jar")).unwrap()), (7, b"second".to_vec()));
    assert_eq!(s.loaded().await.len(), 3, "the unchanged file is not loaded again");
    let now = &m.installed(SNAP)[..];
    assert!(now.len() == 1 && now[0].active && now[0].state.failures == 0 && now[0].state.info.build_number == 7);
    assert_eq!(FileStore::new(Layout::new(d.path()).store()).list().len(), 2, "the old content is gone");
    assert!(matches!(m.install(SNAP, "abc12", (&one.0, &one.1), &all(), &from(&api)).await, Err(Error::Changed(_))), "never back");
}

#[tokio::test]
async fn cancelled_and_forbidden() {
    let (s, d) = (Server::start().await, tempfile::tempdir().unwrap());
    s.publish("1.0", 1, &[("a.jar", b"one")]).await;
    s.list().await;
    let (m, api) = (manager(d.path()), s.api());
    let src = from(&api);
    src.cancel.cancel();
    assert!(matches!(m.update(P, &all(), &src).await, Err(Error::Cancelled)));
    assert!(m.installed(P).is_empty() && m.channel(P).active.is_none());

    Mock::given(path("/api/v1/channels")).and(header("authorization", "Bearer t")).respond_with(ResponseTemplate::new(200).set_body_json(json!({"channels": [{"id": "production"}, {"id": "snapshot"}]}))).mount(&s.http).await;
    Mock::given(path("/api/v1/channels")).respond_with(ResponseTemplate::new(403)).with_priority(9).mount(&s.http).await;
    assert!(matches!(api.channels().await, Err(Error::NotAllowed)));
    api.set_token(Some("t".into()));
    assert_eq!(api.channels().await.unwrap(), Channel::ALL);
    assert!(ReleaseApi::new(reqwest::Client::new(), "http://example.org/api/v1/").is_err());
}

#[test]
fn leftovers_and_broken_state() {
    let d = tempfile::tempdir().unwrap();
    let l = Layout::new(d.path());
    std::fs::create_dir_all(l.channel(P).join(".staging-1.0/files")).unwrap();
    std::fs::create_dir_all(l.state().parent().unwrap()).unwrap();
    std::fs::write(l.state(), "{broken").unwrap();
    let m = manager(d.path());
    assert!(!l.channel(P).join(".staging-1.0").exists());
    m.set_mode(P, Mode::Manual).unwrap();
    assert_eq!(manager(d.path()).channel(P).mode, Mode::Manual);
    assert!(l.state().with_extension("json.broken").exists());
}

#[tokio::test]
async fn clean_up_keeps_only_the_offered_builds() {
    let (s, d) = (Server::start().await, tempfile::tempdir().unwrap());
    let (m, api) = (manager(d.path()), s.api());
    for (i, id) in ["1.0", "1.1", "1.2", "1.3", "1.4", "1.5"].into_iter().enumerate() {
        s.publish(id, i as u64, &[("a.jar", id.as_bytes())]).await;
        s.list().await;
        m.update(P, &all(), &from(&api)).await.unwrap();
        if id == "1.1" {
            m.worked(P, id).unwrap();
        }
    }
    assert_eq!((m.failed(P, "1.5").unwrap(), m.failed(P, "1.5").unwrap()), (1, 2));
    assert_eq!(m.fallback(P, "1.5", &[]).unwrap().build_id, "1.1", "the one that worked last");
    assert_eq!(m.clean_up(P, &["1.5".into(), "1.4".into()], &["1.3".into()]).await, ["1.2", "1.1", "1.0"]);
    assert_eq!(m.clean_up(P, &["1.4".into()], &[]).await, ["1.3"], "the active one always stays");
    let left: Vec<_> = m.installed(P).into_iter().map(|b| b.manifest.build_id).collect();
    assert_eq!(left, ["1.5", "1.4"]);
    // files of an installed build are completed with its own manifest
    let (_, files) = m.ready(P, "1.5", &all()).await.unwrap();
    std::fs::remove_file(files.join("a.jar")).unwrap();
    m.complete(P, "1.5", &all(), &Sources::default()).await.unwrap();
    m.ready(P, "1.5", &all()).await.unwrap();
    m.use_shipped(P).unwrap();
    assert_eq!(m.update(P, &all(), &from(&api)).await.unwrap(), None);
    assert!(m.channel(P).active.is_none());
}

/// Snapshots for the session "new" only, production builds for everyone; sessions that ended are refused everywhere.
async fn sessions() -> (Server, Arc<ReleaseApi>) {
    let s = Server::start().await;
    let answer = |r: &Request| {
        let session = r.headers.get("authorization").map(|v| v.to_str().unwrap().to_string());
        let snapshot = r.url.query() == Some("channel=snapshot") || r.url.path().contains("snapshot");
        match session.as_deref() {
            Some("Bearer new") => ResponseTemplate::new(200),
            Some("Bearer user") if snapshot => ResponseTemplate::new(403),
            None if !snapshot => ResponseTemplate::new(200),
            _ => ResponseTemplate::new(401),
        }
        .set_body_json(json!({"builds": []}))
    };
    Mock::given(method("GET")).and(path("/api/v1/builds")).respond_with(answer).mount(&s.http).await;
    let api = Arc::new(s.api());
    api.set_token(Some("old".into()));
    (s, api)
}

/// Signs in with the next of `tokens` whenever the session ended; returns how often that happened.
fn renew_with(api: &Arc<ReleaseApi>, tokens: &'static [Option<&'static str>]) -> Arc<Mutex<usize>> {
    let (count, weak) = (Arc::new(Mutex::new(0)), Arc::downgrade(api));
    let n = count.clone();
    api.on_session_end(move || {
        let (n, api) = (n.clone(), weak.upgrade().unwrap());
        Box::pin(async move {
            tokio::time::sleep(Duration::from_millis(20)).await;
            let i = *n.lock().unwrap();
            *n.lock().unwrap() = i + 1;
            if let Some(t) = tokens[i.min(tokens.len() - 1)] {
                api.set_token(Some(t.into()));
            }
        })
    });
    count
}

#[tokio::test]
async fn an_ended_session_is_renewed_once_for_all_requests() {
    let (_s, api) = sessions().await;
    let renewed = renew_with(&api, &[Some("new")]);
    // production needs no session: nobody has to sign in again for it
    api.builds(P).await.unwrap();
    assert_eq!(*renewed.lock().unwrap(), 0);
    let (a, b, c) = tokio::join!(api.builds(Channel::Snapshot), api.builds(Channel::Snapshot), api.builds(Channel::Snapshot));
    assert!(a.is_ok() && b.is_ok() && c.is_ok());
    assert_eq!(*renewed.lock().unwrap(), 1);
    // the next session ends as well
    api.set_token(Some("old again".into()));
    api.builds(Channel::Snapshot).await.unwrap();
    assert_eq!(*renewed.lock().unwrap(), 2);
}

#[tokio::test]
async fn a_failed_renewal_is_tried_again_with_the_next_request() {
    let (_s, api) = sessions().await;
    let renewed = renew_with(&api, &[None, Some("also ended"), Some("new")]);
    for n in 1..=2 {
        assert!(matches!(api.builds(Channel::Snapshot).await, Err(Error::NotAllowed)));
        assert_eq!(*renewed.lock().unwrap(), n, "one try per request");
    }
    api.builds(Channel::Snapshot).await.unwrap();
}

#[tokio::test]
async fn without_the_permission_or_an_account_nobody_signs_in_again() {
    let (_s, api) = sessions().await;
    let renewed = renew_with(&api, &[Some("new")]);
    api.set_token(Some("user".into()));
    assert!(matches!(api.builds(Channel::Snapshot).await, Err(Error::NotAllowed)));
    api.set_token(None);
    assert!(matches!(api.builds(Channel::Snapshot).await, Err(Error::NotAllowed)));
    assert_eq!(*renewed.lock().unwrap(), 0);
}
