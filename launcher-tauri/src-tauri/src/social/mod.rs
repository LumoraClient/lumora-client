//! Lumora Social in the launcher, as `SocialController` and the social parts of `LauncherWindow`: one connection to the
//! official Lumora backend for the active account, recreated when the account changes. The account is proven with the
//! official Mojang session join (`sessionserver.mojang.com/session/minecraft/join`, the call the game makes before
//! joining a server); the token goes only there and is never logged. The web view gets a snapshot of the state and
//! `social` events; parties stay a matter of the game, as before.

pub mod account;
mod chats;
mod client;
pub mod device_commands;
mod devices;
mod model;
pub mod moderation;
mod notes;
mod rules;
mod sort;
#[cfg(test)]
mod tests;

use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, Manager, State};

use crate::{toast, AppState, UiError};
use chats::{History, Write};
use client::{Chat, Client, End, Event, Snapshot, Status};
use model::{Failure, Limits, Profile};
use notes::{Change, Notes, Said, View};
use sort::{MetaPatch, Place};

/// The Lumora backend every client connects to (TLS, Let's Encrypt certificate).
const OFFICIAL: &str = "wss://lumora.jardateien.de/";
const JOIN: &str = "https://sessionserver.mojang.com/session/minecraft/join";

type CmdResult<T> = Result<T, UiError>;

#[derive(Default)]
pub struct Social {
    client: Mutex<Option<Arc<Client>>>,
    notes: OnceLock<Arc<Notes>>,
}

/// Where launcher and game keep notes for friends; the game is told with `-Dlumora.socialDir`.
pub fn notes_dir(data: &std::path::Path) -> std::path::PathBuf {
    data.join("social")
}

fn notes(state: &AppState) -> Arc<Notes> {
    state.social.notes.get_or_init(|| Arc::new(Notes::new(notes_dir(state.game.config().1.root())))).clone()
}

