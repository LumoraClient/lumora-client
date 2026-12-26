//! The client against its own message handling, and (ignored, needs Java) against the real Lumora Social server:
//! `java -jar lumora-social-server.jar --dev-auth --bind 127.0.0.1 --port 25699 --data <empty folder>`, then
//! `LUMORA_SOCIAL_TEST=ws://127.0.0.1:25699/ cargo test social -- --ignored`.

use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use serde_json::{json, Value};
use tokio_tungstenite::tungstenite::Message;

use super::client::{Client, End, Event, Join};
use super::model::Profile;
use super::{Action, GroupFields, RoleFields};
use crate::UiError;

const ALEX: &str = "11111111111111111111111111111111";
const STEVE: &str = "22222222222222222222222222222222";
const SERVER_ID: &str = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

type Log = Arc<Mutex<Vec<Event>>>;

fn client(url: &str, name: &str, uuid: &str, join: Join) -> (Arc<Client>, Log) {
    let log = Log::default();
    let l = log.clone();
    let c = Client::new(url, Profile::new(uuid.into(), name.into()), join, Box::new(move |_, e| l.lock().unwrap().push(e.clone())));
    tokio::spawn(c.clone().run());
    (c, log)
}

fn proven() -> Join {
    Box::new(|_| Box::pin(async { Ok(()) }))
}

fn plain(key: &str) -> UiError {
    UiError { key: key.into(), args: vec![] }
}

fn state(c: &Client) -> Value {
    serde_json::to_value(c.snapshot()).unwrap()
}

fn chat(c: &Client, conv: &str) -> Value {
    serde_json::to_value(c.chat(conv)).unwrap()
}

