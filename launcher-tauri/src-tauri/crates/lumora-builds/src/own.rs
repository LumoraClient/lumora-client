//! The REST API about the own social account (`/api/v1/me`). It lives here because it uses the session of the release
//! server; the answers belong to the caller.

use std::borrow::Cow;
use std::time::Duration;

use reqwest::Method;
use serde::Deserialize;
use serde_json::value::RawValue;

use crate::api::{body, by_status, send, ReleaseApi};
use crate::error::{Error, Result};

const MAX_ERROR: usize = 64 << 10;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Own<'a> {
    /// Name, rank, punishments, a deletion that was asked for.
    Overview,
    /// Everything the server stores about the account.
    Export,
    /// Asks for the deletion.
    Delete,
    /// Keeps the account after all.
    Keep,
    /// The open connections of the account.
    Sessions,
    /// Ends one of them.
    EndSession(&'a str),
}

impl Own<'_> {
    fn route(self) -> Result<(Method, Cow<'static, str>)> {
        Ok(match self {
            Own::Overview => (Method::GET, "me".into()),
            Own::Export => (Method::GET, "me/export".into()),
            Own::Delete => (Method::DELETE, "me".into()),
            Own::Keep => (Method::POST, "me/restore".into()),
            Own::Sessions => (Method::GET, "me/sessions".into()),
            Own::EndSession(id) if valid_id(id) => (Method::DELETE, format!("me/sessions/{id}").into()),
            Own::EndSession(_) => return Err(Error::NotFound),
        })
    }

    /// Size of the answer at most, and the time for all of it.
    fn limits(self) -> (usize, Duration) {
        match self {
            Own::Export => (64 << 20, Duration::from_secs(600)),
            _ => (1 << 20, Duration::from_secs(45)),
        }
    }
}

#[derive(Deserialize)]
struct Answer {
    data: Option<Box<RawValue>>,
}

#[derive(Deserialize)]
struct Refusal {
    error: Reason,
}

#[derive(Deserialize)]
struct Reason {
    code: String,
    #[serde(default)]
    args: Vec<serde_json::Value>,
}

impl ReleaseApi {
    /// Asks about the account `uuid`, only with a session of exactly this account: another one may be active by now.
    /// [`Error::NotSignedIn`] means that [`ReleaseApi::sign_in`] is needed first. The data is None when the server did
    /// what was asked but its answer says nothing readable.
    pub async fn own(&self, uuid: &str, what: Own<'_>) -> Result<Option<Box<RawValue>>> {
        let (max, time) = what.limits();
        let (method, path) = what.route()?;
        let changes = matches!(what, Own::Delete | Own::Keep | Own::EndSession(_));
        let answer = self.ask(uuid, method, &path, None, changes, max);
        tokio::time::timeout(time, answer).await.map_err(|_| Error::Network("no answer".into()))?
    }

    /// `changes`: the request does something on the server, not only ask.
    pub(crate) async fn ask(
        &self,
        uuid: &str,
        method: Method,
        path: &str,
        json: Option<&serde_json::Value>,
        changes: bool,
        max: usize,
    ) -> Result<Option<Box<RawValue>>> {
        let token = self.token_of(uuid).ok_or(Error::NotSignedIn)?;
        let mut request = self.request(method, path)?.bearer_auth(&token);
        if let Some(json) = json {
            request = request.json(json);
        }
        let res = send(request).await?;
        match res.status().as_u16() {
            200..=299 => {}
            401 => {
                self.session_refused(&token);
                return Err(Error::NotSignedIn);
            }
            _ => return Err(refusal(res).await),
        }
        let answer = body(res, max).await.and_then(|b| serde_json::from_slice::<Answer>(&b).map_err(Error::unreadable));
        match answer {
            // done on the server, whatever became of the answer
            Err(_) if changes => Ok(None),
            answer => Ok(answer?.data),
        }
    }
}

/// Why the server refused; one that does not know the route (older) or a proxy only has a status.
async fn refusal(res: reqwest::Response) -> Error {
    let wait = res.headers().get("retry-after").and_then(|v| v.to_str().ok()?.trim().parse().ok());
    let by_status = by_status(res.status().as_u16());
    let Ok(raw) = body(res, MAX_ERROR).await else { return by_status };
    match serde_json::from_slice::<Refusal>(&raw) {
        Ok(Refusal { error: Reason { code, args } }) if valid_code(&code) => {
            let args = args.into_iter().map(|a| a.as_str().map_or_else(|| a.to_string(), Into::into)).collect();
            Error::Refused { code, args, retry_after: wait }
        }
        _ => by_status,
    }
}

/// An id of the server that may be part of an address.
fn valid_id(id: &str) -> bool {
    (1..=64).contains(&id.len()) && id.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_'))
}

fn valid_code(code: &str) -> bool {
    (1..=64).contains(&code.len()) && code.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'.' | b'_'))
}
