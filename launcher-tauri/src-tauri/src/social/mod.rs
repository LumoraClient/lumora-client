//! Lumora Social in the launcher, as `SocialController` and the social parts of `LauncherWindow`: one connection to the
//! official Lumora backend for the active account, recreated when the account changes. The account is proven with the
//! official Mojang session join (`sessionserver.mojang.com/session/minecraft/join`, the call the game makes before
//! joining a server); the token goes only there and is never logged. The web view gets a snapshot of the state and
//! `social` events; parties stay a matter of the game, as before.

pub mod account;
mod alerts;
mod chats;
mod client;
pub mod device_commands;
mod devices;
pub mod files;
pub mod links;
mod model;
pub mod moderation;
mod notes;
pub(crate) mod rules;
mod sort;
#[cfg(test)]
mod tests;

use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, Manager, State};

use crate::{toast, AppState, UiError};
use alerts::{Settings, Store};
use chats::{History, Look, Preview, Write};
use client::{Chat, Client, End, Event, Snapshot, Status};
use model::{Card, Deed, Failure, Profile, Suggestion};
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
    alerts: OnceLock<Arc<Store>>,
}

/// Where launcher and game keep notes for friends; the game is told with `-Dlumora.socialDir`.
pub fn notes_dir(data: &std::path::Path) -> std::path::PathBuf {
    data.join("social")
}

fn notes(state: &AppState) -> Arc<Notes> {
    state.social.notes.get_or_init(|| Arc::new(Notes::new(notes_dir(state.game.config().1.root())))).clone()
}

