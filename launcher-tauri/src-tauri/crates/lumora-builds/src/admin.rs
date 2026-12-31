//! The REST API for the moderation and the limits of Lumora Social (`/api/v1/admin/social`). Whether the account may do
//! something is decided by the server with every request.

use std::time::Duration;

use reqwest::Method;
use serde_json::value::RawValue;
use serde_json::{json, Value};

use crate::api::ReleaseApi;
use crate::error::{Error, Result};

const MAX: usize = 4 << 20;
const TIME: Duration = Duration::from_secs(45);

#[derive(Clone, Debug, PartialEq)]
pub enum Admin {
    /// Open reports, the newest first; `before`: older than this one.
    Reports { before: Option<i64> },
    CloseReport { id: i64, note: String },
    /// Lets a file of a report be loaded once.
    ReportedFile { id: i64, file: String },
    /// Every punishment of a player, also lifted ones.
    Sanctions { uuid: String },
    /// `expires`: end in ms, 0 = for good.
    Punish { uuid: String, kind: &'static str, reason: String, expires: i64 },
    Lift { id: i64 },
    /// What a player wrote for the profile.
    Profile { uuid: String },
    /// Takes away the text, the links and the servers of a profile.
    ClearProfile { uuid: String },
    Settings,
    Set { key: String, value: i64 },
}

impl Admin {
    fn route(&self) -> Result<(Method, String, Option<Value>)> {
        let player = |uuid: &str, what: &str| -> Result<String> {
            let hex = uuid.len() == 32 && uuid.bytes().all(|b| b.is_ascii_hexdigit());
            hex.then(|| format!("admin/social/users/{uuid}/{what}")).ok_or(Error::NotFound)
        };
        Ok(match self {
            Admin::Reports { before } => {
                let older = before.map(|b| format!("&before={b}")).unwrap_or_default();
                (Method::GET, format!("admin/social/reports?status=open{older}"), None)
            }
            Admin::CloseReport { id, note } => {
                (Method::PATCH, format!("admin/social/reports/{id}"), Some(json!({"status": "closed", "note": note})))
            }
            Admin::ReportedFile { id, file } => {
                let hex = file.len() == 32 && file.bytes().all(|b| b.is_ascii_hexdigit());
                let path = hex.then(|| format!("admin/social/reports/{id}/files/{file}")).ok_or(Error::NotFound)?;
                (Method::POST, path, None)
            }
            Admin::Sanctions { uuid } => (Method::GET, player(uuid, "sanctions")?, None),
            Admin::Profile { uuid } => (Method::GET, player(uuid, "profile")?, None),
            Admin::ClearProfile { uuid } => (Method::DELETE, player(uuid, "profile")?, None),
            Admin::Punish { uuid, kind, reason, expires } => {
                (Method::POST, player(uuid, "sanctions")?, Some(json!({"kind": kind, "reason": reason, "expires": expires})))
            }
            Admin::Lift { id } => (Method::DELETE, format!("admin/social/sanctions/{id}"), None),
            Admin::Settings => (Method::GET, "admin/social/settings".into(), None),
            Admin::Set { key, value } => (Method::PATCH, "admin/social/settings".into(), Some(json!({"key": key, "value": value}))),
        })
    }
}

impl ReleaseApi {
    /// Like [`ReleaseApi::own`]: only with a session of exactly the account `uuid`.
    pub async fn admin(&self, uuid: &str, what: &Admin) -> Result<Option<Box<RawValue>>> {
        let (method, path, body) = what.route()?;
        let changes = method != Method::GET;
        let answer = self.ask(uuid, method, &path, body.as_ref(), changes, MAX);
        tokio::time::timeout(TIME, answer).await.map_err(|_| Error::Network("no answer".into()))?
    }
}