impl Social {
    fn get(&self) -> Option<Arc<Client>> {
        self.client.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    fn online(&self) -> CmdResult<Arc<Client>> {
        self.get().ok_or_else(|| UiError { key: "social.error.not_connected".into(), args: Vec::new() })
    }

    /// The client of the account the page showed when the player did this. The account may have changed since: then
    /// nothing happens.
    fn of(&self, me: &str) -> CmdResult<Arc<Client>> {
        let client = self.get().filter(|c| c.uuid() == me);
        client.ok_or_else(|| UiError { key: "social.error.account_changed".into(), args: Vec::new() })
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
    let (kept, active) = (notes(&state), target.as_ref().map(|(_, me)| me.uuid.clone()));
    tauri::async_runtime::spawn_blocking(move || kept.sweep(active.as_deref(), crate::game::stats::now_millis() as i64));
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
            let game = app.clone();
            let playing = Arc::new(move || game.state::<AppState>().game.is_playing());
            let keys = devices::Place::new(state.game.config().1.root(), &me.uuid, playing);
            let c = Client::new(&url, me, join, Box::new(move |c, e| on_event(&b, c, e)), keys);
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
    if let Event::Account(said) = event {
        follow_deletion(app, client.uuid(), *said);
        return;
    }
    if !matches!(event, Event::Message(_) | Event::Letter { .. }) {
        let _ = app.emit("social", event);
    }
    notify(app, client, event);
}

/// The notes on this computer go with the account, but not before it is really deleted: until then it can be kept.
fn follow_deletion(app: &AppHandle, uuid: &str, said: Said) {
    let (app, uuid) = (app.clone(), uuid.to_string());
    let kept = notes(&app.state::<AppState>());
    tauri::async_runtime::spawn(async move {
        let (n, u) = (kept.clone(), uuid.clone());
        let now = crate::game::stats::now_millis() as i64;
        if !tauri::async_runtime::spawn_blocking(move || n.said(&u, said, now)).await.unwrap_or(false) {
            return;
        }
        // kept from another computer, or deleted and signed in anew? Without an answer it is asked again the next time
        if let Some(since) = account::first_seen(&app, &uuid).await {
            let _ = tauri::async_runtime::spawn_blocking(move || kept.settle(&uuid, since)).await;
        }
    });
}

/// Windows notification for new messages and requests while the window is not in front and the player is not busy.
fn notify(app: &AppHandle, client: &Client, event: &Event) {
    if !matches!(event, Event::Message(_) | Event::Letter { .. } | Event::Notice { .. }) || client.busy() || crate::shell::in_front(app) {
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
        // without its text: Windows keeps notifications on the disk, and not encrypted
        Event::Letter { uuid } => {
            let Some(who) = client.writer(uuid) else { return };
            toast::show(app, &who, &crate::i18n::t("chat.new", &[]));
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

/// The conversation on screen (its messages count as read), None when the page or the window is not in front. `direct`: the
/// player of an encrypted chat.
#[tauri::command]
pub fn social_focus(state: State<'_, AppState>, conv: Option<String>, direct: Option<String>) {
    if let Some(c) = state.social.get() {
        c.focus(conv);
        c.chats.focus(direct.as_deref().and_then(rules::uuid));
    }
}

fn player(uuid: &str) -> CmdResult<String> {
    rules::uuid(uuid).ok_or_else(|| UiError { key: "common.failed".into(), args: Vec::new() })
}

/// The newest messages of an encrypted chat from the database on this computer.
#[tauri::command]
pub async fn social_direct(state: State<'_, AppState>, me: String, uuid: String, count: usize) -> Result<History, Failure> {
    state.social.of(&me)?.chats.history(&player(&uuid)?, count).await
}

/// Looks for messages on this computer; the server never learns what for.
#[tauri::command]
pub async fn social_direct_search(state: State<'_, AppState>, me: String, uuid: String, text: String, before: i64) -> Result<Value, Failure> {
    state.social.of(&me)?.chats.search(&player(&uuid)?, &text, before).await
}

#[tauri::command]
pub async fn social_direct_write(state: State<'_, AppState>, me: String, uuid: String, what: Write) -> Result<(), Failure> {
    state.social.of(&me)?.chats.write(&player(&uuid)?, what).await
}

#[tauri::command]
pub fn social_typing(state: State<'_, AppState>, me: String, uuid: String) {
    if let Ok(c) = state.social.of(&me) {
        c.typing(&uuid);
    }
}

#[tauri::command]
pub fn social_history(state: State<'_, AppState>, conv: String) {
    if let Some(c) = state.social.get() {
        c.load_history(&conv);
    }
}

#[tauri::command]
pub fn social_send(state: State<'_, AppState>, me: String, conv: String, text: String) -> CmdResult<()> {
    // a direct message never goes out without encryption
    rules::group_id(&conv).ok_or_else(|| UiError { key: "social.server.chat.plain_off".into(), args: Vec::new() })?;
    state.social.of(&me)?.send_message(&conv, &text);
    Ok(())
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

// `me` in the commands: the account they are meant for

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

/// A message in a report, exactly as the player saw it.
#[derive(Deserialize, Serialize)]
pub struct Quoted {
    mine: bool,
    at: i64,
    text: String,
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
    PrivacyLevel { key: String, level: String },
    /// `allow` None: no rule for this player any more.
    PrivacyException { uuid: String, key: String, allow: Option<bool> },
    PrivacyReset,
    /// Empty text and emoji: none. `until` in ms, 0 = stays.
    StatusText { text: String, emoji: String, until: i64 },
    /// `messages`: of an encrypted chat, chosen by the player. The only way the server learns what they say.
    Report {
        uuid: String,
        reason: String,
        text: String,
        #[serde(default)]
        messages: Vec<Quoted>,
    },
    /// Puts a conversation away or brings it back, on all devices of the player.
    Archive { conv: String, on: bool },
}

impl Action {
    fn request(self, limits: &Limits) -> CmdResult<Value> {
        let group = |mut body: Value, g: GroupFields| {
            body["name"] = rules::clean(&g.name, limits.group_name, false).into();
            body["description"] = rules::clean(&g.description, limits.group_description, true).into();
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
            Action::PrivacyLevel { key, level } => {
                let known = rules::privacy_key(&key).filter(|(_, levels, _)| levels.contains(&level.as_str()));
                known.ok_or_else(|| UiError { key: "common.failed".into(), args: Vec::new() })?;
                json!({"op": "privacy.set", "key": key, "level": level})
            }
            Action::PrivacyException { uuid, key, allow } => json!({"op": "privacy.exception", "uuid": uuid, "key": key, "allow": allow}),
            Action::PrivacyReset => json!({"op": "privacy.reset"}),
            Action::StatusText { text, emoji, until } => {
                let text = rules::clean(&text, rules::STATUS_TEXT_MAX, false);
                json!({"op": "status.text.set", "text": text, "emoji": rules::emoji(&emoji), "until": until.max(0)})
            }
            Action::Archive { conv, on } => json!({"op": "conv.archive", "conv": conv, "on": on}),
            Action::Report { uuid, reason, text, messages } => {
                if !rules::REPORT_REASONS.contains(&reason.as_str()) {
                    return Err(UiError { key: "social.report.reason_required".into(), args: Vec::new() });
                }
                let mut o = json!({"op": "report", "uuid": uuid, "reason": reason, "text": rules::clean(&text, rules::REPORT_TEXT_MAX, true)});
                if messages.len() > rules::REPORT_MESSAGES_MAX {
                    return Err(UiError { key: "common.failed".into(), args: Vec::new() });
                }
                if !messages.is_empty() {
                    o["messages"] = json!(messages);
                }
                o
            }
        })
    }
}

/// Runs an action and waits for the server's answer; the id of a new group, else None.
#[tauri::command]
pub async fn social_action(state: State<'_, AppState>, me: String, action: Action) -> Result<Option<String>, Failure> {
    let client = state.social.of(&me)?;
    let answer = client.call(action.request(&client.limits())?).await?;
    Ok(answer.get("id").and_then(Value::as_str).filter(|i| rules::id(i, 24)).map(str::to_string))
}

// ---- order of the friends, folders

/// Changes how a friend is sorted; `place`: the new neighbours, None keeps the position.
#[tauri::command]
pub async fn social_friend_sort(
    state: State<'_, AppState>,
    me: String,
    uuid: String,
    meta: MetaPatch,
    place: Option<Place>,
) -> Result<(), Failure> {
    state.social.of(&me)?.sort_friend(&uuid, meta, place).await
}

#[derive(Debug, Serialize)]
pub struct SavedFolder {
    id: u32,
    notes: View,
}

/// The name has to fit into the file before the server knows the folder: another try would create a second one.
async fn save_folder(
    client: &Client,
    kept: Arc<Notes>,
    id: Option<u32>,
    name: String,
    icon: &str,
    color: u32,
) -> Result<SavedFolder, Failure> {
    // the number of a new one is not known yet: the longest
    let named = Change::Folder { id: id.unwrap_or(u32::MAX), name: name.clone() };
    with_notes(kept.clone(), client.uuid(), move |n, uuid| n.fits(uuid, vec![named])).await?;
    let saved = client.save_folder(id, icon, color).await?;
    let named = vec![Change::Folder { id: saved, name }];
    match with_notes(kept, client.uuid(), move |n, uuid| n.change(uuid, named)).await {
        Ok(notes) => Ok(SavedFolder { id: saved, notes }),
        Err(e) => {
            // the game filled the file meanwhile
            if id.is_none() {
                let _ = client.delete_folder(saved).await;
            }
            Err(e.into())
        }
    }
}

/// Creates or changes a folder. The name goes only into the file on this computer.
#[tauri::command]
pub async fn social_folder_save(
    state: State<'_, AppState>,
    me: String,
    id: Option<u32>,
    name: String,
    icon: String,
    color: u32,
) -> Result<SavedFolder, Failure> {
    let client = state.social.of(&me)?;
    save_folder(&client, notes(&state), id, name, &icon, color).await
}

#[tauri::command]
pub async fn social_folder_delete(state: State<'_, AppState>, me: String, id: u32) -> Result<View, Failure> {
    let client = state.social.of(&me)?;
    client.delete_folder(id).await?;
    change_notes(&state, client.uuid(), vec![Change::Folder { id, name: String::new() }]).await.map_err(Into::into)
}

#[tauri::command]
pub async fn social_folder_move(state: State<'_, AppState>, me: String, id: u32, up: bool) -> Result<(), Failure> {
    state.social.of(&me)?.move_folder(id, up).await
}

/// Friends the player and `uuid` share, as far as both let others see that.
#[tauri::command]
pub async fn social_mutual(state: State<'_, AppState>, uuid: String) -> Result<Vec<Profile>, Failure> {
    state.social.online()?.mutual(&uuid).await
}

// ---- notes, tags and names of folders: only on this computer, also without a connection

async fn with_notes<T: Send + 'static>(
    kept: Arc<Notes>,
    uuid: &str,
    work: impl FnOnce(&Notes, &str) -> CmdResult<T> + Send + 'static,
) -> CmdResult<T> {
    let uuid = uuid.to_string();
    let done = tauri::async_runtime::spawn_blocking(move || work(&kept, &uuid)).await;
    done.unwrap_or_else(|_| Err(UiError { key: "common.failed".into(), args: Vec::new() }))
}

async fn change_notes(state: &AppState, uuid: &str, changes: Vec<Change>) -> CmdResult<View> {
    with_notes(notes(state), uuid, move |n, uuid| n.change(uuid, changes)).await
}

/// The notes of the account; None while they are still those of `seen`, and when another account is active.
#[tauri::command]
pub async fn social_notes(state: State<'_, AppState>, me: String, seen: Option<u64>) -> CmdResult<Option<View>> {
    let Ok(client) = state.social.of(&me) else { return Ok(None) };
    let (kept, uuid) = (notes(&state), client.uuid().to_string());
    Ok(tauri::async_runtime::spawn_blocking(move || kept.view(&uuid, seen)).await.unwrap_or(None))
}

/// Only what is given changes, so that the game can change the other one at the same time.
#[tauri::command]
pub async fn social_note_set(
    state: State<'_, AppState>,
    me: String,
    uuid: String,
    note: Option<String>,
    tags: Option<Vec<String>>,
) -> CmdResult<View> {
    let client = state.social.of(&me)?;
    let uuid = rules::uuid(&uuid).ok_or_else(|| UiError { key: "common.failed".into(), args: Vec::new() })?;
    let note = note.map(|text| Change::Note { uuid: uuid.clone(), text });
    let changes = note.into_iter().chain(tags.map(|tags| Change::Tags { uuid, tags })).collect();
    change_notes(&state, client.uuid(), changes).await
}
