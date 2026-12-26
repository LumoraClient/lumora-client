//! Microsoft account sign-in for Minecraft: Java Edition, the documented chain as in the Java launcher:
//! Microsoft identity platform (consumers tenant, scope `XboxLive.signin offline_access`) → Xbox Live user token →
//! XSTS for `rp://api.minecraftservices.com/` → Minecraft Services login, licence and profile check.
//! Lumora's Azure app is a public client: PKCE, no client secret. Tokens are never logged.

pub mod loopback;

use std::time::{Duration, SystemTime, UNIX_EPOCH};

use base64::engine::general_purpose::{URL_SAFE, URL_SAFE_NO_PAD};
use base64::Engine;
use rand::RngExt;
use serde::Serialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use tokio_util::sync::CancellationToken;

use crate::accounts::Session;
use loopback::LoopbackReceiver;

/// Lumora's Azure application (client) ID: a public identifier, no secret (same as `AppIds` in the Java launcher).
pub const MICROSOFT_CLIENT_ID: &str = "54473e32-df8f-42e9-a649-9419b0dab9d3";
const SCOPE: &str = "XboxLive.signin offline_access";
const BROWSER_LOGIN_TIMEOUT: Duration = Duration::from_secs(10 * 60);

#[derive(Clone, Debug)]
pub struct Endpoints {
    pub device_code: String,
    pub token: String,
    pub authorize: String,
    pub xbox_user: String,
    pub xsts: String,
    pub mc_login: String,
    pub mc_entitlements: String,
    pub mc_profile: String,
}

impl Endpoints {
    pub fn official() -> Self {
        let ms = "https://login.microsoftonline.com/consumers/oauth2/v2.0";
        let mc = "https://api.minecraftservices.com";
        Self {
            device_code: format!("{ms}/devicecode"),
            token: format!("{ms}/token"),
            authorize: format!("{ms}/authorize"),
            xbox_user: "https://user.auth.xboxlive.com/user/authenticate".into(),
            xsts: "https://xsts.auth.xboxlive.com/xsts/authorize".into(),
            mc_login: format!("{mc}/authentication/login_with_xbox"),
            mc_entitlements: format!("{mc}/entitlements/mcstore"),
            mc_profile: format!("{mc}/minecraft/profile"),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Reason {
    Cancelled,
    Expired,
    Declined,
    Network,
    NoXboxAccount,
    XboxRegionBlocked,
    ChildAccount,
    XboxOther,
    AppNotApproved,
    NotConfigured,
    NotOwned,
    NoProfile,
    InvalidResponse,
    SessionInvalid,
}

/// Sign-in error: a language key of the shared `auth.*` texts plus its arguments (never a token).
#[derive(Clone, Debug, Serialize)]
pub struct AuthError {
    pub reason: Reason,
    pub key: &'static str,
    pub args: Vec<String>,
}

impl AuthError {
    fn new(reason: Reason, key: &'static str, args: &[&dyn ToString]) -> Self {
        Self { reason, key, args: args.iter().map(|a| a.to_string()).collect() }
    }

    /// The services did not answer as they should (network, HTTP status): the same sign-in may work later. Everything
    /// else is a fact about the session or the account.
    pub fn temporary(&self) -> bool {
        matches!(self.reason, Reason::Network | Reason::InvalidResponse) || matches!(self.key, "auth.xbl_failed" | "auth.xsts_failed")
    }
}

impl std::fmt::Display for AuthError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{:?} ({}{})", self.reason, self.key, if self.args.is_empty() { String::new() } else { format!(" {:?}", self.args) })
    }
}

/// What the user has to do in the code flow: open `verification_uri` and enter `user_code`.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DevicePrompt {
    pub user_code: String,
    pub verification_uri: String,
    pub expires_in: u64,
}

pub struct Authenticator {
    http: reqwest::Client,
    ep: Endpoints,
    client_id: String,
    min_poll: Duration,
}

impl Authenticator {
    pub fn new(http: reqwest::Client) -> Self {
        Self::with(http, Endpoints::official(), MICROSOFT_CLIENT_ID.into(), Duration::from_secs(1))
    }

    pub fn with(http: reqwest::Client, ep: Endpoints, client_id: String, min_poll: Duration) -> Self {
        Self { http, ep, client_id, min_poll }
    }

