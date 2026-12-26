//! Client of the release API (`/api/v1`). What the account may see is decided by the server alone.

use std::sync::{OnceLock, RwLock};
use std::time::Duration;

use base64::Engine;
use futures_util::future::BoxFuture;
use reqwest::header::RANGE;
use serde::{Deserialize, Serialize};
use url::Url;

use crate::error::{Error, Result};
use crate::manifest::{valid_id, valid_sha256, Channel};

const MAX_ANSWER: usize = 8 << 20;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Status {
    Draft,
    #[default]
    Active,
    Deprecated,
    /// No longer installed automatically.
    Withdrawn,
    /// Must not start.
    Blocked,
    Archived,
}

/// What the server says about a build. Unlike the manifest this may change.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct BuildInfo {
    pub build_id: String,
    pub build_number: u64,
    pub version: String,
    pub status: Status,
    /// The build the server recommends for the channel.
    pub recommended: bool,
    pub commit: String,
    pub created: String,
    pub data_schema_version: u32,
    pub minecraft_versions: Vec<String>,
    pub description: String,
    pub notes: String,
    pub known_bugs: Vec<String>,
}

#[derive(Deserialize)]
struct Channels {
    channels: Vec<ChannelEntry>,
}

#[derive(Deserialize)]
struct ChannelEntry {
    id: String,
}

#[derive(Deserialize)]
struct Builds {
    builds: Vec<BuildInfo>,
}

#[derive(Deserialize)]
struct SignedManifest {
    manifest: String,
    signature: String,
}

/// Signs the same account in again, with [`ReleaseApi::challenge`] and [`ReleaseApi::sign_in`].
type Renew = Box<dyn Fn() -> BoxFuture<'static, ()> + Send + Sync>;

/// The session of the signed-in account. The server ends it after an hour, and when it restarts.
#[derive(Clone, PartialEq)]
enum Session {
    None,
    Active(String),
    /// Refused by the server: what needs a permission has to sign in again.
    Ended,
}

pub struct ReleaseApi {
    http: reqwest::Client,
    base: Url,
    session: RwLock<Session>,
    renew: OnceLock<Renew>,
    /// Several downloads may notice the end of the session at once; only one of them signs in.
    renewing: tokio::sync::Mutex<()>,
}

impl ReleaseApi {
    /// `base` ends with `/api/v1/`. Only https, except for a server on this computer (development, tests).
    pub fn new(http: reqwest::Client, base: &str) -> Result<Self> {
        let base = Url::parse(base).map_err(|e| Error::Network(e.to_string()))?;
        let local = matches!(base.host_str(), Some("127.0.0.1" | "localhost"));
        if !(base.scheme() == "https" || (base.scheme() == "http" && local)) || !base.path().ends_with('/') {
            return Err(Error::Network("the release server needs an https address ending with /".into()));
        }
        Ok(Self { http, base, session: RwLock::new(Session::None), renew: OnceLock::new(), renewing: tokio::sync::Mutex::default() })
    }

    /// The short-lived session of the signed-in account; none: only what everyone may see.
    pub fn set_token(&self, token: Option<String>) {
        *self.session.write().unwrap_or_else(|e| e.into_inner()) = token.map_or(Session::None, Session::Active);
    }

    /// How to sign in again when the session ended. Only the first call counts.
    pub fn on_session_end(&self, renew: impl Fn() -> BoxFuture<'static, ()> + Send + Sync + 'static) {
        let _ = self.renew.set(Box::new(renew));
    }