async fn until(what: &str, mut ok: impl FnMut() -> bool) {
    for _ in 0..500 {
        if ok() {
            return;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    panic!("timeout: {what}");
}

/// A server for one connection after the other; each gets the script.
async fn server<F, Fut>(script: F) -> String
where
    F: Fn(tokio_tungstenite::WebSocketStream<tokio::net::TcpStream>, usize) -> Fut + Send + Sync + 'static,
    Fut: std::future::Future<Output = ()> + Send,
{
    let l = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("ws://{}/", l.local_addr().unwrap());
    tokio::spawn(async move {
        let mut n = 0;
        loop {
            let (s, _) = l.accept().await.unwrap();
            script(tokio_tungstenite::accept_async(s).await.unwrap(), n).await;
            n += 1;
        }
    });
    url
}

type Ws = tokio_tungstenite::WebSocketStream<tokio::net::TcpStream>;

async fn read(ws: &mut Ws) -> Value {
    loop {
        if let Message::Text(t) = ws.next().await.unwrap().unwrap() {
            return serde_json::from_str(t.as_str()).unwrap();
        }
    }
}

async fn write(ws: &mut Ws, v: Value) {
    ws.send(Message::text(v.to_string())).await.unwrap();
}

async fn sign_in(ws: &mut Ws, welcome: Value) {
    let hello = read(ws).await;
    assert_eq!((hello["op"].as_str(), hello["v"].as_i64(), hello["profile"]["name"].as_str()), (Some("hello"), Some(1), Some("Alex")));
    write(ws, json!({"op": "challenge", "serverId": SERVER_ID})).await;
    assert_eq!(read(ws).await["op"], "login");
    write(ws, welcome).await;
    assert_eq!(read(ws).await["presence"]["state"], "LAUNCHER");
}

fn message(id: i64, conv: &str, sender: &str, text: &str) -> Value {
    json!({"id": id, "conv": conv, "sender": sender, "text": text, "at": id * 1000})
}

#[tokio::test]
async fn signs_in_and_keeps_unsent_messages_across_a_reconnect() {
    let conv = super::rules::dm(ALEX, STEVE);
    let (c1, joined) = (conv.clone(), Arc::new(Mutex::new(Vec::new())));
    let url = server(move |mut ws, n| {
        let conv = c1.clone();
        async move {
            let friend = |state: &str| json!({"profile": {"uuid": STEVE, "name": "Steve", "rank": "team"}, "presence": {"state": state, "detail": "§aplay.x.net", "version": "26.3"}, "since": 5});
            sign_in(&mut ws, json!({
                "op": "welcome", "self": {"uuid": ALEX, "name": "Alex", "rank": "rank_of_a_newer_server"}, "friends": [friend("MULTIPLAYER"), {"profile": {"uuid": "broken"}}],
                "conversations": [{"conv": conv, "unread": 2, "lastRead": 1, "othersRead": 0, "last": message(3, &conv, STEVE, "hi")}],
                "settings": {"requestPolicy": "nobody", "presenceMode": "busy"}, "blocked": [], "newerField": 1
            }))
            .await;
            let m = read(&mut ws).await;
            assert_eq!((m["op"].as_str(), m["text"].as_str()), (Some("msg.send"), Some("hallo")));
            if n == 0 {
                return; // the connection breaks before the server answered
            }
            let mut sent = message(4, &conv, ALEX, "hallo");
            sent["at"] = 9.into();
            write(&mut ws, json!({"op": "msg", "message": sent, "nonce": m["nonce"]})).await;
            write(&mut ws, json!({"op": "ok", "rid": m["rid"]})).await;
            // the player opens the chat: page, then read position
            let h = read(&mut ws).await;
            assert_eq!((h["op"].as_str(), h["before"].as_i64()), (Some("msg.history"), Some(0)));
            assert_eq!(read(&mut ws).await["op"], "msg.read");
            write(&mut ws, json!({"op": "history", "conv": conv, "complete": true, "messages": [message(3, &conv, STEVE, "hi"), message(2, &conv, STEVE, "erste"), message(4, &conv, ALEX, "hallo")]})).await;
            assert_eq!(read(&mut ws).await["id"], 4);
            write(&mut ws, json!({"op": "msg", "message": message(5, &conv, STEVE, "neu")})).await;
            assert_eq!(read(&mut ws).await["id"], 5);
            write(&mut ws, json!({"op": "self", "self": {"uuid": ALEX, "name": "Alex", "rank": "founder"}})).await;
            write(&mut ws, json!({"op": "presence", "uuid": STEVE, "presence": {"state": "OFFLINE"}})).await;
            tokio::time::sleep(Duration::from_secs(5)).await;
        }
    })
    .await;
    let j = joined.clone();
    let (c, log) = client(&url, "Alex", ALEX, Box::new(move |id| {
        j.lock().unwrap().push(id);
        Box::pin(async { Ok(()) })
    }));
    until("online", || state(&c)["status"] == "online").await;
    let s = state(&c);
    assert_eq!(s["friends"].as_array().unwrap().len(), 1);
    assert_eq!((s["friends"][0]["name"].as_str(), s["friends"][0]["presence"]["detail"].as_str()), (Some("Steve"), Some("play.x.net")));
    assert_eq!((s["requestPolicy"].as_str(), s["presenceMode"].as_str(), s["conversations"][&conv]["unread"].as_i64()), (Some("nobody"), Some("busy"), Some(2)));
    assert_eq!((s["me"]["rank"].as_str(), s["friends"][0]["rank"].as_str()), (Some(""), Some("team")), "unknown ranks are not shown");
    assert!(c.busy());
    c.send_message(&conv, "  hallo ");
    until("lost", || state(&c)["status"] == "offline").await;
    assert!(serde_json::to_value(c.chat(&conv)).unwrap()["pending"][0]["text"] == "hallo");
    c.reconnect();
    until("delivered", || serde_json::to_value(c.chat(&conv)).unwrap()["pending"].as_array().unwrap().is_empty()).await;
    assert_eq!(joined.lock().unwrap().len(), 2);
    c.focus(Some(conv.clone()));
    until("friend offline", || state(&c)["friends"][0]["presence"]["state"] == "offline").await;
    assert_eq!(state(&c)["me"]["rank"], "founder", "given while online");
    let chat = serde_json::to_value(c.chat(&conv)).unwrap();
    let ids: Vec<i64> = chat["messages"].as_array().unwrap().iter().map(|m| m["id"].as_i64().unwrap()).collect();
    assert_eq!((ids, chat["complete"].as_bool()), (vec![2, 3, 4, 5], Some(true)));
    assert_eq!(state(&c)["conversations"][&conv]["unread"], 0);
    let news = log.lock().unwrap().iter().filter(|e| matches!(e, Event::Message(_))).count();
    assert_eq!(news, 1, "only messages from others notify");
    c.close();
}

#[tokio::test]
async fn a_rejected_sign_in_waits_for_the_player() {
    let url = server(|mut ws, n| async move {
        read(&mut ws).await;
        if n < 2 {
            write(&mut ws, json!({"op": "challenge", "serverId": SERVER_ID})).await;
            let _ = ws.next().await;
        } else {
            write(&mut ws, json!({"op": "rejected", "code": "login.of_a_newer_server", "reason": "Bitte aktualisieren"})).await;
            let _ = ws.next().await;
        }
    })
    .await;
    let asked = Arc::new(Mutex::new(0));
    let a = asked.clone();
    let join: Join = Box::new(move |_| {
        *a.lock().unwrap() += 1;
        Box::pin(async { Err(End::Rejected(plain("social.no_session"))) })
    });
    let (c, _) = client(&url, "Alex", ALEX, join);
    until("rejected", || state(&c)["status"] == "rejected").await;
    assert_eq!(state(&c)["statusText"]["key"], "social.no_session");
    assert_eq!(c.call(json!({"op": "x"})).await.unwrap_err().key, "social.error.not_connected");
    c.reconnect();
    until("asked again", || *asked.lock().unwrap() == 2).await;
    until("rejected again", || state(&c)["status"] == "rejected").await;
    c.reconnect();
    until("rejected by the server", || state(&c)["statusText"]["args"][0] == "Bitte aktualisieren").await;
    c.close();
}

#[tokio::test]
async fn a_server_id_like_a_minecraft_hash_never_reaches_mojang() {
    let url = server(|mut ws, n| async move {
        if n > 0 {
            sign_in(&mut ws, json!({"op": "welcome"})).await;
            tokio::time::sleep(Duration::from_secs(5)).await;
            return;
        }
        read(&mut ws).await;
        write(&mut ws, json!({"op": "challenge", "serverId": &SERVER_ID[..41]})).await;
        assert!(!matches!(ws.next().await, Some(Ok(Message::Text(_)))), "no login");
    })
    .await;
    let asked = Arc::new(Mutex::new(Vec::new()));
    let a = asked.clone();
    let (c, _) = client(&url, "Alex", ALEX, Box::new(move |id| {
        a.lock().unwrap().push(id);
        Box::pin(async { Ok(()) })
    }));
    until("refused", || state(&c)["statusText"]["key"] == "social.error.bad_challenge").await;
    assert_eq!(state(&c)["status"], "offline");
    assert!(asked.lock().unwrap().is_empty());
    until("online by itself", || state(&c)["status"] == "online").await;
    assert_eq!(*asked.lock().unwrap(), [SERVER_ID]);
    c.close();
}

#[tokio::test]
async fn a_short_failure_of_mojang_is_a_lost_connection() {
    let url = server(|mut ws, n| async move {
        if n > 1 {
            sign_in(&mut ws, json!({"op": "welcome"})).await;
            tokio::time::sleep(Duration::from_secs(5)).await;
            return;
        }
        read(&mut ws).await;
        write(&mut ws, json!({"op": "challenge", "serverId": SERVER_ID})).await;
        if n == 1 {
            assert_eq!(read(&mut ws).await["op"], "login");
            write(&mut ws, json!({"op": "rejected", "code": "login.mojang_unreachable", "args": [], "reason": "x", "retry": true})).await;
        }
        let _ = ws.next().await;
    })
    .await;
    let asked = Arc::new(Mutex::new(0));
    let a = asked.clone();
    let (c, _) = client(&url, "Alex", ALEX, Box::new(move |_| {
        *a.lock().unwrap() += 1;
        let first = *a.lock().unwrap() == 1;
        Box::pin(async move { if first { Err(End::Lost(plain("social.error.mojang_unreachable"))) } else { Ok(()) } })
    }));
    // nobody presses "reconnect"
    for key in ["social.error.mojang_unreachable", "social.server.login.mojang_unreachable"] {
        until(key, || state(&c)["statusText"]["key"] == key).await;
        assert_eq!(state(&c)["status"], "offline");
    }
    until("online", || state(&c)["status"] == "online").await;
    assert_eq!(*asked.lock().unwrap(), 3);
    c.close();
}

#[test]
fn only_a_refused_session_needs_the_player() {
    assert!(super::joined(200).is_ok() && super::joined(204).is_ok());
    for code in [401, 403] {
        assert_eq!(super::joined(code), Err(End::Rejected(plain("social.session_expired"))));
    }
    for code in [429, 500, 502, 503, 504] {
        assert!(matches!(super::joined(code), Err(End::Lost(_))), "{code}");
    }
}

#[tokio::test]
async fn sending_again_keeps_nonce_and_order() {
    let conv = super::rules::dm(ALEX, STEVE);
    let (sent, confirm) = (Arc::new(Mutex::new(Vec::new())), Arc::new(tokio::sync::Notify::new()));
    let (c1, s1, go) = (conv.clone(), sent.clone(), confirm.clone());
    let url = server(move |mut ws, n| {
        let (conv, sent, go) = (c1.clone(), s1.clone(), go.clone());
        async move {
            sign_in(&mut ws, json!({"op": "welcome"})).await;
            let mut rids = Vec::new();
            for _ in 0..3 {
                let m = read(&mut ws).await;
                sent.lock().unwrap().push((m["text"].clone(), m["nonce"].clone()));
                rids.push(m["rid"].clone());
            }
            if n == 0 {
                return; // no answer: the client cannot know whether they arrived
            }
            write(&mut ws, json!({"op": "error", "rid": rids[0], "code": "rate.messages", "args": ["8"], "message": "x"})).await;
            let again = read(&mut ws).await;
            sent.lock().unwrap().push((again["text"].clone(), again["nonce"].clone()));
            go.notified().await;
            for (i, rid) in [(1, &rids[1]), (2, &rids[2]), (0, &again["rid"])] {
                let (text, nonce) = sent.lock().unwrap()[i].clone();
                write(&mut ws, json!({"op": "msg", "message": message(i as i64 + 1, &conv, ALEX, text.as_str().unwrap()), "nonce": nonce})).await;
                write(&mut ws, json!({"op": "ok", "rid": rid})).await;
            }
            tokio::time::sleep(Duration::from_secs(5)).await;
        }
    })
    .await;
    let (c, _) = client(&url, "Alex", ALEX, proven());
    let pending = |c: &Client| -> Vec<String> { chat(c, &conv)["pending"].as_array().unwrap().iter().map(|p| p["text"].as_str().unwrap().to_string()).collect() };
    until("online", || state(&c)["status"] == "online").await;
    for text in ["a", "b", "c"] {
        c.send_message(&conv, text);
    }
    until("lost", || state(&c)["status"] == "offline").await;
    c.reconnect();
    until("refused", || chat(&c, &conv)["pending"][0]["error"]["key"] == "social.server.rate.messages").await;
    let failed = chat(&c, &conv)["pending"][0].clone();
    assert_eq!(failed["error"]["args"], json!(["8"]));
    c.retry_message(failed["nonce"].as_str().unwrap());
    until("sent again", || sent.lock().unwrap().len() == 7).await;
    assert_eq!(pending(&c), ["a", "b", "c"]);
    assert_eq!(chat(&c, &conv)["pending"][0]["nonce"], failed["nonce"]);
    let log = sent.lock().unwrap().clone();
    assert_eq!(log.iter().map(|(text, _)| text.as_str().unwrap()).collect::<String>(), "abcabca");
    assert_eq!((&log[..3], &log[0]), (&log[3..6], &log[6]), "the same nonces");
    confirm.notify_one();
    until("delivered", || pending(&c).is_empty()).await;
    c.close();
}

#[tokio::test]
async fn a_missing_history_can_be_asked_for_again() {
    let conv = super::rules::dm(ALEX, STEVE);
    let asked = Arc::new(Mutex::new(Vec::new()));
    let (c1, a1) = (conv.clone(), asked.clone());
    let url = server(move |mut ws, n| {
        let (conv, asked) = (c1.clone(), a1.clone());
        async move {
            sign_in(&mut ws, json!({"op": "welcome"})).await;
            loop {
                let Some(Ok(Message::Text(t))) = ws.next().await else { return };
                let h: Value = serde_json::from_str(t.as_str()).unwrap();
                assert_eq!(h["op"], "msg.history");
                asked.lock().unwrap().push(h["before"].as_i64().unwrap());
                let count = asked.lock().unwrap().len();
                match count {
                    1 => write(&mut ws, json!({"op": "error", "rid": h["rid"], "code": "conv.not_found", "args": [], "message": "x"})).await,
                    2 => {} // never answered
                    // an older server: no `ok`
                    3 => write(&mut ws, json!({"op": "history", "conv": conv, "complete": false, "messages": [message(5, &conv, STEVE, "hi")]})).await,
                    4 => return, // the connection breaks
                    _ => {
                        assert_eq!(n, 1);
                        write(&mut ws, json!({"op": "history", "conv": conv, "complete": true, "messages": [message(5, &conv, STEVE, "hi")]})).await;
                        write(&mut ws, json!({"op": "ok", "rid": h["rid"]})).await;
                    }
                }
            }
        }
    })
    .await;
    let (c, log) = client(&url, "Alex", ALEX, proven());
    until("online", || state(&c)["status"] == "online").await;
    c.load_history(&conv);
    until("refused", || chat(&c, &conv)["error"]["key"] == "social.server.conv.not_found").await;
    c.load_history(&conv);
    assert!(chat(&c, &conv)["error"].is_null(), "asked again");
    until("the unanswered request ends", || {
        let again = asked.lock().unwrap().len() == 3;
        if !again {
            c.load_history(&conv);
        }
        again
    })
    .await;
    until("loaded", || chat(&c, &conv)["loaded"] == true).await;
    c.load_history(&conv);
    until("lost", || state(&c)["status"] == "offline").await;
    c.reconnect();
    until("online again", || state(&c)["status"] == "online").await;
    c.load_history(&conv);
    until("complete", || chat(&c, &conv)["complete"] == true).await;
    assert_eq!(*asked.lock().unwrap(), [0, 0, 0, 5, 0]);
    assert!(!log.lock().unwrap().iter().any(|e| matches!(e, Event::Error { .. })));
    c.close();
}

#[tokio::test]
async fn notices_come_in_the_language_of_the_launcher() {
    let url = server(|mut ws, _| async move {
        sign_in(&mut ws, json!({"op": "welcome"})).await;
        write(&mut ws, json!({"op": "notice", "code": "group.notice.added", "args": ["Steve", "Squ\u{202e}ad"], "text": "x"})).await;
        write(&mut ws, json!({"op": "notice", "code": "newer.code", "args": [], "text": "Neu"})).await;
        write(&mut ws, json!({"op": "notice", "code": "newer.code"})).await;
        write(&mut ws, json!({"op": "notice", "text": "Alt"})).await;
        tokio::time::sleep(Duration::from_secs(5)).await;
    })
    .await;
    let (c, log) = client(&url, "Alex", ALEX, proven());
    let notices = || -> Vec<UiError> { log.lock().unwrap().iter().filter_map(|e| if let Event::Notice { notice } = e { Some(notice.clone()) } else { None }).collect() };
    until("notices", || notices().len() == 3).await;
    let text = |key: &str, args: &[&str]| UiError { key: key.into(), args: args.iter().map(|a| a.to_string()).collect() };
    assert_eq!(notices(), [text("social.server.group.notice.added", &["Steve", "Squad"]), text("error.plain", &["Neu"]), text("error.plain", &["Alt"])]);
    c.close();
}

/// The server's list is the measure: a new code there needs its texts here.
#[test]
fn every_code_of_the_server_has_a_text() {
    let read = |file: &str| -> BTreeMap<String, String> {
        let path = Path::new(env!("CARGO_MANIFEST_DIR")).join(file);
        let raw = std::fs::read_to_string(&path).unwrap_or_else(|e| panic!("{}: {e}", path.display()));
        serde_json::from_str(&raw).unwrap()
    };
    let placeholder = regex::Regex::new(r"\{\d+\}").unwrap();
    let placeholders = |s: &str| -> BTreeSet<String> { placeholder.find_iter(s).map(|m| m.as_str().to_string()).collect() };
    let codes = read("../../lumora-social-server/src/main/resources/lang/de_de.json");
    assert!(!codes.is_empty());
    for lang in ["de_de", "en_us"] {
        let own = read(&format!("../resources/lang/{lang}.json"));
        let wrong: Vec<&String> = codes
            .iter()
            .filter(|(code, text)| own.get(&format!("social.server.{code}")).is_none_or(|t| t.trim().is_empty() || placeholders(t) != placeholders(text)))
            .map(|(code, _)| code)
            .collect();
        assert!(wrong.is_empty(), "{lang}: missing or with other placeholders: {wrong:?}");
    }
}

#[test]
fn actions_are_cleaned_before_sending() {
    let e = Action::AddFriend { name: "no name".into() }.request().unwrap_err();
    assert_eq!(e.key, "social.error.invalid_name");
    let a: Action = serde_json::from_value(json!({"do": "createGroup", "group": {"name": " A\nB ", "description": "x", "icon": "nope", "color": 1}})).unwrap();
    assert_eq!(a.request().unwrap(), json!({"op": "group.create", "name": "A B", "description": "x", "icon": "circle", "color": 0x18B4CC}));
    assert_eq!(super::shortened(&"ä".repeat(200)).chars().count(), 119);
}

#[tokio::test]
#[ignore = "needs a running lumora-social-server --dev-auth"]
async fn real_server() {
    let url = std::env::var("LUMORA_SOCIAL_TEST").unwrap();
    let (alex, _) = client(&url, "Alex", ALEX, proven());
    let (steve, seen) = client(&url, "Steve", STEVE, proven());
    until("both online", || state(&alex)["status"] == "online" && state(&steve)["status"] == "online").await;
    let act = |c: &Arc<Client>, a: Action| {
        let (c, body) = (c.clone(), a.request().unwrap());
        async move { c.call(body).await }
    };
    act(&alex, Action::AddFriend { name: "Steve".into() }).await.unwrap();
    until("request", || state(&steve)["requests"][0]["incoming"] == true).await;
    act(&steve, Action::AcceptFriend { uuid: ALEX.into() }).await.unwrap();
    until("friends", || state(&alex)["friends"][0]["presence"]["state"] == "launcher").await;
    let conv = super::rules::dm(ALEX, STEVE);
    alex.send_message(&conv, "Hallo Steve");
    until("message", || seen.lock().unwrap().iter().any(|e| matches!(e, Event::Message(m) if m.text == "Hallo Steve"))).await;
    until("unread", || state(&steve)["conversations"][&conv]["unread"] == 1).await;
    steve.focus(Some(conv.clone()));
    until("read by steve", || state(&alex)["conversations"][&conv]["othersRead"].as_i64() > Some(0)).await;
    let group = GroupFields { name: "Squad".into(), description: "Test".into(), icon: "flag".into(), color: 0x8B5CF6 };
    let id = act(&alex, Action::CreateGroup { group }).await.unwrap()["id"].as_str().unwrap().to_string();
    act(&alex, Action::AddMember { id: id.clone(), uuid: STEVE.into() }).await.unwrap();
    let role = RoleFields { id: None, name: "Stratege".into(), icon: "star".into(), color: 0x4F7CFF, manage: true };
    act(&alex, Action::SaveRole { id: id.clone(), role }).await.unwrap();
    until("role", || state(&steve)["groups"][0]["roles"].as_array().is_some_and(|r| r.len() == 3)).await;
    let roles = state(&steve)["groups"][0]["roles"].clone();
    assert_eq!((roles[0]["id"].as_str(), roles[1]["name"].as_str(), roles[2]["id"].as_str()), (Some("owner"), Some("Stratege"), Some("member")));
    let denied = act(&steve, Action::DeleteGroup { id: id.clone() }).await.unwrap_err();
    assert_eq!(denied.key, "social.server.group.owner_delete");
    act(&steve, Action::Mute { conv: format!("g:{id}"), muted: true }).await.unwrap();
    until("muted", || state(&steve)["conversations"][format!("g:{id}")]["muted"] == true).await;
    act(&alex, Action::DeleteGroup { id }).await.unwrap();
    until("group gone", || state(&steve)["groups"].as_array().unwrap().is_empty()).await;
    act(&steve, Action::PresenceMode { value: "invisible".into() }).await.unwrap();
    until("invisible", || state(&alex)["friends"][0]["presence"]["state"] == "offline").await;
    act(&steve, Action::Block { uuid: ALEX.into() }).await.unwrap();
    until("blocked", || state(&alex)["friends"].as_array().unwrap().is_empty() && state(&steve)["blocked"][0]["name"] == "Alex").await;
    alex.close();
    steve.close();
}