/// What the player wants to be told about; the file is beside the notes, for all accounts.
fn alert_store(state: &AppState) -> Arc<Store> {
    state.social.alerts.get_or_init(|| Arc::new(Store::new(&notes_dir(state.game.config().1.root())))).clone()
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
    if !matches!(event, Event::Message(_) | Event::Letter { .. } | Event::Alert(_)) {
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

/// A notification of the system while the window is not in front and the player is not busy. What it shows and sounds like is
/// decided by the settings for notifications; the ones about the own account are always shown.
fn notify(app: &AppHandle, client: &Client, event: &Event) {
    if client.busy() || crate::shell::in_front(app) {
        return;
    }
    let brand = || crate::i18n::t("social.brand", &[]);
    let said = |n: &UiError| crate::i18n::t(&n.key, &n.args.iter().map(String::as_str).collect::<Vec<_>>());
    let (kind, title, text) = match event {
        Event::Message(m) if !m.text.is_empty() => {
            let Some((who, group)) = client.sender(m) else { return };
            (Some("message"), group.map_or(who.clone(), |g| format!("{who} · {g}")), shortened(&m.text))
        }
        // without its text: Windows keeps notifications on the disk, and not encrypted
        Event::Letter { uuid, mentioned } => {
            let Some(who) = client.writer(uuid, *mentioned) else { return };
            let kind = if *mentioned { "mention" } else { "message" };
            (Some(kind), who, crate::i18n::t(if *mentioned { "chat.mentioned" } else { "chat.new" }, &[]))
        }
        Event::Notice { notice } => (client::about_group(notice).then_some("group"), brand(), said(notice)),
        // for the same reason without the address of a server or the words of a status
        Event::Alert(a) => {
            let who = a.player.as_ref().map_or("", |p| p.name.as_str());
            (Some(a.kind), brand(), crate::i18n::t(&format!("social.alert.{}", a.kind), &[who]))
        }
        _ => return,
    };
    let state = app.state::<AppState>();
    let (config, _) = state.game.config();
    let level = config.string("notificationLevel").unwrap_or_default();
    let message = matches!(kind, Some("message" | "mention"));
    if !config.bool_or("socialNotifications", true) || level == "none" || level == "messages" && !message {
        return;
    }
    let (app, store) = (app.clone(), alert_store(&state));
    tauri::async_runtime::spawn_blocking(move || {
        let settings = store.get();
        let (_, _, _, hour, minute, _) = crate::crash::local_now();
        let silent = settings.silent(hour * 60 + minute);
        let sound = match kind.map(|k| settings.of(k)) {
            Some(Some(c)) if c.desktop && !silent => c.sound,
            Some(_) => return,
            None if silent => "none",
            None => "soft",
        };
        toast::show_with(&app, &title, &text, sound);
    });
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
/// player or group of an encrypted chat.
#[tauri::command]
pub fn social_focus(state: State<'_, AppState>, conv: Option<String>, direct: Option<String>) {
    if let Some(c) = state.social.get() {
        let direct = direct.as_deref().and_then(rules::uuid);
        let group = |uuid: &String| c.chats.group_name(uuid).is_some();
        let secret = direct.as_ref().map(|uuid| if group(uuid) { format!("g:{uuid}") } else { rules::dm(c.uuid(), uuid) });
        c.look_at(secret.or_else(|| conv.clone()));
        c.focus(conv);
        c.chats.focus(direct);
    }
}

/// The ID of a player or of an encrypted group.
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

/// Name, roles, members and links of an encrypted group; null if it is not on this computer.
#[tauri::command]
pub async fn social_group(state: State<'_, AppState>, me: String, uuid: String) -> Result<Value, Failure> {
    state.social.of(&me)?.chats.group(&player(&uuid)?).await
}

/// Makes an encrypted group and gives back its ID.
#[tauri::command]
pub async fn social_group_found(state: State<'_, AppState>, me: String, look: Look) -> Result<String, Failure> {
    state.social.of(&me)?.chats.found(&look).await
}

#[tauri::command]
pub async fn social_group_edit(state: State<'_, AppState>, me: String, uuid: String, what: chats::Change) -> Result<(), Failure> {
    state.social.of(&me)?.chats.edit(&player(&uuid)?, what).await
}

/// What is behind the link of a group.
#[tauri::command]
pub async fn social_group_preview(state: State<'_, AppState>, me: String, code: String) -> Result<Preview, Failure> {
    chats::preview(&*state.social.of(&me)?, &code).await
}

/// Goes into a group with its link and gives back its ID.
#[tauri::command]
pub async fn social_group_join(state: State<'_, AppState>, me: String, code: String) -> Result<String, Failure> {
    chats::join(&*state.social.of(&me)?, &code).await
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
pub fn social_reconnect(state: State<'_, AppState>) {
    if let Some(c) = state.social.get() {
        c.reconnect();
    }
}

// `me` in the commands: the account they are meant for

/// The name of the player at another service.
#[derive(Deserialize)]
pub struct Named {
    service: String,
    name: String,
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
    /// Of an old group only the ones that end something; everything else is a matter of the encrypted ones.
    DeleteGroup { id: String },
    LeaveGroup { id: String },
    KickMember { id: String, uuid: String },
    AcceptInvite { id: String },
    DeclineInvite { id: String },
    /// Takes back an invitation of somebody else.
    Uninvite { id: String, uuid: String },
    Mute { conv: String, muted: bool },
    PrivacyLevel { key: String, level: String },
    /// `allow` None: no rule for this player any more.
    PrivacyException { uuid: String, key: String, allow: Option<bool> },
    PrivacyReset,
    /// Empty text and emoji: none. `until` in ms, 0 = stays.
    StatusText { text: String, emoji: String, until: i64 },
    /// The whole profile at once.
    Profile { about: String, color: i64, banner: String, links: Vec<Named>, servers: Vec<String>, interests: Vec<String> },
    /// Whether the server counts the time in worlds; off deletes what there is.
    CountTime { on: bool },
    /// What others are told and what is counted for friendships; None stays as it is.
    Share { feed: Option<Vec<String>>, levels: Option<bool>, history: Option<bool> },
    Follow { uuid: String, on: bool },
    /// The player does not follow this one any more.
    DropFollower { uuid: String },
    /// Not suggested any more.
    HideSuggestion { uuid: String },
    /// All hidden ones may be suggested again.
    ShowSuggestions,
    /// An own activity.
    DeleteActivity { at: i64 },
    /// `messages`: the ones of an encrypted chat the player chose; `chat`: the group, None for the chat with the player. The only
    /// way the server learns what they say, and it can check it.
    Report {
        uuid: String,
        reason: String,
        text: String,
        #[serde(default)]
        chat: Option<String>,
        #[serde(default)]
        messages: Vec<String>,
    },
    /// Puts a conversation away or brings it back, on all devices of the player.
    Archive { conv: String, on: bool },
}

impl Action {
    fn request(self) -> CmdResult<Value> {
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
            Action::DeleteGroup { id } => json!({"op": "group.delete", "id": id}),
            Action::LeaveGroup { id } => json!({"op": "group.leave", "id": id}),
            Action::KickMember { id, uuid } => json!({"op": "group.kick", "id": id, "uuid": uuid}),
            Action::AcceptInvite { id } => json!({"op": "group.accept", "id": id}),
            Action::DeclineInvite { id } => json!({"op": "group.decline", "id": id}),
            Action::Uninvite { id, uuid } => json!({"op": "group.uninvite", "id": id, "uuid": uuid}),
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
            Action::Profile { about, color, banner, links, servers, interests } => profile(&about, color, &banner, &links, &servers, &interests)?,
            Action::CountTime { on } => json!({"op": "profile.count", "on": on}),
            Action::Share { feed, levels, history } => {
                let mut o = json!({"op": "discover.set"});
                if let Some(feed) = feed {
                    o["feed"] = feed.iter().filter_map(|k| rules::deed(k)).collect();
                }
                for (key, on) in [("levels", levels), ("history", history)] {
                    if let Some(on) = on {
                        o[key] = json!(on);
                    }
                }
                o
            }
            Action::Follow { uuid, on } => json!({"op": if on { "follow.add" } else { "follow.remove" }, "uuid": uuid}),
            Action::DropFollower { uuid } => json!({"op": "follow.drop", "uuid": uuid}),
            Action::HideSuggestion { uuid } => json!({"op": "discover.hide", "uuid": uuid}),
            Action::ShowSuggestions => json!({"op": "discover.unhide"}),
            Action::DeleteActivity { at } => json!({"op": "feed.delete", "at": at}),
            Action::Archive { conv, on } => json!({"op": "conv.archive", "conv": conv, "on": on}),
            Action::Report { uuid, reason, text, chat, messages } => {
                if !rules::REPORT_REASONS.contains(&reason.as_str()) {
                    return Err(UiError { key: "social.report.reason_required".into(), args: Vec::new() });
                }
                let mut o = json!({"op": "report", "uuid": uuid, "reason": reason, "text": rules::clean(&text, rules::REPORT_TEXT_MAX, true)});
                if messages.len() > rules::REPORT_MESSAGES_MAX {
                    return Err(UiError { key: "common.failed".into(), args: Vec::new() });
                }
                if let (Some(chat), false) = (chat, messages.is_empty()) {
                    o["chat"] = chat.into();
                }
                o
            }
        })
    }
}

/// Nothing is left out in silence: the player would think it is there. Empty fields are none.
fn profile(about: &str, color: i64, banner: &str, links: &[Named], servers: &[String], interests: &[String]) -> CmdResult<Value> {
    let wrong = |key: &str, what: &str| UiError { key: key.into(), args: vec![rules::clean(what, 40, false)] };
    let mut names = Vec::new();
    for l in links.iter().filter(|l| !l.name.trim().is_empty()) {
        let (service, name, _) = rules::link(&l.service, &l.name).ok_or_else(|| wrong("social.server.profile.link_invalid", &l.name))?;
        names.push(json!({"service": service, "name": name}));
    }
    let mut addresses = Vec::new();
    for s in servers.iter().filter(|s| !s.trim().is_empty()) {
        let address = rules::server(s).ok_or_else(|| wrong("social.server.profile.server_invalid", s))?;
        if !addresses.contains(&address) {
            addresses.push(address);
        }
    }
    let known: Option<Vec<_>> = interests.iter().map(|i| rules::interest(i)).collect();
    let interests = known.filter(|l| l.len() <= rules::INTERESTS_MAX);
    let interests = interests.ok_or_else(|| wrong("social.server.profile.interests_invalid", &rules::INTERESTS_MAX.to_string()))?;
    Ok(json!({
        "op": "profile.set",
        "about": rules::clean(about, rules::PROFILE_ABOUT_MAX, true),
        "color": rules::mark_color(color),
        "banner": rules::banner(banner),
        "links": names,
        "servers": addresses,
        "interests": interests,
    }))
}

/// Runs an action and waits for the server's answer.
#[tauri::command]
pub async fn social_action(state: State<'_, AppState>, me: String, action: Action) -> Result<(), Failure> {
    let client = state.social.of(&me)?;
    let chosen = match &action {
        Action::Report { uuid, chat, messages, .. } if !messages.is_empty() => Some((player(chat.as_ref().unwrap_or(uuid))?, messages.clone())),
        _ => None,
    };
    let mut request = action.request()?;
    if let Some((chat, ids)) = chosen {
        request["messages"] = client.chats.evidence(&chat, &ids).await?;
    }
    client.call(request).await.map(drop)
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

/// What the server tells about a player, friend or not, or about the own account.
#[tauri::command]
pub async fn social_card(state: State<'_, AppState>, uuid: String) -> Result<Card, Failure> {
    state.social.online()?.card(&player(&uuid)?).await
}

// ---- finding players, activities

/// A player by the full name, the UUID or a link; null if there is none who wants to be found.
#[tauri::command]
pub async fn social_find(state: State<'_, AppState>, me: String, text: String) -> Result<Option<Profile>, Failure> {
    state.social.of(&me)?.find(&rules::clean(&text, 100, false)).await
}

#[tauri::command]
pub async fn social_suggestions(state: State<'_, AppState>, me: String) -> Result<Vec<Suggestion>, Failure> {
    state.social.of(&me)?.suggestions().await
}

#[derive(Serialize)]
pub struct Deeds {
    list: Vec<Deed>,
    more: bool,
}

/// `before`: older than that (ms), 0 for the newest.
#[tauri::command]
pub async fn social_activities(state: State<'_, AppState>, me: String, before: i64) -> Result<Deeds, Failure> {
    let (list, more) = state.social.of(&me)?.activities(before).await?;
    Ok(Deeds { list, more })
}

/// Opens the page of a name in a profile; the address is put together here, never taken from somebody else.
#[tauri::command]
pub fn social_open_link(service: String, name: String) -> CmdResult<()> {
    let failed = || UiError { key: "common.failed".into(), args: Vec::new() };
    let page = rules::link(&service, &name).and_then(|(_, _, page)| page).ok_or_else(failed)?;
    crate::open_external(&page).map_err(|_| failed())
}

// ---- notifications

/// Marks entries of the history as read or deletes them; `ids` None: all.
#[tauri::command]
pub async fn social_alerts_mark(state: State<'_, AppState>, me: String, ids: Option<Vec<i64>>, delete: bool) -> Result<(), Failure> {
    state.social.of(&me)?.mark(ids, delete).await
}

#[tauri::command]
pub async fn social_alert_settings(state: State<'_, AppState>) -> CmdResult<Settings> {
    let store = alert_store(&state);
    let done = tauri::async_runtime::spawn_blocking(move || store.get()).await;
    done.map_err(|_| UiError { key: "common.failed".into(), args: Vec::new() })
}

#[tauri::command]
pub async fn social_alert_change(state: State<'_, AppState>, change: alerts::Change) -> CmdResult<Settings> {
    let store = alert_store(&state);
    let done = tauri::async_runtime::spawn_blocking(move || store.change(change)).await;
    done.unwrap_or_else(|_| Err(UiError { key: "common.failed".into(), args: Vec::new() }))
}

/// Shows a notification with this sound, so that the player can hear it.
#[tauri::command]
pub fn social_alert_try(app: AppHandle, sound: String) {
    if let Some(sound) = alerts::SOUNDS.iter().find(|s| **s == sound) {
        toast::show_with(&app, &crate::i18n::t("social.brand", &[]), &crate::i18n::t("social.alerts.try.text", &[]), sound);
    }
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
