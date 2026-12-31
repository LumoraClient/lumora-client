//! Reports, punishments and limits for the Lumora team, over the REST API. The page offers it only to accounts the server
//! gave the permission at the sign-in; what counts is what the server says to each request.

use lumora_builds::{Admin, Error};
use lumora_e2ee::FileRef;
use serde::Serialize;
use serde_json::Value;
use tauri::{AppHandle, State};

use super::account::explain;
use super::client::Client;
use super::model::{flag, list, num, text, Failure, ProfileInfo};
use super::rules;
use crate::{AppState, UiError};

type Result<T> = std::result::Result<T, Failure>;

/// The longest punishment with an end: ten years.
const MINUTES_MAX: i64 = 10 * 366 * 24 * 60;

fn plain(key: &str) -> Failure {
    UiError { key: key.into(), args: Vec::new() }.into()
}

#[derive(Default, Serialize)]
pub struct Rights {
    moderate: bool,
    limits: bool,
}

/// Somebody in a report; the name is empty where the server only knows the id.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Who {
    uuid: String,
    name: String,
}

impl Who {
    /// A profile, or only an id.
    fn read(o: &Value, key: &str) -> Option<Self> {
        let v = o.get(key)?;
        let id = v.as_str().unwrap_or_else(|| text(v, "uuid"));
        let name = match text(v, "name") {
            "" => text(o, &format!("{key}Name")),
            n => n,
        };
        Some(Self { uuid: rules::uuid(id)?, name: if rules::valid_name(name) { name.to_string() } else { String::new() } })
    }
}

/// A message the reporter chose to show. The server has checked that it was written like this.
#[derive(Clone, PartialEq, Serialize)]
pub struct Said {
    /// Written by the reporter.
    mine: bool,
    at: i64,
    text: String,
    /// It is what another message was changed to.
    edited: bool,
    files: Vec<FileRef>,
    /// The address of the page a card was made of.
    link: String,
}

#[derive(Clone, PartialEq, Serialize)]
pub struct Report {
    id: i64,
    /// None if that account is gone.
    reporter: Option<Who>,
    target: Who,
    reason: &'static str,
    text: String,
    messages: Vec<Said>,
    created: i64,
}

impl Report {
    pub(super) fn read(o: &Value) -> Option<Self> {
        Some(Self {
            id: Some(num(o, "id")).filter(|id| *id > 0)?,
            reporter: Who::read(o, "reporter"),
            target: Who::read(o, "target")?,
            reason: rules::REPORT_REASONS.iter().find(|r| **r == text(o, "reason")).copied().unwrap_or("other"),
            text: rules::clean(text(o, "text"), rules::REPORT_TEXT_MAX, true),
            messages: list(o, "messages", |m| {
                Some(Said {
                    mine: flag(m, "mine"),
                    at: num(m, "at").max(0),
                    text: rules::clean(text(m, "text"), rules::MESSAGE_CAP, true),
                    edited: flag(m, "edited"),
                    files: list(m, "files", |f| FileRef::from_json(f).ok()),
                    link: rules::clean(text(m, "link"), lumora_e2ee::MAX_ADDRESS, false),
                })
            }),
            created: num(o, "created").max(0),
        })
    }
}

/// A punishment as the team sees it: also lifted ones and those that are over.
#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Entry {
    id: i64,
    kind: &'static str,
    reason: String,
    by: Option<Who>,
    issued: i64,
    /// 0 = for good.
    expires: i64,
    /// 0 = not lifted.
    lifted: i64,
    lifted_by: Option<Who>,
}

impl Entry {
    pub(super) fn read(o: &Value) -> Option<Self> {
        Some(Self {
            id: Some(num(o, "id")).filter(|id| *id > 0)?,
            kind: kind(text(o, "kind"))?,
            reason: rules::clean(text(o, "reason"), 500, true),
            by: Who::read(o, "by"),
            issued: num(o, "issued").max(0),
            expires: num(o, "expires").max(0),
            lifted: num(o, "lifted").max(0),
            lifted_by: Who::read(o, "liftedBy"),
        })
    }
}

fn kind(k: &str) -> Option<&'static str> {
    ["warning", "mute", "ban"].into_iter().find(|x| *x == k)
}

/// A limit of the server; the key names it, like in its settings table.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Limit {
    key: String,
    value: i64,
    standard: i64,
    min: i64,
    max: i64,
}

impl Limit {
    pub(super) fn read(o: &Value) -> Option<Self> {
        let key = Some(text(o, "key")).filter(|k| limit_key(k))?.to_string();
        Some(Self { key, value: num(o, "value"), standard: num(o, "default"), min: num(o, "min"), max: num(o, "max") })
    }
}

fn limit_key(k: &str) -> bool {
    (1..=64).contains(&k.len()) && k.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'.' | b'_'))
}

async fn ask(app: &AppHandle, client: &Client, what: Admin) -> Result<Option<Value>> {
    let answer = crate::builds::social_admin(app, client.uuid(), &what).await?;
    let data = answer.map_err(|e| match e {
        Error::NotAllowed => plain("social.server.not_allowed"),
        e => explain(e),
    })?;
    // an unreadable answer: what was asked for is done, the page looks again
    Ok(data.and_then(|d| serde_json::from_str(&d).ok()))
}

async fn read<T>(app: &AppHandle, client: &Client, what: Admin, key: &str, one: impl Fn(&Value) -> Option<T>) -> Result<Vec<T>> {
    let data = ask(app, client, what).await?.filter(|d| d.get(key).is_some_and(Value::is_array));
    data.map(|d| list(&d, key, one)).ok_or_else(|| plain("social.account.error.unreadable"))
}