    fn session(&self) -> Session {
        self.session.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    /// Whether there is a session again after it ended.
    async fn renewed(&self) -> bool {
        let Some(renew) = self.renew.get() else { return false };
        let _one = self.renewing.lock().await;
        if self.session() == Session::Ended {
            renew().await;
        }
        matches!(self.session(), Session::Active(_))
    }

    async fn get(&self, path: &str, from: u64) -> Result<reqwest::Response> {
        let url = self.base.join(path).map_err(|e| Error::Network(e.to_string()))?;
        let mut tried = false;
        loop {
            let session = self.session();
            let mut r = self.http.get(url.clone());
            if let Session::Active(t) = &session {
                r = r.bearer_auth(t);
            }
            if from > 0 {
                r = r.header(RANGE, format!("bytes={from}-"));
            }
            let res = send(r).await?;
            if res.status().as_u16() == 401 {
                match session {
                    // what everyone may see still works without a session
                    Session::Active(_) => {
                        let mut now = self.session.write().unwrap_or_else(|e| e.into_inner());
                        // another request may have signed in again meanwhile
                        if *now == session {
                            *now = Session::Ended;
                        }
                        continue;
                    }
                    Session::Ended if !tried => {
                        tried = true;
                        if self.renewed().await {
                            continue;
                        }
                    }
                    _ => {}
                }
            }
            return check(res);
        }
    }

    /// Starts a sign-in: the random server id that the account joins at Mojang, as for an online-mode server. The hash of
    /// a Minecraft server never starts with a zero, this id always does: one that does not is refused.
    pub async fn challenge(&self, name: &str) -> Result<String> {
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct Challenge {
            server_id: String,
        }
        let c: Challenge = self.post("session/challenge", &serde_json::json!({ "name": name })).await?;
        let hex = c.server_id.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'));
        if !hex || c.server_id.len() != 40 || !c.server_id.starts_with('0') {
            return Err(Error::NotAllowed);
        }
        Ok(c.server_id)
    }

    /// Finishes the sign-in after the join; the session is used from now on. Returns the permissions of the account.
    pub async fn sign_in(&self, server_id: &str, uuid: &str) -> Result<Vec<String>> {
        #[derive(Deserialize)]
        struct Session {
            token: String,
            permissions: Vec<String>,
        }
        let s: Session = self.post("session", &serde_json::json!({ "serverId": server_id, "uuid": uuid })).await?;
        self.set_token(Some(s.token));
        Ok(s.permissions)
    }

    async fn post<T: serde::de::DeserializeOwned>(&self, path: &str, body: &serde_json::Value) -> Result<T> {
        let url = self.base.join(path).map_err(|e| Error::Network(e.to_string()))?;
        read(check(send(self.http.post(url).json(body)).await?)?).await
    }

    async fn json<T: serde::de::DeserializeOwned>(&self, path: &str) -> Result<T> {
        read(self.get(path, 0).await?).await
    }
}

/// Waits for the start of the answer at most 30 seconds; a file itself may take longer.
async fn send(r: reqwest::RequestBuilder) -> Result<reqwest::Response> {
    Ok(tokio::time::timeout(Duration::from_secs(30), r.send()).await.map_err(|_| Error::Network("no answer".into()))??)
}

async fn read<T: serde::de::DeserializeOwned>(mut res: reqwest::Response) -> Result<T> {
    let mut body = Vec::new();
    while let Some(chunk) = tokio::time::timeout(Duration::from_secs(20), res.chunk()).await.map_err(|_| Error::Network("no answer".into()))?? {
        body.extend_from_slice(&chunk);
        if body.len() > MAX_ANSWER {
            return Err(Error::Network("the answer is too large".into()));
        }
    }
    serde_json::from_slice(&body).map_err(|e| Error::Network(e.to_string()))
}

impl ReleaseApi {

    /// The channels this account may use.
    pub async fn channels(&self) -> Result<Vec<Channel>> {
        let list: Channels = self.json("channels").await?;
        Ok(Channel::ALL.into_iter().filter(|c| list.channels.iter().any(|e| e.id == c.id())).collect())
    }

    pub async fn builds(&self, channel: Channel) -> Result<Vec<BuildInfo>> {
        let list: Builds = self.json(&format!("builds?channel={}", channel.id())).await?;
        Ok(list.builds.into_iter().filter(|b| valid_id(&b.build_id)).collect())
    }

    /// The exact signed bytes and the signature. Nothing is checked here, see [`crate::Manifest::open`].
    pub async fn manifest(&self, channel: Channel, id: &str) -> Result<(Vec<u8>, String)> {
        if !valid_id(id) {
            return Err(Error::NotFound);
        }
        let m: SignedManifest = self.json(&format!("builds/{}/{id}/manifest", channel.id())).await?;
        let bytes = base64::engine::general_purpose::STANDARD.decode(m.manifest).map_err(|e| Error::Manifest(e.to_string()))?;
        Ok((bytes, m.signature))
    }

    /// The content of a file, from byte `from` on. The server may ignore that and answer 200 with the whole file.
    pub(crate) async fn file(&self, sha256: &str, from: u64) -> Result<reqwest::Response> {
        if !valid_sha256(sha256) {
            return Err(Error::NotFound);
        }
        self.get(&format!("files/{sha256}"), from).await
    }
}

fn check(r: reqwest::Response) -> Result<reqwest::Response> {
    match r.status().as_u16() {
        200 | 206 => Ok(r),
        401 | 403 => Err(Error::NotAllowed),
        404 => Err(Error::NotFound),
        s => Err(Error::Http(s)),
    }
}
