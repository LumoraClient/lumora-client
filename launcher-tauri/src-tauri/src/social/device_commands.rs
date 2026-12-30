//! Commands of "Geräte und Schlüssel". Each one names the account it is meant for: another one may be active by now.

use lumora_builds::Own;
use serde::Serialize;
use serde_json::Value;
use tauri::{AppHandle, State};
use zeroize::Zeroizing;

use super::account::ask;
use super::devices::{self, Devices, Pc, Recovery, Safety};
use super::model::{num, text, Failure};
use super::rules;
use crate::e2ee::pc::Decision;
use crate::{AppState, UiError};

type Result<T> = std::result::Result<T, Failure>;

/// An open connection of the own account.
#[derive(Debug, PartialEq, Eq, Serialize)]
pub struct Session {
    id: String,
    /// `launcher` or `game`
    kind: String,
    since: i64,
    /// The PC in the signed list, None for one without a device.
    pc: Option<String>,
    own: bool,
}

pub(super) fn sessions(data: Option<&str>, own: Option<&str>, devices: &Devices) -> Option<Vec<Session>> {
    let data: Value = serde_json::from_str(data?).ok()?;
    let one = |o: &Value| {
        let (id, kind) = (text(o, "id"), text(o, "kind"));
        (!id.is_empty()).then(|| Session {
            id: id.into(),
            kind: kind.into(),
            since: num(o, "since"),
            pc: devices.pc_of(text(o, "device")),
            own: own == Some(id),
        })
    };
    Some(data.get("sessions")?.as_array()?.iter().filter_map(one).collect())
}

#[tauri::command]
pub async fn social_sessions(app: AppHandle, state: State<'_, AppState>, me: String) -> Result<Vec<Session>> {
    let client = state.social.of(&me)?;
    let data = ask(&app, &client, Own::Sessions).await?;
    let own = client.devices.session();
    let unreadable = || UiError { key: "social.account.error.unreadable".into(), args: Vec::new() };
    Ok(sessions(data.as_deref(), own.as_deref(), &client.devices).ok_or_else(unreadable)?)
}

#[tauri::command]
pub async fn social_session_end(app: AppHandle, state: State<'_, AppState>, me: String, id: String) -> Result<()> {
    let client = state.social.of(&me)?;
    ask(&app, &client, Own::EndSession(&id)).await.map(|_| ())
}

#[tauri::command]
pub async fn social_devices(state: State<'_, AppState>, me: String) -> Result<Vec<Pc>> {
    devices::all(&*state.social.of(&me)?).await
}

#[tauri::command]
pub async fn social_devices_set_up(state: State<'_, AppState>, me: String, name: String, replace: bool) -> Result<()> {
    devices::set_up(&state.social.of(&me)?, &name, replace).await
}

#[tauri::command]
pub async fn social_devices_join(state: State<'_, AppState>, me: String, name: String) -> Result<()> {
    devices::join(&state.social.of(&me)?, &name).await
}

#[tauri::command]
pub async fn social_devices_join_cancel(state: State<'_, AppState>, me: String) -> Result<()> {
    devices::cancel_join(&state.social.of(&me)?).await
}

#[tauri::command]
pub async fn social_devices_restore(
    state: State<'_, AppState>,
    me: String,
    name: String,
    key: String,
    dropped: Vec<String>,
) -> Result<()> {
    let key = Zeroizing::new(key);
    devices::restore(&state.social.of(&me)?, &name, key, &dropped).await
}

/// This PC has the identity the server shows, but was blocked, removed, damaged, or had replaced it.
#[tauri::command]
pub async fn social_devices_reclaim(state: State<'_, AppState>, me: String, name: String, dropped: Vec<String>) -> Result<()> {
    devices::reclaim(&state.social.of(&me)?, &name, &dropped).await
}

/// The player typed the code of this PC himself.
#[tauri::command]
pub async fn social_devices_joined(state: State<'_, AppState>, me: String) -> Result<()> {
    devices::confirm_joined(&state.social.of(&me)?).await
}

/// He did not: this PC stops being a device and keeps its keys.
#[tauri::command]
pub async fn social_devices_not_joined(state: State<'_, AppState>, me: String) -> Result<()> {
    devices::not_joined(&state.social.of(&me)?).await
}

/// The player knows the PCs with these devices.
#[tauri::command]
pub async fn social_devices_recognize(state: State<'_, AppState>, me: String, devices: Vec<String>) -> Result<()> {
    devices::recognize(&state.social.of(&me)?, devices).await
}

