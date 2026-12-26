//! Lumora Social in the launcher, as `SocialController` and the social parts of `LauncherWindow`: one connection to the
//! official Lumora backend for the active account, recreated when the account changes. The account is proven with the
//! official Mojang session join (`sessionserver.mojang.com/session/minecraft/join`, the call the game makes before
//! joining a server); the token goes only there and is never logged. The web view gets a snapshot of the state and
//! `social` events; parties stay a matter of the game, as before.

mod client;
mod model;
mod rules;
#[cfg(test)]
mod tests;

use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde::Deserialize;
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, Manager, State};

use crate::{toast, AppState, UiError};
use client::{Chat, Client, End, Event, Snapshot, Status};
use model::Profile;

/// The Lumora backend every client connects to (TLS, Let's Encrypt certificate).
const OFFICIAL: &str = "wss://lumora.jardateien.de/";
const JOIN: &str = "https://sessionserver.mojang.com/session/minecraft/join";

type CmdResult<T> = Result<T, UiError>;

#[derive(Default)]
pub struct Social {
    client: Mutex<Option<Arc<Client>>>,
}

impl Social {
    fn get(&self) -> Option<Arc<Client>> {
        self.client.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    fn online(&self) -> CmdResult<Arc<Client>> {
        self.get().ok_or_else(|| UiError { key: "social.error.not_connected".into(), args: Vec::new() })
    }
}

/// Development builds only: `LUMORA_SOCIAL_DEV=ws://127.0.0.1:<port>/|Name:uuid` connects to a local test server
/// (`lumora-social-server --dev-auth`, which only starts on the loopback address) without an account.
fn dev_target() -> Option<(String, Profile)> {
    if !cfg!(debug_assertions) {
        return None;
    }
    let v = std::env::var("LUMORA_SOCIAL_DEV").ok()?;
    let (url, who) = v.split_once('|')?;
    let (name, uuid) = who.split_once(':')?;
    let ok = url.starts_with("ws://127.0.0.1:") && rules::valid_name(name);
    ok.then(|| rules::uuid(uuid)).flatten().map(|uuid| (url.to_string(), Profile::new(uuid, name.to_string())))
}

fn target(state: &AppState) -> Option<(String, Profile)> {
    if let Some(d) = dev_target() {
        return Some(d);
    }
    let list = state.accounts.list();
    let active = list.active?;
    let a = list.accounts.into_iter().find(|a| a.uuid == active)?;
    let uuid = rules::uuid(&a.uuid)?;
    rules::valid_name(&a.username).then(|| (OFFICIAL.to_string(), Profile::new(uuid, a.username)))
}

/// (Re)creates the connection after a start or a change of the account; after a new sign-in with the same account a
/// rejected or failed login is tried again.
pub fn apply(app: &AppHandle) {
    let state = app.state::<AppState>();
    let target = target(&state);
    {
        let mut slot = state.social.client.lock().unwrap_or_else(|e| e.into_inner());
        if let (Some(c), Some((url, me))) = (slot.as_ref(), &target) {
            if c.is_for(url, &me.uuid) {
                if matches!(c.status(), Status::Rejected | Status::Offline) {
                    c.reconnect();
                }
                return;
            }
        }
        if let Some(old) = slot.take() {
            old.close();
        }
        if let Some((url, me)) = target {
            log::info!("Lumora Social: connecting to {url} as {}", me.name);
            let (a, b, uuid) = (app.clone(), app.clone(), me.uuid.clone());
            let join: client::Join = Box::new(move |server_id| {
                let (app, uuid) = (a.clone(), uuid.clone());
                Box::pin(async move { prove(&app, &uuid, &server_id).await })
            });
            let c = Client::new(&url, me, join, Box::new(move |c, e| on_event(&b, c, e)));
            tauri::async_runtime::spawn(c.clone().run());
            *slot = Some(c);
        }
    }
    let _ = app.emit("social", Event::State);
}

/// The official session join: tells Mojang that this account joins `server_id`; the Lumora server then asks Mojang
/// (`hasJoined`) and learns nothing but the public profile. A failure that may pass by itself is `Lost`; `Rejected` needs
/// the player.
pub(crate) async fn prove(app: &AppHandle, uuid: &str, server_id: &str) -> Result<(), End> {
    let state = app.state::<AppState>();
    let err = |key: &str| UiError { key: key.into(), args: Vec::new() };
    let session = crate::fresh_session(&state).await.map_err(|e| {
        log::warn!("Lumora Social: session renewal failed: {e}");
        if e.temporary() {
            End::Lost(UiError { key: e.key.into(), args: e.args })
        } else {
            End::Rejected(err("social.session_expired"))
        }
    })?;
    let missing = || End::Rejected(err("social.no_session"));
    let session = session.filter(|s| rules::uuid(&s.uuid).as_deref() == Some(uuid)).ok_or_else(missing)?;
    let token = session.access_token.as_deref().filter(|t| !t.is_empty()).ok_or_else(missing)?;
    let body = json!({"accessToken": token, "selectedProfile": uuid, "serverId": server_id});
    let r = state.http.post(JOIN).timeout(Duration::from_secs(15)).json(&body).send().await.map_err(|e| {
        log::warn!("Lumora Social: session service not reachable: {}", e.without_url());
        End::Lost(err("social.error.mojang_unreachable"))
    })?;
    joined(r.status().as_u16())
}

/// What the HTTP status of the session join means.
fn joined(status: u16) -> Result<(), End> {
    let err = |key: &str, args| UiError { key: key.into(), args };
    match status {
        200 | 204 => Ok(()),
        401 | 403 => Err(End::Rejected(err("social.session_expired", Vec::new()))),
        429 => Err(End::Lost(err("social.error.mojang_busy", Vec::new()))),
        code => Err(End::Lost(err("social.error.mojang_http", vec![code.to_string()]))),
    }
}

fn on_event(app: &AppHandle, client: &Client, event: &Event) {
    if !matches!(event, Event::Message(_)) {
        let _ = app.emit("social", event);
    }
    notify(app, client, event);
}

/// Windows notification for new messages and requests while the window is not in front and the player is not busy.
fn notify(app: &AppHandle, client: &Client, event: &Event) {
    if !matches!(event, Event::Message(_) | Event::Notice { .. }) || client.busy() || crate::shell::in_front(app) {
        return;
    }
    let (config, _) = app.state::<AppState>().game.config();
    let level = config.string("notificationLevel").unwrap_or_default();
    if !config.bool_or("socialNotifications", true) || level == "none" {
        return;
    }
    match event {
        Event::Message(m) if !m.text.is_empty() => {
            let Some((who, group)) = client.sender(m) else { return };
            let title = group.map_or(who.clone(), |g| format!("{who} · {g}"));
            toast::show(app, &title, &shortened(&m.text));
        }
        Event::Notice { notice } if level != "messages" => {
            let text = crate::i18n::t(&notice.key, &notice.args.iter().map(String::as_str).collect::<Vec<_>>());
            toast::show(app, &crate::i18n::t("social.brand", &[]), &text);
        }
        _ => {}
    }
}

/// One line of at most 120 characters.
fn shortened(text: &str) -> String {
    let line = text.replace('\n', " ");
    if line.chars().count() <= 120 {
        return line;
    }
    line.chars().take(118).chain(['…']).collect()
}

// ---- commands

/// None when no account is signed in.
#[tauri::command]
pub fn social_state(state: State<'_, AppState>) -> Option<Snapshot> {
    state.social.get().map(|c| c.snapshot())
}

#[tauri::command]
pub fn social_chat(state: State<'_, AppState>, conv: String) -> Option<Chat> {
    state.social.get().map(|c| c.chat(&conv))
}

/// The conversation on screen (its messages count as read), None when the page or the window is not in front.
#[tauri::command]
pub fn social_focus(state: State<'_, AppState>, conv: Option<String>) {
    if let Some(c) = state.social.get() {
        c.focus(conv);
    }
}

#[tauri::command]
pub fn social_history(state: State<'_, AppState>, conv: String) {
    if let Some(c) = state.social.get() {
        c.load_history(&conv);
    }
}

#[tauri::command]
pub fn social_send(state: State<'_, AppState>, conv: String, text: String) {
    if let Some(c) = state.social.get() {
        c.send_message(&conv, &text);
    }
}

#[tauri::command]
pub fn social_retry(state: State<'_, AppState>, nonce: String) {
    if let Some(c) = state.social.get() {
        c.retry_message(&nonce);
    }
}

#[tauri::command]
pub fn social_reconnect(state: State<'_, AppState>) {
    if let Some(c) = state.social.get() {
        c.reconnect();
    }
}

#[derive(Deserialize)]
pub struct GroupFields {
    name: String,
    description: String,
    icon: String,
    color: i64,
}

#[derive(Deserialize)]
pub struct RoleFields {
    /// None creates a role.
    id: Option<String>,
    name: String,
    icon: String,
    color: i64,
    manage: bool,
}

/// What the player can do on the page; the server checks every action again.
#[derive(Deserialize)]
#[serde(tag = "do", rename_all = "camelCase")]
pub enum Action {
    AddFriend { name: String },
    AcceptFriend { uuid: String },
    /// Declines an incoming or withdraws an outgoing request.
    DeclineFriend { uuid: String },
    RemoveFriend { uuid: String },
    Block { uuid: String },
    Unblock { uuid: String },
    RequestPolicy { value: String },
    PresenceMode { value: String },
    CreateGroup { group: GroupFields },
    UpdateGroup { id: String, group: GroupFields },
    DeleteGroup { id: String },
    LeaveGroup { id: String },
    AddMember { id: String, uuid: String },
    KickMember { id: String, uuid: String },
    MemberRole { id: String, uuid: String, role: String },
    SaveRole { id: String, role: RoleFields },
    Mute { conv: String, muted: bool },
}

impl Action {
    fn request(self) -> CmdResult<Value> {
        let group = |mut body: Value, g: GroupFields| {
            body["name"] = rules::clean(&g.name, rules::GROUP_NAME_MAX, false).into();
            body["description"] = rules::clean(&g.description, rules::GROUP_DESCRIPTION_MAX, true).into();
            body["icon"] = rules::icon(&g.icon).into();
            body["color"] = rules::color(g.color).into();
            body
        };
        Ok(match self {
            Action::AddFriend { name } => {
                let name = name.trim();
                if !rules::valid_name(name) {
                    return Err(UiError { key: "social.error.invalid_name".into(), args: Vec::new() });
                }
                json!({"op": "friend.request", "name": name})
            }
            Action::AcceptFriend { uuid } => json!({"op": "friend.accept", "uuid": uuid}),
            Action::DeclineFriend { uuid } => json!({"op": "friend.decline", "uuid": uuid}),
            Action::RemoveFriend { uuid } => json!({"op": "friend.remove", "uuid": uuid}),
            Action::Block { uuid } => json!({"op": "block", "uuid": uuid}),
            Action::Unblock { uuid } => json!({"op": "unblock", "uuid": uuid}),
            Action::RequestPolicy { value } => json!({"op": "settings.set", "requestPolicy": value}),
            Action::PresenceMode { value } => json!({"op": "settings.set", "presenceMode": value}),
            Action::CreateGroup { group: g } => group(json!({"op": "group.create"}), g),
            Action::UpdateGroup { id, group: g } => group(json!({"op": "group.update", "id": id}), g),
            Action::DeleteGroup { id } => json!({"op": "group.delete", "id": id}),
            Action::LeaveGroup { id } => json!({"op": "group.leave", "id": id}),
            Action::AddMember { id, uuid } => json!({"op": "group.add", "id": id, "uuid": uuid}),
            Action::KickMember { id, uuid } => json!({"op": "group.kick", "id": id, "uuid": uuid}),
            Action::MemberRole { id, uuid, role } => json!({"op": "group.member.role", "id": id, "uuid": uuid, "roleId": role}),
            Action::SaveRole { id, role } => {
                let mut r = json!({
                    "name": rules::clean(&role.name, rules::ROLE_NAME_MAX, false),
                    "icon": rules::icon(&role.icon),
                    "color": rules::color(role.color),
                    "manage": role.manage,
                });
                if let Some(role_id) = role.id {
                    r["id"] = role_id.into();
                }
                json!({"op": "group.role.save", "id": id, "role": r})
            }
            Action::Mute { conv, muted } => json!({"op": "conv.mute", "conv": conv, "muted": muted}),
        })
    }
}

/// Runs an action and waits for the server's answer; the id of a new group, else None.
#[tauri::command]
pub async fn social_action(state: State<'_, AppState>, action: Action) -> CmdResult<Option<String>> {
    let answer = state.social.online()?.call(action.request()?).await?;
    Ok(answer.get("id").and_then(Value::as_str).filter(|i| rules::id(i, 24)).map(str::to_string))
}