    /// Browser sign-in: authorization code flow with PKCE (RFC 7636) and a loopback redirect, the flow Microsoft
    /// documents for desktop apps. `open` receives the Microsoft sign-in URL and opens it in the system browser.
    pub async fn sign_in_browser(
        &self,
        open: impl FnOnce(&str) -> Result<(), String>,
        cancel: &CancellationToken,
    ) -> Result<Session, AuthError> {
        let verifier = random_url_safe(48);
        let challenge = URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
        let state = random_url_safe(24);
        let mut receiver = LoopbackReceiver::start(state.clone())
            .await
            .map_err(|e| AuthError::new(Reason::Network, "auth.loopback_failed", &[&e]))?;
        let redirect_uri = receiver.redirect_uri();
        let mut url = url::Url::parse(&self.ep.authorize).map_err(|_| invalid())?;
        url.query_pairs_mut()
            .append_pair("client_id", &self.client_id)
            .append_pair("response_type", "code")
            .append_pair("redirect_uri", &redirect_uri)
            .append_pair("response_mode", "query")
            .append_pair("scope", SCOPE)
            .append_pair("state", &state)
            .append_pair("code_challenge", &challenge)
            .append_pair("code_challenge_method", "S256")
            .append_pair("prompt", "select_account");
        open(url.as_str()).map_err(|e| AuthError::new(Reason::Network, "auth.browser_failed", &[&e]))?;
        let result = tokio::select! {
            r = receiver.next() => r,
            _ = cancel.cancelled() => return Err(cancelled()),
            _ = tokio::time::sleep(BROWSER_LOGIN_TIMEOUT) => None,
        };
        drop(receiver);
        let q = result.ok_or_else(|| AuthError::new(Reason::Expired, "auth.browser_timeout", &[]))?;
        if let Some(err) = q.get("error") {
            if err == "access_denied" || err == "consent_required" {
                return Err(AuthError::new(Reason::Declined, "auth.browser_declined", &[]));
            }
            return Err(ms_error(&json!({ "error": err, "error_description": q.get("error_description") })));
        }
        let code = q.get("code").ok_or_else(invalid)?;
        let tok = self
            .post_form(
                &self.ep.token,
                &[
                    ("grant_type", "authorization_code"),
                    ("client_id", &self.client_id),
                    ("code", code),
                    ("redirect_uri", &redirect_uri),
                    ("code_verifier", &verifier),
                    ("scope", SCOPE),
                ],
                "token",
            )
            .await?;
        if tok.get("error").is_some() {
            return Err(ms_error(&tok));
        }
        self.cancellable(cancel, self.complete(&tok)).await
    }

    /// Device code sign-in, for when no browser opens or the sign-in happens on another device.
    pub async fn sign_in_device(
        &self,
        prompt: impl FnOnce(DevicePrompt),
        cancel: &CancellationToken,
    ) -> Result<Session, AuthError> {
        let dc = self
            .post_form(&self.ep.device_code, &[("client_id", &self.client_id), ("scope", SCOPE)], "device code")
            .await?;
        if dc.get("error").is_some() {
            return Err(ms_error(&dc));
        }
        let device_code = str_field(&dc, "device_code")?;
        let expires = dc.get("expires_in").and_then(Value::as_u64).unwrap_or(900);
        let interval = dc.get("interval").and_then(Value::as_u64).unwrap_or(5);
        prompt(DevicePrompt {
            user_code: str_field(&dc, "user_code")?,
            verification_uri: str_field(&dc, "verification_uri")?,
            expires_in: expires,
        });
        let deadline = tokio::time::Instant::now() + Duration::from_secs(expires);
        let mut wait = Duration::from_secs(interval).max(self.min_poll);
        loop {
            if tokio::time::Instant::now() >= deadline {
                return Err(AuthError::new(Reason::Expired, "auth.code_expired", &[]));
            }
            tokio::select! {
                _ = tokio::time::sleep(wait) => {}
                _ = cancel.cancelled() => return Err(cancelled()),
            }
            let tok = self
                .post_form(
                    &self.ep.token,
                    &[
                        ("grant_type", "urn:ietf:params:oauth:grant-type:device_code"),
                        ("client_id", &self.client_id),
                        ("device_code", &device_code),
                    ],
                    "token",
                )
                .await?;
            match tok.get("error").and_then(Value::as_str) {
                None => return self.cancellable(cancel, self.complete(&tok)).await,
                Some("authorization_pending") => {}
                Some("slow_down") => wait += Duration::from_secs(5),
                Some("authorization_declined") => return Err(AuthError::new(Reason::Declined, "auth.declined", &[])),
                Some("expired_token") => return Err(AuthError::new(Reason::Expired, "auth.code_expired", &[])),
                Some(_) => return Err(ms_error(&tok)),
            }
        }
    }

    /// Silent refresh with the stored Microsoft refresh token.
    pub async fn refresh(&self, previous: &Session) -> Result<Session, AuthError> {
        let Some(rt) = previous.ms_refresh_token.as_deref() else {
            return Err(AuthError::new(Reason::SessionInvalid, "auth.no_saved", &[]));
        };
        let tok = self
            .post_form(
                &self.ep.token,
                &[("grant_type", "refresh_token"), ("client_id", &self.client_id), ("refresh_token", rt), ("scope", SCOPE)],
                "token refresh",
            )
            .await?;
        match tok.get("error").and_then(Value::as_str) {
            None => self.complete(&tok).await,
            Some("invalid_grant") | Some("interaction_required") => {
                Err(AuthError::new(Reason::SessionInvalid, "auth.saved_expired", &[]))
            }
            Some(_) => Err(ms_error(&tok)),
        }
    }