/// Only an account with a rank of the team is asked about at the server: for everybody else there is no reason to sign in.
#[tauri::command]
pub async fn social_rights(app: AppHandle, state: State<'_, AppState>) -> Result<Rights> {
    let Some(client) = state.social.get().filter(|c| matches!(c.rank(), "team" | "founder")) else { return Ok(Rights::default()) };
    let (moderate, limits) = crate::builds::social_rights(&app, client.uuid()).await?;
    Ok(Rights { moderate, limits })
}

#[tauri::command]
pub async fn social_reports(app: AppHandle, state: State<'_, AppState>, me: String, before: Option<i64>) -> Result<Vec<Report>> {
    let client = state.social.of(&me)?;
    let reports = read(&app, &client, Admin::Reports { before }, "reports", Report::read).await?;
    for report in &reports {
        report.messages.iter().for_each(|m| client.files.reported(report.id, &m.files));
    }
    Ok(reports)
}

/// The ticket for a file of a report.
pub(super) async fn open_file(app: &AppHandle, client: &Client, report: i64, id: &str) -> Result<Value> {
    let file = rules::uuid(id).ok_or_else(|| plain("social.server.file.gone"))?;
    ask(app, client, Admin::ReportedFile { id: report, file }).await?.ok_or_else(|| plain("social.server.file.gone"))
}

#[tauri::command]
pub async fn social_report_close(app: AppHandle, state: State<'_, AppState>, me: String, id: i64, note: String) -> Result<()> {
    let client = state.social.of(&me)?;
    let note = rules::clean(&note, 500, true);
    ask(&app, &client, Admin::CloseReport { id, note }).await.map(|_| ())
}

#[tauri::command]
pub async fn social_sanctions(app: AppHandle, state: State<'_, AppState>, me: String, uuid: String) -> Result<Vec<Entry>> {
    let client = state.social.of(&me)?;
    let uuid = rules::uuid(&uuid).ok_or_else(|| plain("social.server.not_found"))?;
    read(&app, &client, Admin::Sanctions { uuid }, "sanctions", Entry::read).await
}

/// `minutes`: how long, None = for good.
#[tauri::command]
pub async fn social_punish(
    app: AppHandle,
    state: State<'_, AppState>,
    me: String,
    uuid: String,
    kind: String,
    reason: String,
    minutes: Option<i64>,
) -> Result<()> {
    let client = state.social.of(&me)?;
    let invalid = || plain("social.server.sanction.invalid");
    let uuid = rules::uuid(&uuid).ok_or_else(invalid)?;
    let kind = self::kind(&kind).ok_or_else(invalid)?;
    let reason = rules::clean(&reason, 500, false);
    if reason.is_empty() {
        return Err(plain("social.moderation.reason_required"));
    }
    let expires = match minutes {
        None => 0,
        Some(m) if (1..=MINUTES_MAX).contains(&m) => crate::game::stats::now_millis() as i64 + m * 60_000,
        Some(_) => return Err(invalid()),
    };
    ask(&app, &client, Admin::Punish { uuid, kind, reason, expires }).await.map(|_| ())
}

/// What a player wrote for the profile, for looking into a report.
#[tauri::command]
pub async fn social_profile_of(app: AppHandle, state: State<'_, AppState>, me: String, uuid: String) -> Result<ProfileInfo> {
    let client = state.social.of(&me)?;
    let uuid = rules::uuid(&uuid).ok_or_else(|| plain("social.server.not_found"))?;
    let data = ask(&app, &client, Admin::Profile { uuid }).await?;
    let profile = data.as_ref().and_then(|d| d.get("profile")).filter(|p| p.is_object()).map(ProfileInfo::read);
    profile.ok_or_else(|| plain("social.account.error.unreadable"))
}

#[tauri::command]
pub async fn social_profile_clear(app: AppHandle, state: State<'_, AppState>, me: String, uuid: String) -> Result<()> {
    let client = state.social.of(&me)?;
    let uuid = rules::uuid(&uuid).ok_or_else(|| plain("social.server.not_found"))?;
    ask(&app, &client, Admin::ClearProfile { uuid }).await.map(|_| ())
}

#[tauri::command]
pub async fn social_lift(app: AppHandle, state: State<'_, AppState>, me: String, id: i64) -> Result<()> {
    let client = state.social.of(&me)?;
    ask(&app, &client, Admin::Lift { id }).await.map(|_| ())
}

#[tauri::command]
pub async fn social_limits(app: AppHandle, state: State<'_, AppState>, me: String) -> Result<Vec<Limit>> {
    let client = state.social.of(&me)?;
    read(&app, &client, Admin::Settings, "settings", Limit::read).await
}

/// Changes one limit; the answer are all of them as they are now.
#[tauri::command]
pub async fn social_limit_set(app: AppHandle, state: State<'_, AppState>, me: String, key: String, value: i64) -> Result<Vec<Limit>> {
    let client = state.social.of(&me)?;
    if !limit_key(&key) {
        return Err(plain("social.server.limits.unknown_key"));
    }
    match ask(&app, &client, Admin::Set { key, value }).await? {
        Some(d) if d.get("settings").is_some_and(Value::is_array) => Ok(list(&d, "settings", Limit::read)),
        _ => read(&app, &client, Admin::Settings, "settings", Limit::read).await,
    }
}