/// Back to an identity from before that is kept on this PC.
#[tauri::command]
pub async fn social_identity_old_use(state: State<'_, AppState>, me: String, name: String, dropped: Vec<String>) -> Result<()> {
    devices::use_old(&state.social.of(&me)?, &name, &dropped).await
}

#[tauri::command]
pub async fn social_identity_old_forget(state: State<'_, AppState>, me: String) -> Result<()> {
    devices::forget_old(&state.social.of(&me)?).await
}

#[tauri::command]
pub async fn social_devices_give_up(state: State<'_, AppState>, me: String) -> Result<()> {
    devices::give_up(&state.social.of(&me)?).await
}

#[tauri::command]
pub async fn social_devices_dropped(state: State<'_, AppState>, me: String, itself: bool) -> Result<Vec<Pc>> {
    devices::dropped(&state.social.of(&me)?, itself).await
}

/// `dropped`: the blocked PCs the player was shown; if another one is blocked by now, nothing is signed.
#[tauri::command]
pub async fn social_devices_approve(state: State<'_, AppState>, me: String, code: String, dropped: Vec<String>) -> Result<()> {
    devices::approve(&state.social.of(&me)?, code, &dropped).await
}

#[tauri::command]
pub async fn social_devices_reject(state: State<'_, AppState>, me: String) -> Result<()> {
    devices::reject(&*state.social.of(&me)?).await
}

#[tauri::command]
pub async fn social_devices_rename(state: State<'_, AppState>, me: String, pc: String, name: String) -> Result<()> {
    devices::rename(&*state.social.of(&me)?, &pc, &name).await
}

#[tauri::command]
pub async fn social_devices_remove(state: State<'_, AppState>, me: String, pc: String) -> Result<()> {
    devices::remove(&state.social.of(&me)?, &pc).await
}

/// Returns when it takes effect, None: at once.
#[tauri::command]
pub async fn social_identity_new(state: State<'_, AppState>, me: String, name: String) -> Result<Option<i64>> {
    devices::new_identity(&state.social.of(&me)?, &name).await
}

#[tauri::command]
pub async fn social_identity_refuse(state: State<'_, AppState>, me: String) -> Result<()> {
    devices::refuse_identity(&state.social.of(&me)?).await
}

#[tauri::command]
pub async fn social_identity_keep(state: State<'_, AppState>, me: String) -> Result<()> {
    devices::keep_identity(&state.social.of(&me)?).await
}

/// The only way a recovery key reaches the page, and only once: to be written down.
#[tauri::command]
pub fn social_recovery_new(state: State<'_, AppState>, me: String) -> Result<Recovery> {
    devices::new_recovery(&*state.social.of(&me)?)
}

#[tauri::command]
pub fn social_recovery_copy(state: State<'_, AppState>, me: String) -> Result<()> {
    devices::copy_recovery(&*state.social.of(&me)?)
}

/// Prints what the page shows: its style leaves only the key on the paper.
#[tauri::command]
pub fn social_recovery_print(window: tauri::WebviewWindow) -> Result<()> {
    window.print().map_err(|e| {
        log::warn!("Printing failed: {e}");
        UiError { key: "devices.error.print".into(), args: Vec::new() }.into()
    })
}

#[tauri::command]
pub fn social_recovery_drop(state: State<'_, AppState>, me: String) {
    if let Ok(client) = state.social.of(&me) {
        devices::drop_recovery(&client);
    }
}

/// `old`: the player was told that the identities from before go with it.
#[tauri::command]
pub async fn social_recovery_confirm(state: State<'_, AppState>, me: String, groups: Vec<String>, old: bool) -> Result<()> {
    let groups = groups.into_iter().map(Zeroizing::new).collect();
    devices::confirm_recovery(&*state.social.of(&me)?, groups, old).await
}

fn player(uuid: &str) -> Result<String> {
    Ok(rules::uuid(uuid).ok_or_else(|| UiError { key: "common.failed".into(), args: Vec::new() })?)
}

#[tauri::command]
pub async fn social_safety(state: State<'_, AppState>, me: String, uuid: String) -> Result<Safety> {
    devices::safety(&*state.social.of(&me)?, &player(&uuid)?).await
}

/// `number` is the one the page shows: only that one is compared, accepted or declined.
#[tauri::command]
pub async fn social_safety_decide(
    state: State<'_, AppState>,
    me: String,
    uuid: String,
    number: String,
    decision: Decision,
) -> Result<Safety> {
    devices::decide(&*state.social.of(&me)?, &player(&uuid)?, number, decision).await
}
