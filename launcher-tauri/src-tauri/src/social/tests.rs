//! The client against its own message handling, and (ignored, needs Java) against the real Lumora Social server:
//! `java -jar lumora-social-server.jar --dev-auth --bind 127.0.0.1 --port 25699 --data <empty folder>`, then
//! `LUMORA_SOCIAL_TEST=ws://127.0.0.1:25699/ cargo test social -- --ignored`.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use serde_json::{json, Value};
use tokio_tungstenite::tungstenite::Message;

use super::client::{Client, Event, Join};
use super::model::Profile;
use super::{Action, GroupFields, RoleFields};
use crate::UiError;

const ALEX: &str = "11111111111111111111111111111111";
const STEVE: &str = "22222222222222222222222222222222";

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

fn state(c: &Client) -> Value {
    serde_json::to_value(c.snapshot()).unwrap()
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
    write(ws, json!({"op": "challenge", "serverId": "0123456789abcdef0123"})).await;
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
            write(&mut ws, json!({"op": "challenge", "serverId": "0123456789abcdef"})).await;
            let _ = ws.next().await;
        } else {
            write(&mut ws, json!({"op": "rejected", "reason": "Bitte aktualisieren"})).await;
            let _ = ws.next().await;
        }
    })
    .await;
    let asked = Arc::new(Mutex::new(0));
    let a = asked.clone();
    let join: Join = Box::new(move |_| {
        *a.lock().unwrap() += 1;
        Box::pin(async { Err(UiError { key: "social.no_session".into(), args: vec![] }) })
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
    assert_eq!(denied.key, "error.plain");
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