    async fn cancellable(
        &self,
        cancel: &CancellationToken,
        f: impl std::future::Future<Output = Result<Session, AuthError>>,
    ) -> Result<Session, AuthError> {
        tokio::select! {
            r = f => r,
            _ = cancel.cancelled() => Err(cancelled()),
        }
    }

    /// Microsoft token → Xbox Live → XSTS → Minecraft, then licence and profile.
    async fn complete(&self, tok: &Value) -> Result<Session, AuthError> {
        let ms_access = str_field(tok, "access_token")?;
        let ms_refresh = tok.get("refresh_token").and_then(Value::as_str).map(str::to_owned);

        let (status, xbl) = self
            .post_json(
                &self.ep.xbox_user,
                &json!({
                    "Properties": { "AuthMethod": "RPS", "SiteName": "user.auth.xboxlive.com", "RpsTicket": format!("d={ms_access}") },
                    "RelyingParty": "http://auth.xboxlive.com",
                    "TokenType": "JWT"
                }),
                "Xbox Live",
            )
            .await?;
        if status != 200 {
            return Err(AuthError::new(Reason::XboxOther, "auth.xbl_failed", &[&status]));
        }
        let xbl_token = str_field(&xbl, "Token")?;
        let uhs = xbl
            .pointer("/DisplayClaims/xui/0/uhs")
            .and_then(Value::as_str)
            .ok_or_else(|| AuthError::new(Reason::InvalidResponse, "auth.bad_xbl", &[]))?
            .to_owned();

        let (status, xsts) = self
            .post_json(
                &self.ep.xsts,
                &json!({
                    "Properties": { "SandboxId": "RETAIL", "UserTokens": [xbl_token] },
                    "RelyingParty": "rp://api.minecraftservices.com/",
                    "TokenType": "JWT"
                }),
                "XSTS",
            )
            .await?;
        if status == 401 {
            return Err(xsts_error(&xsts));
        }
        if status != 200 {
            return Err(AuthError::new(Reason::XboxOther, "auth.xsts_failed", &[&status]));
        }
        let xsts_token = str_field(&xsts, "Token")?;

        let (status, mc) = self
            .post_json(&self.ep.mc_login, &json!({ "identityToken": format!("XBL3.0 x={uhs};{xsts_token}") }), "Minecraft login")
            .await?;
        if status == 403 {
            return Err(AuthError::new(Reason::AppNotApproved, "auth.mc_403", &[]));
        }
        if status != 200 {
            return Err(AuthError::new(Reason::InvalidResponse, "auth.mc_failed", &[&status]));
        }
        let mc_token = str_field(&mc, "access_token")?;
        let mc_expires = mc.get("expires_in").and_then(Value::as_i64).unwrap_or(86400);

        let (status, ent) = self.get(&self.ep.mc_entitlements, &mc_token, "entitlements").await?;
        if status != 200 {
            return Err(AuthError::new(Reason::InvalidResponse, "auth.license_failed", &[&status]));
        }
        let owned = ent.get("items").and_then(Value::as_array).is_some_and(|items| {
            items.iter().any(|i| matches!(i.get("name").and_then(Value::as_str), Some("game_minecraft" | "product_minecraft")))
        });
        if !owned {
            return Err(AuthError::new(Reason::NotOwned, "auth.no_license", &[]));
        }

        let (status, profile) = self.get(&self.ep.mc_profile, &mc_token, "profile").await?;
        if status == 404 {
            return Err(AuthError::new(Reason::NoProfile, "auth.no_profile", &[]));
        }
        if status != 200 {
            return Err(AuthError::new(Reason::InvalidResponse, "auth.profile_failed", &[&status]));
        }
        let username = str_field(&profile, "name")?;
        let session = Session {
            uuid: str_field(&profile, "id")?,
            xuid: Some(xuid_from_jwt(&mc_token)),
            access_token: Some(mc_token),
            access_token_expires_at: now_secs() + mc_expires,
            ms_refresh_token: ms_refresh,
            username,
        };
        log::info!("Signed in as {}", session.username);
        Ok(session)
    }

    async fn post_form(&self, url: &str, form: &[(&str, &str)], what: &str) -> Result<Value, AuthError> {
        let resp = self.http.post(url).form(form).send().await.map_err(|e| network(what, &e))?;
        let status = resp.status().as_u16();
        let body: Value = resp.json().await.unwrap_or(Value::Null);
        if body.get("error").is_some() {
            // OAuth error document (Microsoft also sends it with 5xx); mapped by the caller.
            return Ok(body);
        }
        if status >= 500 {
            return Err(AuthError::new(Reason::Network, "auth.ms_unreachable", &[&status]));
        }
        if status != 200 {
            return Err(AuthError::new(Reason::InvalidResponse, "auth.bad_response_step", &[&what, &status]));
        }
        Ok(body)
    }

    async fn post_json(&self, url: &str, body: &Value, what: &str) -> Result<(u16, Value), AuthError> {
        let resp = self
            .http
            .post(url)
            .header("Accept", "application/json")
            .json(body)
            .send()
            .await
            .map_err(|e| network(what, &e))?;
        let status = resp.status().as_u16();
        Ok((status, resp.json().await.unwrap_or(Value::Null)))
    }

    async fn get(&self, url: &str, bearer: &str, what: &str) -> Result<(u16, Value), AuthError> {
        let resp = self
            .http
            .get(url)
            .bearer_auth(bearer)
            .header("Accept", "application/json")
            .send()
            .await
            .map_err(|e| network(what, &e))?;
        let status = resp.status().as_u16();
        Ok((status, resp.json().await.unwrap_or(Value::Null)))
    }
}

fn now_secs() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0)
}

fn random_url_safe(bytes: usize) -> String {
    let mut b = vec![0u8; bytes];
    rand::rng().fill(&mut b[..]);
    URL_SAFE_NO_PAD.encode(b)
}

fn cancelled() -> AuthError {
    AuthError::new(Reason::Cancelled, "auth.cancelled", &[])
}

fn invalid() -> AuthError {
    AuthError::new(Reason::InvalidResponse, "auth.invalid_response", &[])
}

fn network(what: &str, e: &reqwest::Error) -> AuthError {
    // Only the kind of failure, not reqwest's message (which contains the URL).
    let detail = if e.is_timeout() {
        "timeout".to_owned()
    } else if e.is_connect() {
        "connect".to_owned()
    } else {
        std::error::Error::source(e).map(|s| s.to_string()).unwrap_or_else(|| "request".into())
    };
    AuthError::new(Reason::Network, "auth.network", &[&what, &detail])
}

fn str_field(v: &Value, key: &str) -> Result<String, AuthError> {
    v.get(key)
        .and_then(Value::as_str)
        .map(str::to_owned)
        .ok_or_else(|| AuthError::new(Reason::InvalidResponse, "auth.missing_field", &[&key]))
}

fn xsts_error(body: &Value) -> AuthError {
    let code = body.get("XErr").and_then(Value::as_u64).unwrap_or(0);
    match code {
        2148916233 => AuthError::new(Reason::NoXboxAccount, "auth.no_xbox", &[]),
        2148916235 => AuthError::new(Reason::XboxRegionBlocked, "auth.xbox_region", &[]),
        2148916236 | 2148916237 => AuthError::new(Reason::XboxOther, "auth.xbox_age", &[]),
        2148916238 => AuthError::new(Reason::ChildAccount, "auth.xbox_child", &[]),
        _ => AuthError::new(Reason::XboxOther, "auth.xsts_declined", &[&code]),
    }
}

fn ms_error(body: &Value) -> AuthError {
    let err = body.get("error").and_then(Value::as_str).unwrap_or("unknown");
    let desc = body.get("error_description").and_then(Value::as_str).unwrap_or("");
    let code = desc
        .find("AADSTS")
        .map(|i| {
            let digits: String = desc[i + 6..].chars().take_while(char::is_ascii_digit).collect();
            format!("AADSTS{digits}")
        })
        .filter(|c| c.len() > 6)
        .unwrap_or_else(|| err.to_owned());
    if err == "invalid_client" || err == "unauthorized_client" || desc.contains("AADSTS700016") {
        AuthError::new(Reason::NotConfigured, "auth.app_rejected", &[&code])
    } else if err == "temporarily_unavailable" {
        AuthError::new(Reason::Network, "auth.ms_temporary", &[&code])
    } else {
        AuthError::new(Reason::InvalidResponse, "auth.ms_failed", &[&code])
    }
}

/// The `xuid` claim of the (unverified) Minecraft JWT; only used as a launch argument.
pub fn xuid_from_jwt(jwt: &str) -> String {
    let payload = jwt.split('.').nth(1).unwrap_or("");
    let bytes = URL_SAFE_NO_PAD.decode(payload).or_else(|_| URL_SAFE.decode(payload)).unwrap_or_default();
    serde_json::from_slice::<Value>(&bytes)
        .ok()
        .and_then(|v| v.get("xuid").map(|x| x.as_str().map(str::to_owned).unwrap_or_else(|| x.to_string())))
        .unwrap_or_else(|| "0".into())
}

#[cfg(test)]
mod tests;
