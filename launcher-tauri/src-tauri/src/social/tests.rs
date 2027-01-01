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
use super::account::{explain, readable};
use super::model::{Deletion, Limits, Overview, Profile};
use super::moderation::{Entry, Limit, Report};
use super::sort::{MetaPatch, Place};
use super::notes::{Change, Notes};
use super::{save_folder, Action, Social};
use crate::UiError;

const ALEX: &str = "11111111111111111111111111111111";
const STEVE: &str = "22222222222222222222222222222222";
const CARL: &str = "33333333333333333333333333333333";
const SERVER_ID: &str = "0123456789abcdef0123456789abcdef01234567";

type Log = Arc<Mutex<Vec<Event>>>;

fn client(url: &str, name: &str, uuid: &str, join: Join) -> (Arc<Client>, Log) {
    let log = Log::default();
    let l = log.clone();
    let c = Client::new(url, Profile::new(uuid.into(), name.into()), join, Box::new(move |_, e| l.lock().unwrap().push(e.clone())), None);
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
async fn signs_in_again_and_reads_old_messages() {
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
            if n == 0 {
                return; // the connection breaks
            }
            write(&mut ws, json!({"op": "msg", "message": message(4, &conv, ALEX, "hallo")})).await; // from the game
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
    // before the first connection it is offline, too
    until("signed in", || !state(&c)["friends"].as_array().unwrap().is_empty()).await;
    until("lost", || state(&c)["status"] == "offline").await;
    let s = state(&c);
    assert_eq!(s["friends"].as_array().unwrap().len(), 1);
    assert_eq!((s["friends"][0]["name"].as_str(), s["friends"][0]["presence"]["detail"].as_str()), (Some("Steve"), Some("play.x.net")));
    assert_eq!((s["requestPolicy"].as_str(), s["presenceMode"].as_str(), s["conversations"][&conv]["unread"].as_i64()), (Some("nobody"), Some("busy"), Some(2)));
    assert_eq!((s["me"]["rank"].as_str(), s["friends"][0]["rank"].as_str()), (Some(""), Some("team")), "unknown ranks are not shown");
    assert!(c.busy());
    c.reconnect();
    until("online again", || state(&c)["status"] == "online").await;
    until("the message", || log.lock().unwrap().iter().any(|e| matches!(e, Event::Conversation { .. }))).await;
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
    assert_eq!(c.call(json!({"op": "x"})).await.unwrap_err().error.key, "social.error.not_connected");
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
        write(&mut ws, json!({"op": "challenge", "serverId": SERVER_ID.replacen('0', "1", 1)})).await;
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

#[tokio::test]
async fn encrypted_groups_are_kept_apart_from_the_old_ones() {
    let (id, other) = ("ab".repeat(16), "cd".repeat(16));
    let (i, o) = (id.clone(), other.clone());
    let go = Arc::new(tokio::sync::Notify::new());
    let g = go.clone();
    let url = server(move |mut ws, _| {
        let (id, other, go) = (i.clone(), o.clone(), g.clone());
        async move {
            let steve = json!({"uuid": STEVE, "name": "Steve"});
            let invite = |id: &str| json!({"id": id, "from": steve, "until": 9, "members": 2});
            sign_in(&mut ws, json!({"op": "welcome", "groupInvites": [invite(&id), {"id": "short"}], "encryptedGroups": []})).await;
            write(&mut ws, json!({"op": "group.invite", "invite": invite(&other)})).await;
            write(&mut ws, json!({"op": "group.invite.gone", "id": id})).await;
            write(&mut ws, json!({"op": "group", "group": {"id": id, "encrypted": true, "owner": STEVE, "created": 1,
                "members": [{"profile": steve, "role": 0, "joined": 1}, {"profile": {"uuid": ALEX, "name": "Alex"}, "role": 3, "joined": 2}],
                "roles": [[0, 127]], "invites": [{"profile": {"uuid": CARL, "name": "Carl"}, "by": STEVE, "role": 3, "until": 5}],
                "links": [{"id": other, "by": STEVE, "uses": 3, "used": 1, "until": 7}, {"id": "x"}]}})).await;
            write(&mut ws, json!({"op": "typing", "chat": id, "uuid": STEVE})).await;
            write(&mut ws, json!({"op": "typing", "chat": id, "uuid": CARL})).await; // only invited
            go.notified().await;
            write(&mut ws, json!({"op": "group.removed", "id": id, "why": "kicked"})).await;
            tokio::time::sleep(Duration::from_secs(5)).await;
        }
    })
    .await;
    let (c, log) = client(&url, "Alex", ALEX, proven());
    until("the group", || state(&c)["circles"][&id].is_object()).await;
    until("somebody writes", || log.lock().unwrap().iter().any(|e| matches!(e, Event::Typing { .. }))).await;
    let s = state(&c);
    assert_eq!((&s["groups"], s["groupInvites"].as_array().unwrap().len(), &s["groupInvites"][0]["id"]), (&json!([]), 1, &json!(other)));
    let circle = &s["circles"][&id];
    assert_eq!((circle["members"][1]["name"].as_str(), circle["invites"][0]["name"].as_str()), (Some("Alex"), Some("Carl")));
    assert_eq!(circle["links"], json!([{"id": other, "by": STEVE, "uses": 3, "used": 1, "until": 7}]));
    go.notify_one();
    until("removed", || state(&c)["circles"].as_object().unwrap().is_empty()).await;
    let typing: Vec<String> = log.lock().unwrap().iter().filter_map(|e| if let Event::Typing { uuid, .. } = e { Some(uuid.clone()) } else { None }).collect();
    assert_eq!(typing, [STEVE]);
    c.close();
}

#[tokio::test]
async fn limits_mute_and_deletion_come_from_the_server() {
    let go = Arc::new(tokio::sync::Notify::new());
    let g = go.clone();
    let url = server(move |mut ws, n| {
        let go = g.clone();
        async move {
            let hello = read(&mut ws).await;
            let caps = json!(["account", "privacy", "friend.meta", "status", "report", "profile", "notify", "discover", "worlds"]);
            assert_eq!((hello["op"].as_str(), &hello["caps"]), (Some("hello"), &caps));
            write(&mut ws, json!({"op": "challenge", "serverId": SERVER_ID})).await;
            assert_eq!(read(&mut ws).await["op"], "login");
            if n > 0 {
                // an older server
                write(&mut ws, json!({"op": "welcome"})).await;
                tokio::time::sleep(Duration::from_secs(5)).await;
                return;
            }
            let limits = json!({"message": 5, "groupName": 0, "groupDescription": "x", "friends": 10, "fileSize": 10, "fileDays": 30});
            write(&mut ws, json!({"op": "welcome", "caps": ["account"], "limits": limits})).await;
            assert_eq!(read(&mut ws).await["op"], "presence");
            write(&mut ws, json!({"op": "account", "deletion": {"requested": 1, "due": 2}, "mutedUntil": -1})).await;
            let m = read(&mut ws).await;
            write(&mut ws, json!({"op": "error", "rid": m["rid"], "code": "account.muted_until", "args": ["1798300000000"], "message": "x", "retryAfter": 4000})).await;
            go.notified().await;
            write(&mut ws, json!({"op": "account", "deletion": null, "mutedUntil": 77})).await;
            go.notified().await;
        }
    })
    .await;
    let (c, _) = client(&url, "Alex", ALEX, proven());
    until("muted", || state(&c)["account"]["mutedUntil"] == -1).await;
    assert_eq!(state(&c)["account"]["deletion"], json!({"requested": 1, "due": 2}));
    assert_eq!(state(&c)["limits"], json!({"message": 5, "groupName": 32, "groupDescription": 300, "friends": 10, "fileSize": 10, "fileDays": 30}), "nonsense is ignored");
    let refused = c.call(json!({"op": "friend.request", "name": "Steve"})).await.unwrap_err();
    let muted = json!({"key": "social.server.account.muted_until", "args": ["1798300000000"], "retryAfter": 4000});
    assert_eq!(serde_json::to_value(refused).unwrap(), muted);
    go.notify_one();
    until("kept", || state(&c)["account"] == json!({"deletion": null, "mutedUntil": 77})).await;
    c.set_deletion(Some(Deletion { requested: 3, due: 4 }));
    assert_eq!(state(&c)["account"]["deletion"]["due"], 4);
    go.notify_one();
    until("lost", || state(&c)["status"] == "offline").await;
    assert_eq!(state(&c)["account"]["mutedUntil"], 77, "still true without a connection");
    c.reconnect();
    until("online", || state(&c)["status"] == "online").await;
    assert_eq!(state(&c)["account"], json!({"deletion": null, "mutedUntil": 0}));
    assert_eq!(state(&c)["limits"]["message"], 500);
    c.close();
}

#[test]
fn unreasonable_limits_are_ignored() {
    let read = |v: Value| Limits::read(Some(&v));
    for v in [json!(null), json!([]), json!({"message": -1}), json!({"message": 1e9}), json!({"message": 4001}), json!({"message": "9"})] {
        assert_eq!(read(v.clone()), Limits::default(), "{v}");
    }
    let all = json!({"message": 1000, "groupName": 40, "groupDescription": 500, "friends": 600, "fileSize": 26});
    assert_eq!(read(all), Limits { message: 1000, group_name: 40, group_description: 500, friends: 600, file_size: 25, file_days: 0 }, "a newer server may take more than this client");
}

#[test]
fn the_own_account_is_read_tolerantly() {
    let o = json!({"uuid": ALEX, "name": "Alex", "rank": "team", "firstSeen": 5, "deletion": null, "sanctions": [
        {"kind": "mute", "reason": "§cSpam\u{202e}", "issued": 1, "expires": 9}, {"kind": "ban", "reason": "x", "issued": 1, "expires": null}, {"kind": "newer"}]});
    let me = serde_json::to_value(Overview::read(&o).unwrap()).unwrap();
    assert_eq!((me["name"].as_str(), me["rank"].as_str(), me["firstSeen"].as_i64()), (Some("Alex"), Some("team"), Some(5)));
    assert_eq!(me["sanctions"], json!([{"kind": "mute", "reason": "Spam", "issued": 1, "expires": 9}, {"kind": "ban", "reason": "x", "issued": 1, "expires": 0}]));
    assert!(Overview::read(&json!({"name": "Alex"})).is_none());
}

#[test]
fn refusals_of_the_rest_api_have_a_text() {
    let refused = |code: &str, retry_after| explain(lumora_builds::Error::Refused { code: code.into(), args: vec![], retry_after });
    let e = refused("rate_limited", Some(90));
    assert_eq!((e.error, e.retry_after), (plain("social.server.rate_limited"), 90_000));
    assert_eq!(refused("rate_limited", Some(u64::MAX)).retry_after, 0);
    let e = refused("of_a_newer_server", None).error;
    assert_eq!((e.key.as_str(), e.args), ("social.account.error.refused", vec!["of_a_newer_server".to_string()]));
    assert_eq!(explain(lumora_builds::Error::NotFound).error.key, "social.account.error.unsupported");
}

#[test]
fn an_export_is_readable_and_unchanged() {
    let json = r#"{"b":[1, {"x":"a\"{,: \\"}],"a":{ },"e":[],"n":null}"#;
    let out = String::from_utf8(readable(json)).unwrap();
    assert_eq!(out, "{\n  \"b\": [\n    1,\n    {\n      \"x\": \"a\\\"{,: \\\\\"\n    }\n  ],\n  \"a\": {},\n  \"e\": [],\n  \"n\": null\n}\n");
    assert_eq!(serde_json::from_str::<Value>(&out).unwrap(), serde_json::from_str::<Value>(json).unwrap());
}

#[tokio::test]
async fn privacy_status_and_order_of_the_friends() {
    let (go, asked) = (Arc::new(tokio::sync::Notify::new()), Arc::new(Mutex::new(Vec::new())));
    let (g, a) = (go.clone(), asked.clone());
    let url = server(move |mut ws, n| {
        let (go, asked) = (g.clone(), a.clone());
        async move {
            let friends = json!([
                {"profile": {"uuid": STEVE, "name": "Steve"}, "presence": {"state": "MENU", "activity": false}, "since": 1,
                 "statusText": {"text": "§cBaut", "emoji": "house", "until": 0}, "lastSeen": 7},
                {"profile": {"uuid": CARL, "name": "Carl"}, "presence": {"state": "OFFLINE"}, "since": 1}]);
            if n > 0 {
                // an older server
                sign_in(&mut ws, json!({"op": "welcome", "friends": friends})).await;
                tokio::time::sleep(Duration::from_secs(5)).await;
                return;
            }
            let caps = ["account", "privacy", "friend.meta", "status", "report", "newer"];
            sign_in(&mut ws, json!({"op": "welcome", "caps": caps, "friends": friends,
                "settings": {"requestPolicy": "everyone", "presenceMode": "online",
                    "statusText": {"text": "Hi", "emoji": "../x", "until": 9}}}))
            .await;
            write(&mut ws, json!({"op": "privacy", "levels": {"online": "nobody", "party": "of_a_newer_server"},
                "exceptions": [{"profile": {"uuid": STEVE, "name": "Steve"}, "key": "online", "allow": true}, {"key": "online"}]}))
            .await;
            write(&mut ws, json!({"op": "friend.meta", "full": true,
                "friends": {(STEVE): {"favorite": true, "position": 5, "folders": [2, 2, -1]}},
                "folders": [{"id": 2, "position": 9, "color": 1, "icon": "star"}, {"id": 1, "position": 3, "color": 0xF5B342}, {"id": 0}]}))
            .await;
            go.notified().await;
            write(&mut ws, json!({"op": "presence", "uuid": STEVE, "presence": {"state": "SINGLEPLAYER", "afk": 3}})).await;
            write(&mut ws, json!({"op": "friend.meta", "friends": {(STEVE): {"pinned": true}}})).await;
            go.notified().await;
            let gone = json!({"op": "presence", "uuid": STEVE, "presence": {"state": "OFFLINE"}, "statusText": null, "lastSeen": 0});
            write(&mut ws, gone).await;
            write(&mut ws, json!({"op": "friend.meta", "friends": {(STEVE): null}, "folders": []})).await;
            // the player pins Carl: refused, then sorts him: accepted
            for code in [Some("rate.changes"), None] {
                let m = read(&mut ws).await;
                asked.lock().unwrap().push(m.clone());
                match code {
                    Some(c) => {
                        go.notified().await;
                        write(&mut ws, json!({"op": "error", "rid": m["rid"], "code": c, "args": [], "message": "x"})).await;
                    }
                    None => write(&mut ws, json!({"op": "ok", "rid": m["rid"]})).await,
                }
            }
        }
    })
    .await;
    let (c, _) = client(&url, "Alex", ALEX, proven());
    let friend = |name: &str| state(&c)["friends"].as_array().unwrap().iter().find(|f| f["name"] == name).cloned().unwrap_or_default();
    until("sorted", || state(&c)["folders"].as_array().is_some_and(|f| f.len() == 2)).await;
    let s = state(&c);
    assert_eq!(s["caps"], json!(["account", "privacy", "friend.meta", "status", "report"]));
    assert_eq!(s["ownStatus"], json!({"text": "Hi", "emoji": "", "until": 9}));
    let first = json!({"id": 1, "position": 3, "color": 0xF5B342, "icon": "circle"});
    assert_eq!(s["folders"], json!([first, {"id": 2, "position": 9, "color": 0, "icon": "star"}]));
    let level = |key: &str| s["privacy"]["settings"].as_array().unwrap().iter().find(|p| p["key"] == key).unwrap()["level"].clone();
    let levels = (level("online"), level("party"), level("search"));
    assert_eq!(levels, (json!("nobody"), json!("nobody"), json!("everyone")), "never a wrong promise");
    assert_eq!(s["privacy"]["exceptions"].as_array().unwrap().len(), 1);
    let steve = friend("Steve");
    let told = (&steve["statusText"]["text"], &steve["lastSeen"], &steve["presence"]["activity"]);
    assert_eq!(told, (&json!("Baut"), &json!(7), &json!(false)));
    assert_eq!(steve["meta"], json!({"favorite": true, "pinned": false, "position": 5, "color": 0, "folders": [2]}));
    go.notify_one();
    until("a part changed", || friend("Steve")["meta"]["pinned"] == true).await;
    let steve = friend("Steve");
    let told = (&steve["meta"]["favorite"], &steve["statusText"]["emoji"], &steve["presence"]["afk"]);
    assert_eq!(told, (&json!(true), &json!("house"), &json!(3)));
    go.notify_one();
    until("cleared", || state(&c)["folders"].as_array().unwrap().is_empty()).await;
    let steve = friend("Steve");
    assert_eq!((&steve["meta"]["favorite"], &steve["statusText"], &steve["lastSeen"]), (&json!(false), &json!(null), &json!(0)));

    let pin = MetaPatch { pinned: Some(true), ..MetaPatch::default() };
    let (c2, waiting) = (c.clone(), go.clone());
    let seen = tokio::spawn(async move {
        until("shown at once", || state(&c2)["friends"].as_array().unwrap().iter().any(|f| f["meta"]["pinned"] == true)).await;
        waiting.notify_one();
    });
    let refused = c.sort_friend(CARL, pin, None).await.unwrap_err();
    seen.await.unwrap();
    assert_eq!(refused.error.key, "social.server.rate.changes");
    assert_eq!(friend("Carl")["meta"]["pinned"], false, "taken back");
    let up = Place { after: None, before: Some(STEVE.into()) };
    c.sort_friend(CARL, MetaPatch { folders: Some(vec![7]), ..MetaPatch::default() }, Some(up)).await.unwrap();
    assert_eq!(friend("Carl")["meta"]["position"], -1024);
    let sent = asked.lock().unwrap().clone();
    let without_rid = |m: &Value| {
        let mut m = m.clone();
        m.as_object_mut().unwrap().remove("rid");
        m
    };
    assert_eq!(without_rid(&sent[0]), json!({"op": "friend.meta", "uuid": CARL, "pinned": true}));
    let first = json!({"op": "friend.meta", "uuid": CARL, "position": -1024, "folders": []});
    assert_eq!(without_rid(&sent[1]), first, "unknown folders are left out");

    until("lost", || state(&c)["status"] == "offline").await;
    c.reconnect();
    until("older server", || state(&c)["status"] == "online").await;
    let s = state(&c);
    assert_eq!((&s["caps"], &s["privacy"], &s["ownStatus"]), (&json!([]), &json!(null), &json!(null)));
    assert_eq!(friend("Carl")["meta"]["position"], 0);
    c.close();
}

/// Whatever was open or on its way for the account from before does nothing to the new one.
#[tokio::test]
async fn commands_are_only_for_the_account_they_were_meant_for() {
    let social = Social::default();
    let switch = |to: Option<(&str, &str)>| {
        let new = |(name, uuid): (&str, &str)| {
            Client::new("ws://127.0.0.1:1/", Profile::new(uuid.into(), name.into()), proven(), Box::new(|_, _| {}), None)
        };
        *social.client.lock().unwrap() = to.map(new);
    };
    let of = |me: &str| social.of(me).map(|c| c.uuid().to_string()).map_err(|e| e.key);
    let changed = || Err("social.error.account_changed".to_string());
    switch(Some(("Alex", ALEX)));
    assert_eq!((of(ALEX), of(STEVE), of("")), (Ok(ALEX.into()), changed(), changed()));
    switch(Some(("Steve", STEVE)));
    assert_eq!((of(ALEX), of(STEVE)), (changed(), Ok(STEVE.into())));
    switch(None);
    assert_eq!((of(STEVE), of("")), (changed(), changed()));
}

#[tokio::test]
async fn a_new_folder_needs_room_for_its_name_and_takes_a_friend_at_once() {
    let asked = Arc::new(Mutex::new(Vec::new()));
    let a = asked.clone();
    let url = server(move |mut ws, _| {
        let asked = a.clone();
        async move {
            let friends = json!([{"profile": {"uuid": STEVE, "name": "Steve"}, "presence": {"state": "OFFLINE"}, "since": 1}]);
            sign_in(&mut ws, json!({"op": "welcome", "caps": ["friend.meta"], "friends": friends})).await;
            // says nothing about the folder but its number
            for _ in 0..2 {
                let m = read(&mut ws).await;
                write(&mut ws, json!({"op": "ok", "rid": m["rid"], "id": 7})).await;
                asked.lock().unwrap().push(m);
            }
            tokio::time::sleep(Duration::from_secs(5)).await;
        }
    })
    .await;
    let (c, _) = client(&url, "Alex", ALEX, proven());
    until("online", || state(&c)["status"] == "online").await;
    let d = tempfile::tempdir().unwrap();
    let file = d.path().join(format!("{ALEX}.json"));
    std::fs::write(&file, json!({"schema": 1, "newer": "x".repeat((1 << 20) - 60)}).to_string()).unwrap();
    let kept = Arc::new(Notes::new(d.path().into()));
    let full = save_folder(&c, kept.clone(), None, "Bauen".into(), "star", 0).await.unwrap_err();
    assert_eq!(full.error.key, "social.notes.full");
    assert!(asked.lock().unwrap().is_empty() && state(&c)["folders"] == json!([]), "the server was not asked");

    std::fs::remove_file(&file).unwrap();
    let saved = save_folder(&c, kept.clone(), None, "Bauen".into(), "star", 0).await.unwrap();
    assert_eq!((saved.id, saved.notes.folders["7"].as_str()), (7, "Bauen"));
    assert_eq!(state(&c)["folders"], json!([{"id": 7, "position": 0, "color": 0, "icon": "star"}]));
    c.sort_friend(STEVE, MetaPatch { folders: Some(vec![7]), ..MetaPatch::default() }, None).await.unwrap();
    {
        let sent = asked.lock().unwrap();
        assert_eq!((&sent[0]["op"], &sent[1]["op"]), (&json!("friend.folder.save"), &json!("friend.meta")));
        assert_eq!(sent[1]["folders"], json!([7]));
    }
    assert!(kept.change(ALEX, vec![Change::Folder { id: 7, name: String::new() }]).unwrap().folders.is_empty());
    c.close();
}

#[test]
fn reports_punishments_and_limits_are_read_tolerantly() {
    let read = |o: Value| Report::read(&o).map(|r| serde_json::to_value(r).unwrap());
    let r = json!({"id": 3, "reporter": null, "target": STEVE, "targetName": "Steve", "reason": "of_a_newer_server",
        "text": "§cx\u{202e}\n\n\ny", "created": 5});
    let steve = json!({"uuid": STEVE, "name": "Steve"});
    let shown = json!({"id": 3, "reporter": null, "target": steve, "reason": "other", "text": "x\n\ny", "messages": [], "created": 5});
    assert_eq!(read(r), Some(shown));
    let (alex, wrong) = (json!({"uuid": ALEX, "name": "Alex"}), json!({"uuid": STEVE, "name": "<b>"}));
    let profile = read(json!({"id": 3, "reporter": alex, "target": wrong, "reason": "spam"})).unwrap();
    assert_eq!((&profile["reporter"]["name"], &profile["target"]["name"]), (&json!("Alex"), &json!("")));
    let said = json!([{"mine": true, "at": 7, "text": "§chi\u{202e}"}, {"text": 5}, "x"]);
    let said = read(json!({"id": 3, "target": STEVE, "messages": said})).unwrap();
    assert_eq!(said["messages"][0], json!({"mine": true, "at": 7, "text": "hi", "edited": false, "files": [], "link": ""}), "what a player wrote is cleaned here too");
    assert!(read(json!({"id": 3, "target": "x"})).is_none() && read(json!({"target": STEVE})).is_none());
    let e = json!({"id": 1, "kind": "mute", "reason": "x", "by": ALEX, "issued": 2, "expires": 3, "lifted": null, "liftedBy": null});
    let e = serde_json::to_value(Entry::read(&e).unwrap()).unwrap();
    assert_eq!((&e["by"]["uuid"], &e["lifted"], &e["liftedBy"]), (&json!(ALEX), &json!(0), &json!(null)));
    assert!(Entry::read(&json!({"id": 1, "kind": "newer"})).is_none());
    assert!(Limit::read(&json!({"key": "friends.max", "value": 1, "default": 2, "min": 1, "max": 9})).is_some());
    assert!(Limit::read(&json!({"key": "<b>", "value": 1})).is_none());
}

/// The server's list is the measure: a new code there needs its texts here.
#[test]
fn every_code_of_the_server_has_a_text() {
    let read = |file: &str| -> BTreeMap<String, String> {
        let path = Path::new(env!("CARGO_MANIFEST_DIR")).join(file);
        let raw = std::fs::read_to_string(&path).unwrap_or_else(|e| panic!("{}: {e}", path.display()));
        serde_json::from_str(&raw).unwrap()
    };
    // {0:time}, {0:duration}: the server writes them out itself, the launcher in te()
    let placeholder = regex::Regex::new(r"\{(\d+)(?::time|:duration)?\}").unwrap();
    let placeholders = |s: &str| -> BTreeSet<String> { placeholder.captures_iter(s).map(|c| c[1].to_string()).collect() };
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

/// A client that cannot keep keys says nothing about them, whatever the server offers.
#[tokio::test]
async fn keys_are_only_offered_where_they_can_be_kept() {
    let url = server(|mut ws, _| async move {
        let hello = read(&mut ws).await;
        assert!(hello["caps"].as_array().unwrap().iter().all(|c| c != "e2ee.keys" && c != "e2ee.chat"), "{hello}");
        write(&mut ws, json!({"op": "challenge", "serverId": SERVER_ID})).await;
        assert_eq!(read(&mut ws).await["op"], "login");
        write(&mut ws, json!({"op": "welcome", "self": {"uuid": ALEX, "name": "Alex"}, "caps": ["account", "e2ee.keys", "e2ee.chat"],
            "e2ee": {"challenge": "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=", "session": "s1", "identity": null}})).await;
        while ws.next().await.is_some_and(|m| m.is_ok()) {}
    })
    .await;
    let (c, _) = client(&url, "Alex", ALEX, proven());
    until("online", || state(&c)["status"] == "online").await;
    let s = state(&c);
    assert_eq!((&s["caps"], &s["devices"]["available"], &s["devices"]["standing"]), (&json!(["account"]), &json!(false), &json!("unknown")));
    c.close();
}

/// The whole way of the first PC: set up, sign in as a device, upload packages when the server asks for some.
#[cfg(feature = "cipher")]
#[tokio::test]
async fn a_first_pc_sets_up_its_keys() {
    if !crate::secret::ENCRYPTS {
        return;
    }
    const CHALLENGE: &str = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=";
    let packages = Arc::new(Mutex::new(0));
    let seen = packages.clone();
    let url = server(move |mut ws, _| {
        let seen = seen.clone();
        async move {
            let hello = read(&mut ws).await;
            assert!(hello["caps"].as_array().unwrap().iter().any(|c| c == "e2ee.keys"), "{hello}");
            write(&mut ws, json!({"op": "challenge", "serverId": SERVER_ID})).await;
            assert_eq!(read(&mut ws).await["op"], "login");
            write(&mut ws, json!({"op": "welcome", "self": {"uuid": ALEX, "name": "Alex"}, "caps": ["e2ee.keys"],
                "e2ee": {"challenge": CHALLENGE, "session": "s1", "identity": null, "pending": null, "reset": null, "recovery": false}})).await;
            while let Some(Ok(m)) = ws.next().await {
                let Message::Text(t) = m else { continue };
                let m: Value = serde_json::from_str(t.as_str()).unwrap();
                match m["op"].as_str().unwrap() {
                    "identity.create" => assert_eq!((m["name"].as_str(), m["devices"].as_array().unwrap().len()), (Some("PC 1"), 2)),
                    "device.hello" => assert_eq!(m["device"].as_str().unwrap().len(), 32),
                    "keys.publish" => *seen.lock().unwrap() += m["packages"].as_array().unwrap().len(),
                    _ => continue,
                }
                write(&mut ws, json!({"op": "ok", "rid": m["rid"]})).await;
                if m["op"] == "device.hello" {
                    write(&mut ws, json!({"op": "keys.low", "count": 0})).await;
                }
            }
        }
    })
    .await;
    let dir = tempfile::tempdir().unwrap();
    let place = super::devices::Place::new(dir.path(), ALEX, Arc::new(|| false));
    let c = Client::new(&url, Profile::new(ALEX.into(), "Alex".into()), proven(), Box::new(|_, _| {}), place);
    tokio::spawn(c.clone().run());
    until("known", || state(&c)["devices"]["standing"] == "none").await;
    assert!(super::devices::set_up(&c, "  ", false).await.is_err(), "a name is needed");
    super::devices::set_up(&c, " PC 1 ", false).await.map_err(|e| e.error.key).unwrap();
    let d = state(&c)["devices"].clone();
    assert_eq!((&d["standing"], &d["manages"], &d["signedIn"], &d["pcs"]), (&json!("active"), &json!(true), &json!(true), &json!(1)));
    until("packages", || *packages.lock().unwrap() == 50).await;
    c.close();
}

/// A blocked PC that still has the identity: it proves that while signing in, and refusing a new identity gets through although
/// the server is busy.
#[cfg(feature = "cipher")]
#[tokio::test]
async fn the_identity_proves_itself_and_refuses_another() {
    use crate::e2ee::{files::Folder, pc};
    use base64::{engine::general_purpose::STANDARD as B64, Engine};
    if !crate::secret::ENCRYPTS {
        return;
    }
    const CHALLENGE: [u8; 32] = [1; 32];
    let dir = tempfile::tempdir().unwrap();
    let folder = Folder::of(dir.path(), ALEX).unwrap();
    let list = pc::prepare_identity(&folder, None, "PC 1", &CHALLENGE, false).unwrap().0;
    let data = lumora_e2ee::IdentityData { list: list.list.clone(), sig: list.sig.clone(), blocked: Vec::new() };
    assert_eq!(pc::look(&folder, Some(&data), false).unwrap().standing, pc::Standing::Active);
    let sig = B64.encode(pc::login(&folder, &CHALLENGE).unwrap().unwrap());
    let blocked: Vec<String> = pc::present(&folder).unwrap().1.devices.iter().map(|d| hex::encode(d.id)).collect();
    let refused = Arc::new(Mutex::new(0));
    let seen = refused.clone();
    let url = server(move |mut ws, _| {
        let (seen, sig) = (seen.clone(), sig.clone());
        let identity = json!({"list": B64.encode(&data.list), "sig": B64.encode(&data.sig), "blocked": blocked});
        async move {
            read(&mut ws).await;
            write(&mut ws, json!({"op": "challenge", "serverId": SERVER_ID, "e2ee": B64.encode(CHALLENGE)})).await;
            let login = read(&mut ws).await;
            assert_eq!((login["op"].as_str(), login["e2eeSig"].as_str()), (Some("login"), Some(sig.as_str())));
            write(&mut ws, json!({"op": "welcome", "self": {"uuid": ALEX, "name": "Alex"}, "caps": ["e2ee.keys"],
                "e2ee": {"challenge": B64.encode(CHALLENGE), "session": "s1", "identity": identity, "pending": null,
                    "reset": {"due": 5, "identity": B64.encode([2u8; 32])}, "recovery": false}})).await;
            while let Some(Ok(m)) = ws.next().await {
                let Message::Text(t) = m else { continue };
                let m: Value = serde_json::from_str(t.as_str()).unwrap();
                if m["op"] == "identity.reset.cancel" {
                    assert!(m["sig"].is_string(), "it is no device any more");
                    let n = {
                        let mut n = seen.lock().unwrap();
                        *n += 1;
                        *n
                    };
                    let busy = json!({"op": "error", "rid": m["rid"], "code": "rate.changes", "message": "x", "retryAfter": 1});
                    write(&mut ws, if n < 3 { busy } else { json!({"op": "ok", "rid": m["rid"]}) }).await;
                }
            }
        }
    })
    .await;
    let place = super::devices::Place::new(dir.path(), ALEX, Arc::new(|| false));
    let c = Client::new(&url, Profile::new(ALEX.into(), "Alex".into()), proven(), Box::new(|_, _| {}), place);
    tokio::spawn(c.clone().run());
    until("blocked", || state(&c)["devices"]["standing"] == "blocked").await;
    let d = state(&c)["devices"].clone();
    assert_eq!((&d["manages"], &d["reset"], &d["resetHere"]), (&json!(true), &json!(5), &json!(false)));
    super::devices::refuse_identity(&c).await.map_err(|e| e.error.key).unwrap();
    assert!(*refused.lock().unwrap() == 3 && state(&c)["devices"]["reset"].is_null());
    c.close();
}

/// A server that shows `data`, does not find a PC to remove, and calls every PC "Fremd". Returns what it was asked too.
#[cfg(feature = "cipher")]
async fn keys_server(data: lumora_e2ee::IdentityData) -> (String, Arc<Mutex<Vec<Value>>>) {
    use base64::{engine::general_purpose::STANDARD as B64, Engine};
    let asked = Arc::new(Mutex::new(Vec::new()));
    let log = asked.clone();
    let url = server(move |mut ws, _| {
        let log = log.clone();
        let list = lumora_e2ee::DeviceList::parse(&data.list).unwrap();
        let pcs: Vec<Value> = list.devices.iter().map(|d| json!({"pc": hex::encode(d.pc), "name": "Fremd", "devices": []})).collect();
        let identity = json!({"list": B64.encode(&data.list), "sig": B64.encode(&data.sig), "blocked": []});
        async move {
            read(&mut ws).await;
            write(&mut ws, json!({"op": "challenge", "serverId": SERVER_ID})).await;
            read(&mut ws).await;
            write(&mut ws, json!({"op": "welcome", "self": {"uuid": ALEX, "name": "Alex"}, "caps": ["e2ee.keys"],
                "e2ee": {"challenge": B64.encode([1u8; 32]), "session": "s1", "identity": identity, "pending": null, "reset": null, "recovery": false}})).await;
            while let Some(Ok(m)) = ws.next().await {
                let Message::Text(t) = m else { continue };
                let m: Value = serde_json::from_str(t.as_str()).unwrap();
                log.lock().unwrap().push(m.clone());
                let answer = match m["op"].as_str().unwrap() {
                    "identity.get" => json!({"op": "ok", "rid": m["rid"], "identity": identity}),
                    "device.all" => json!({"op": "ok", "rid": m["rid"], "pcs": pcs}),
                    "device.revoke" => json!({"op": "error", "rid": m["rid"], "code": "device.missing", "message": "x"}),
                    _ if m["rid"].is_null() => continue,
                    _ => json!({"op": "ok", "rid": m["rid"]}),
                };
                write(&mut ws, answer).await;
            }
        }
    })
    .await;
    (url, asked)
}

#[cfg(feature = "cipher")]
fn keys_client(url: &str, dir: &Path) -> Arc<Client> {
    let place = super::devices::Place::new(dir, ALEX, Arc::new(|| false));
    let c = Client::new(url, Profile::new(ALEX.into(), "Alex".into()), proven(), Box::new(|_, _| {}), place);
    tokio::spawn(c.clone().run());
    c
}

/// What the server shows for the lists made in these tests.
#[cfg(feature = "cipher")]
fn shows(s: &crate::e2ee::pc::Signed) -> lumora_e2ee::IdentityData {
    lumora_e2ee::IdentityData { list: s.list.clone(), sig: s.sig.clone(), blocked: Vec::new() }
}

/// A server with an identity of its own let this PC in, and it is the only one in that list.
#[cfg(feature = "cipher")]
#[tokio::test]
async fn no_to_the_code_works_on_the_last_pc_and_keeps_the_identity() {
    use crate::e2ee::{files::Folder, pc};
    use lumora_e2ee::{DeviceKind, DeviceList, PendingPc};
    if !crate::secret::ENCRYPTS {
        return;
    }
    const CHALLENGE: [u8; 32] = [1; 32];
    let (dir, wrong) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
    let (own, other) = (Folder::of(dir.path(), ALEX).unwrap(), Folder::of(wrong.path(), ALEX).unwrap());
    let active = |f: &Folder, data: &lumora_e2ee::IdentityData| {
        assert_eq!(pc::look(f, Some(data), false).unwrap().standing, pc::Standing::Active);
    };
    let right = shows(&pc::prepare_identity(&own, None, "PC 1", &CHALLENGE, false).unwrap().0);
    active(&own, &right);
    let seed = own.identity().unwrap().unwrap();
    let old = DeviceList::parse(&right.list).unwrap();
    let data = shows(&pc::prepare_identity(&other, Some(&old), "X", &CHALLENGE, false).unwrap().0);
    active(&other, &data);
    let j = pc::prepare_join(&own, &data, "PC 1", &CHALLENGE).unwrap();
    let key = |kind| j.proofs.iter().find(|p| p.kind == kind).unwrap().key;
    let mut asks = PendingPc::new(&j.pc, &key(DeviceKind::Launcher), &key(DeviceKind::Game), j.request.nonce());
    let both = shows(&pc::approve(&other, &mut asks, &j.request.code(), &[]).unwrap().unwrap());
    active(&other, &both);
    let gone = pc::present(&other).unwrap().0;
    let alone = shows(&pc::shorter_list(&other, &gone).unwrap());

    let (url, asked) = keys_server(alone).await;
    let c = keys_client(&url, dir.path());
    until("the question", || state(&c)["devices"]["joined"] == true).await;
    super::devices::not_joined(&c).await.map_err(|e| e.error.key).unwrap();
    let d = state(&c)["devices"].clone();
    assert_eq!((&d["standing"], &d["joined"], &d["pcs"]), (&json!("removed"), &json!(false), &json!(1)));
    assert!(own.identity().unwrap().unwrap() == seed);
    let told = asked.lock().unwrap().iter().any(|m| m["op"] == "device.revoke" && m["pc"] == hex::encode(j.pc));
    assert!(told, "the server hears of it, and its refusal changes nothing");
    assert!(super::devices::not_joined(&c).await.is_err(), "only while that is the question");
    c.close();
}

#[cfg(feature = "cipher")]
#[tokio::test]
async fn a_new_pc_is_named_until_the_player_knows_it() {
    use crate::e2ee::{files::Folder, pc};
    if !crate::secret::ENCRYPTS {
        return;
    }
    const CHALLENGE: [u8; 32] = [1; 32];
    let (dir, theirs) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
    let (own, thief) = (Folder::of(dir.path(), ALEX).unwrap(), Folder::of(theirs.path(), ALEX).unwrap());
    let data = shows(&pc::prepare_identity(&own, None, "PC 1", &CHALLENGE, false).unwrap().0);
    assert_eq!(pc::look(&own, Some(&data), false).unwrap().standing, pc::Standing::Active);
    let key = lumora_e2ee::RecoveryKey::create().unwrap();
    let (backup, _) = pc::seal(&own, &key, &CHALLENGE).unwrap();
    let j = pc::prepare_join(&thief, &data, "PC 2", &CHALLENGE).unwrap();
    pc::restore(&thief, &key, &backup, &data).unwrap();
    let both = shows(&pc::admit_itself(&thief, &data).unwrap().unwrap());

    let (url, _) = keys_server(both).await;
    let c = keys_client(&url, dir.path());
    until("the name", || state(&c)["devices"]["strangers"][0]["name"] == "Fremd").await;
    let all = state(&c)["devices"]["strangers"].clone();
    assert_eq!((all.as_array().unwrap().len(), &all[0]["pc"]), (1, &json!(hex::encode(j.pc))));
    let devices: Vec<String> = serde_json::from_value(all[0]["devices"].clone()).unwrap();
    assert_eq!(devices.len(), 2);
    super::devices::recognize(&c, devices).await.map_err(|e| e.error.key).unwrap();
    assert_eq!(state(&c)["devices"]["strangers"], json!([]));
    c.close();
}

#[cfg(feature = "cipher")]
#[tokio::test]
async fn an_old_identity_only_goes_with_the_recovery_key_when_the_page_said_so() {
    use crate::e2ee::{files::Folder, pc};
    use zeroize::Zeroizing;
    if !crate::secret::ENCRYPTS {
        return;
    }
    let dir = tempfile::tempdir().unwrap();
    let own = Folder::of(dir.path(), ALEX).unwrap();
    let make = |replace| shows(&pc::prepare_identity(&own, None, "PC 1", &[1; 32], replace).unwrap().0);
    // the server hid the first one, and the player set up another
    assert_eq!(pc::look(&own, Some(&make(false)), false).unwrap().standing, pc::Standing::Active);
    let data = make(true);
    assert_eq!(pc::look(&own, Some(&data), false).unwrap().standing, pc::Standing::Active);
    assert!(own.has_old());

    let (url, _) = keys_server(data).await;
    let c = keys_client(&url, dir.path());
    until("active", || state(&c)["devices"]["signedIn"] == true).await;
    for old in [false, true] {
        let new = super::devices::new_recovery(&c).map_err(|e| e.error.key).unwrap();
        let new = serde_json::to_value(new).unwrap();
        let group = |n: &Value| Zeroizing::new(new["groups"][n.as_u64().unwrap() as usize].as_str().unwrap().to_string());
        let typed = new["asked"].as_array().unwrap().iter().map(group).collect();
        super::devices::confirm_recovery(&c, typed, old).await.map_err(|e| e.error.key).unwrap();
        assert_eq!((own.has_old(), &state(&c)["devices"]["old"]), (!old, &json!(!old)));
    }
    c.close();
}

/// The whole way of a message to a friend who is not there: nothing that leaves this PC or is written to its disk says what is
/// in it, and it is still there after somebody else needed the files.
#[cfg(feature = "cipher")]
#[tokio::test]
async fn a_message_leaves_this_pc_only_encrypted() {
    use super::chats::Write;
    use crate::e2ee::{files, files::Folder, pc};
    use base64::{engine::general_purpose::STANDARD as B64, Engine};
    if !crate::secret::ENCRYPTS {
        return;
    }
    const TEXT: &str = "Treffen am alten Leuchtturm";
    const CHALLENGE: [u8; 32] = [1; 32];
    let (dir, theirs) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
    let (own, friend) = (Folder::of(dir.path(), ALEX).unwrap(), Folder::of(theirs.path(), STEVE).unwrap());
    let set_up = |folder: &Folder| {
        let data = shows(&pc::prepare_identity(folder, None, "PC 1", &CHALLENGE, false).unwrap().0);
        assert_eq!(pc::look(folder, Some(&data), false).unwrap().standing, pc::Standing::Active);
        json!({"list": B64.encode(&data.list), "sig": B64.encode(&data.sig), "blocked": []})
    };
    let (mine, his) = (set_up(&own), set_up(&friend));
    let device = hex::encode(pc::hello(&friend, &CHALLENGE).unwrap().0);
    let package = B64.encode(&pc::packages(&friend, 1).unwrap().0[0]);

    let asked = Arc::new(Mutex::new(Vec::new()));
    let log = asked.clone();
    let start = std::time::Instant::now();
    let steps = Arc::new(Mutex::new(Vec::new()));
    let noted = steps.clone();
    let note = move |what: &str| noted.lock().unwrap().push(format!("{} ms {what}", start.elapsed().as_millis()));
    let on_server = note.clone();
    let url = server(move |mut ws, _| {
        let note = on_server.clone();
        let (log, mine, his, device, package) = (log.clone(), mine.clone(), his.clone(), device.clone(), package.clone());
        async move {
            read(&mut ws).await;
            write(&mut ws, json!({"op": "challenge", "serverId": SERVER_ID})).await;
            read(&mut ws).await;
            write(&mut ws, json!({"op": "welcome", "self": {"uuid": ALEX, "name": "Alex"}, "caps": ["e2ee.keys", "e2ee.chat"],
                "e2ee": {"challenge": B64.encode(CHALLENGE), "session": "s1", "identity": mine, "pending": null, "reset": null, "recovery": false}})).await;
            let (mut n, mut group, mut members) = (0, Value::Null, json!([]));
            while let Some(Ok(m)) = ws.next().await {
                let Message::Text(t) = m else { continue };
                let m: Value = serde_json::from_str(t.as_str()).unwrap();
                log.lock().unwrap().push(m.clone());
                let op = m["op"].as_str().unwrap().to_string();
                note(&op);
                let mut answer = match op.as_str() {
                    "identity.get" => json!({"identity": if m["uuid"] == STEVE { &his } else { &mine }}),
                    "mls.sync" => json!({"entries": [], "more": false}),
                    "mls.state" => {
                        let missing = if group.is_null() { json!([device]) } else { json!([]) };
                        json!({"group": group, "epoch": u8::from(!group.is_null()), "members": members, "missing": missing})
                    }
                    "keys.claim" => json!({"packages": [{"device": device, "data": package, "lastResort": false}]}),
                    "mls.create" | "mls.send" => {
                        n += 1;
                        let kind = if op == "mls.send" { "message" } else { "welcome" };
                        if kind == "welcome" {
                            (group, members) = (m["group"].clone(), m["members"].clone());
                        }
                        // the own entry comes before the answer
                        let mut entry = json!({"op": "mls.entry", "n": n, "uuid": STEVE, "group": group, "epoch": 1, "kind": kind,
                            "id": m["id"], "at": 5000 + n});
                        if let Some(value) = m["proof"].as_str() {
                            entry["proof"] = B64.encode([B64.decode(value).unwrap(), vec![9; 32]].concat()).into();
                        }
                        write(&mut ws, entry).await;
                        json!({"n": n})
                    }
                    _ if m["rid"].is_null() => continue,
                    _ => json!({}),
                };
                (answer["op"], answer["rid"]) = ("ok".into(), m["rid"].clone());
                write(&mut ws, answer).await;
            }
        }
    })
    .await;
    let c = keys_client(&url, dir.path());
    until("signed in", || state(&c)["devices"]["signedIn"] == true).await;
    let say = Write::Say { text: TEXT.into(), quote: None, mentions: vec![], link: None };
    note("signed in");
    c.chats.write(STEVE, say).await.map_err(|e| e.error.key).unwrap();
    note("written");
    // it has to pass every step of a new chat, and other tests need the files too
    let sent = tokio::time::timeout(Duration::from_secs(30), async {
        while state(&c)["chats"][0]["last"]["state"] != "sent" {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
    });
    assert!(sent.await.is_ok(), "not sent: {:?} {:#?}", state(&c)["chats"], steps.lock().unwrap());

    drop(files::lock()); // somebody else needed the files
    let history = serde_json::to_value(c.chats.history(STEVE, 50).await.map_err(|e| e.error.key).unwrap()).unwrap();
    assert_eq!((&history["messages"][0]["text"], &history["complete"]), (&json!(TEXT), &json!(true)));
    let found = c.chats.search(STEVE, "leuchtturm", 0).await.map_err(|e| e.error.key).unwrap();
    assert_eq!(found[0]["text"], TEXT);

    // the files cannot be used for a moment: what came in the meantime is not forgotten
    let syncs = || asked.lock().unwrap().iter().filter(|m: &&Value| m["op"] == "mls.sync").count();
    let (before, file, away) = (syncs(), own.file(files::LAUNCHER_DB), own.file("away"));
    {
        let _lock = files::lock();
        std::fs::rename(&file, &away).unwrap();
    }
    c.chats.pushed(json!({"op": "mls.changed", "uuid": STEVE}));
    assert!(c.chats.search(STEVE, "leuchtturm", 0).await.is_err());
    std::fs::rename(&away, &file).unwrap();
    let back = tokio::time::timeout(Duration::from_secs(60), async {
        while syncs() == before {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
    });
    assert!(back.await.is_ok(), "does not start again: {:#?}", steps.lock().unwrap());
    c.close();

    let sent = asked.lock().unwrap().clone();
    let messages: Vec<&Value> = sent.iter().filter(|m| m["op"] == "mls.send").collect();
    assert_eq!(messages.len(), 1);
    let data = B64.decode(messages[0]["data"].as_str().unwrap()).unwrap();
    let holds = |bytes: &[u8]| bytes.windows(TEXT.len()).any(|part| part == TEXT.as_bytes());
    assert!(!holds(&data) && sent.iter().all(|m| !holds(m.to_string().as_bytes()) && !m.to_string().contains(&B64.encode(TEXT)[..30])));
    drop(files::lock());
    let files: Vec<_> = std::fs::read_dir(own.dir()).unwrap().map(|f| f.unwrap().path()).filter(|f| f.is_file()).collect();
    assert!(files.len() > 2 && files.iter().all(|f| !holds(&std::fs::read(f).unwrap())), "{files:?}");
}

/// Whoever withdraws a new identity must not get it later, just because the server shows it.
#[cfg(feature = "cipher")]
#[tokio::test]
async fn a_withdrawn_identity_leaves_nothing_that_waits() {
    use crate::e2ee::{files::Folder, pc};
    use base64::{engine::general_purpose::STANDARD as B64, Engine};
    if !crate::secret::ENCRYPTS {
        return;
    }
    const CHALLENGE: [u8; 32] = [1; 32];
    let dir = tempfile::tempdir().unwrap();
    let folder = Folder::of(dir.path(), ALEX).unwrap();
    let list = pc::prepare_identity(&folder, None, "PC 1", &CHALLENGE, false).unwrap().0;
    let data = lumora_e2ee::IdentityData { list: list.list.clone(), sig: list.sig.clone(), blocked: Vec::new() };
    assert_eq!(pc::look(&folder, Some(&data), false).unwrap().standing, pc::Standing::Active);
    let url = server(move |mut ws, _| {
        let identity = json!({"list": B64.encode(&data.list), "sig": B64.encode(&data.sig), "blocked": []});
        async move {
            read(&mut ws).await;
            write(&mut ws, json!({"op": "challenge", "serverId": SERVER_ID})).await;
            assert!(read(&mut ws).await["e2eeSig"].is_null(), "an older server asks for no proof");
            write(&mut ws, json!({"op": "welcome", "self": {"uuid": ALEX, "name": "Alex"}, "caps": ["e2ee.keys"],
                "e2ee": {"challenge": B64.encode(CHALLENGE), "session": "s1", "identity": identity, "pending": null, "reset": null, "recovery": false}})).await;
            while let Some(Ok(m)) = ws.next().await {
                let Message::Text(t) = m else { continue };
                let m: Value = serde_json::from_str(t.as_str()).unwrap();
                let answer = match m["op"].as_str().unwrap() {
                    "identity.reset" => json!({"op": "ok", "rid": m["rid"], "due": 4_000_000_000_000_i64}),
                    "identity.get" => json!({"op": "ok", "rid": m["rid"], "identity": identity}),
                    "device.hello" | "keys.publish" | "identity.reset.cancel" => json!({"op": "ok", "rid": m["rid"]}),
                    _ => continue,
                };
                write(&mut ws, answer).await;
            }
        }
    })
    .await;
    let place = super::devices::Place::new(dir.path(), ALEX, Arc::new(|| false));
    let c = Client::new(&url, Profile::new(ALEX.into(), "Alex".into()), proven(), Box::new(|_, _| {}), place);
    tokio::spawn(c.clone().run());
    until("signed in", || state(&c)["devices"]["signedIn"] == true).await;
    assert!(super::devices::new_identity(&c, "PC 1").await.map_err(|e| e.error.key).unwrap().is_some());
    assert_eq!(state(&c)["devices"]["resetHere"], true);
    assert!(folder.plan().unwrap().is_some());
    super::devices::refuse_identity(&c).await.map_err(|e| e.error.key).unwrap();
    assert!(folder.plan().unwrap().is_none() && folder.has_old());
    let d = state(&c)["devices"].clone();
    assert_eq!((&d["standing"], &d["reset"], &d["old"]), (&json!("active"), &Value::Null, &json!(true)));
    c.close();
}

/// The page shows the limits with a name; the list of them is only in the server's code.
#[test]
fn every_limit_of_the_server_has_a_name() {
    let read = |file: &str| {
        let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("../..").join(file);
        std::fs::read_to_string(&path).unwrap_or_else(|e| panic!("{}: {e}", path.display()))
    };
    let java = read("lumora-social-server/src/main/java/dev/lumora/social/server/LimitService.java");
    let constant = regex::Regex::new(r#"(?m)^\s+[A-Z][A-Z_]*\("([^"]+)","#).unwrap();
    let keys: BTreeSet<&str> = constant.captures_iter(&java).map(|c| c.get(1).unwrap().as_str()).collect();
    assert!(keys.len() >= 39 && keys.contains("friends.max") && keys.contains("rate.emotes"), "not all found: {keys:?}");
    for lang in ["de_de", "en_us"] {
        let own: BTreeMap<String, String> = serde_json::from_str(&read(&format!("launcher-tauri/resources/lang/{lang}.json"))).unwrap();
        let name = |key: &str| own.get(&format!("social.limit.{key}")).is_some_and(|t| !t.trim().is_empty());
        let missing: Vec<&&str> = keys.iter().filter(|k| !name(k)).collect();
        assert!(missing.is_empty(), "{lang}: {missing:?}");
        let gone: Vec<&str> = own.keys().filter_map(|k| k.strip_prefix("social.limit.")).filter(|k| !keys.contains(k)).collect();
        assert!(gone.is_empty(), "{lang}: names of limits that do not exist: {gone:?}");
    }
}

#[test]
fn actions_are_cleaned_before_sending() {
    let e = Action::AddFriend { name: "no name".into() }.request().unwrap_err();
    assert_eq!(e.key, "social.error.invalid_name");
    assert_eq!(super::shortened(&"ä".repeat(200)).chars().count(), 119);
    let sent = |a: Value| serde_json::from_value::<Action>(a).unwrap().request();
    assert_eq!(sent(json!({"do": "acceptInvite", "id": CARL})).unwrap(), json!({"op": "group.accept", "id": CARL}));
    assert!(sent(json!({"do": "privacyLevel", "key": "messages", "level": "everyone"})).is_err(), "that level has no effect");
    let privacy = json!({"op": "privacy.set", "key": "messages", "level": "nobody"});
    assert_eq!(sent(json!({"do": "privacyLevel", "key": "messages", "level": "nobody"})).unwrap(), privacy);
    let rule = json!({"op": "privacy.exception", "uuid": STEVE, "key": "online", "allow": null});
    assert_eq!(sent(json!({"do": "privacyException", "uuid": STEVE, "key": "online", "allow": null})).unwrap(), rule);
    let status = sent(json!({"do": "statusText", "text": format!("a\n{}", "b".repeat(99)), "emoji": "A", "until": -1})).unwrap();
    assert_eq!((status["text"].as_str().map(str::len), &status["emoji"], &status["until"]), (Some(80), &json!(""), &json!(0)));
    assert_eq!(sent(json!({"do": "report", "uuid": STEVE, "reason": "x", "text": ""})).unwrap_err().key, "social.report.reason_required");
    assert_eq!(sent(json!({"do": "report", "uuid": STEVE, "reason": "spam", "text": "a\nb"})).unwrap()["text"], "a\nb");
    let said = |n: usize| json!({"do": "report", "uuid": STEVE, "reason": "spam", "text": "", "chat": CARL, "messages": vec!["ab"; n]});
    let report = sent(said(2)).unwrap();
    assert!(report["chat"] == CARL && report.get("messages").is_none(), "what proves them comes from the database");
    assert!(sent(said(0)).unwrap().get("chat").is_none() && sent(said(21)).is_err());
    let away = sent(json!({"do": "archive", "conv": "g:1", "on": true})).unwrap();
    assert_eq!(away, json!({"op": "conv.archive", "conv": "g:1", "on": true}));
}

#[test]
fn a_profile_holds_only_names_and_addresses() {
    let sent = |links: Value, servers: Value| {
        let a = json!({"do": "profile", "about": " a\n\n\n\nb ", "color": 5, "banner": "x", "links": links, "servers": servers, "interests": ["pvp"]});
        serde_json::from_value::<Action>(a).unwrap().request()
    };
    let link = |service: &str, name: &str| json!({"service": service, "name": name});
    let ok = sent(json!([link("youtube", " @Alex_1"), link("discord", "Alex.1"), link("x", "")]), json!(["MC.Example.net:25565", "", "mc.example.net:25565"])).unwrap();
    let links = json!([link("youtube", "Alex_1"), link("discord", "alex.1")]);
    assert_eq!(ok, json!({"op": "profile.set", "about": "a\n\nb", "color": 0, "banner": "plain", "links": links, "servers": ["mc.example.net:25565"], "interests": ["pvp"]}));
    for wrong in ["https://evil.example", "a/../b", "a b", "a?x=1", "a\nb"] {
        assert_eq!(sent(json!([link("github", wrong)]), json!([])).unwrap_err().key, "social.server.profile.link_invalid", "{wrong}");
    }
    assert_eq!(sent(json!([]), json!(["no server"])).unwrap_err().key, "social.server.profile.server_invalid");
    assert_eq!(super::rules::link("github", "@alex").unwrap().2.as_deref(), Some("https://github.com/alex"));
    assert_eq!(super::rules::link("discord", "alex").unwrap().2, None);
}

#[test]
fn sharing_and_following_name_only_what_changes() {
    let sent = |a: Value| serde_json::from_value::<Action>(a).unwrap().request().unwrap();
    assert_eq!(sent(json!({"do": "share", "levels": true})), json!({"op": "discover.set", "levels": true}));
    assert_eq!(sent(json!({"do": "share", "feed": []})), json!({"op": "discover.set", "feed": []}));
    assert_eq!(sent(json!({"do": "share", "feed": ["rank", "x", "server"]})), json!({"op": "discover.set", "feed": ["rank", "server"]}));
    assert_eq!(sent(json!({"do": "follow", "uuid": STEVE, "on": true})), json!({"op": "follow.add", "uuid": STEVE}));
    assert_eq!(sent(json!({"do": "follow", "uuid": STEVE, "on": false})), json!({"op": "follow.remove", "uuid": STEVE}));
    assert_eq!(sent(json!({"do": "dropFollower", "uuid": STEVE})), json!({"op": "follow.drop", "uuid": STEVE}));
    assert_eq!(sent(json!({"do": "hideSuggestion", "uuid": STEVE})), json!({"op": "discover.hide", "uuid": STEVE}));
    assert_eq!(sent(json!({"do": "showSuggestions"})), json!({"op": "discover.unhide"}));
    assert_eq!(sent(json!({"do": "deleteActivity", "at": 7})), json!({"op": "feed.delete", "at": 7}));
    let liked = |l: Value| {
        let a = json!({"do": "profile", "about": "", "color": 0, "banner": "", "links": [], "servers": [], "interests": l});
        serde_json::from_value::<Action>(a).unwrap().request()
    };
    let wrong = liked(json!(["pvp", "x"])).unwrap_err();
    assert_eq!((wrong.key.as_str(), wrong.args), ("social.server.profile.interests_invalid", vec!["5".to_string()]));
    assert!(liked(json!(["pvp", "building", "events", "economy", "parkour", "modded"])).is_err());
}

#[tokio::test]
async fn discovering_shows_only_what_makes_sense() {
    let (told, mut seen) = tokio::sync::mpsc::unbounded_channel::<Value>();
    let url = server(move |mut ws, _| {
        let told = told.clone();
        async move {
            let steve = json!({"uuid": STEVE, "name": "Steve"});
            sign_in(&mut ws, json!({"op": "welcome", "caps": ["profile", "notify", "discover"]})).await;
            write(&mut ws, json!({"op": "discover", "feed": ["rank", "later"], "levels": true, "following": [steve], "followers": [], "hidden": 2})).await;
            loop {
                let asked = read(&mut ws).await;
                let deed = |kind: &str, detail: &str| json!({"at": 5, "kind": kind, "player": steve, "detail": detail});
                let mut answer = match asked["op"].as_str().unwrap() {
                    "player.find" => json!({"player": if asked["q"] == "Steve" { steve.clone() } else { Value::Null }}),
                    "discover.list" => json!({"players": [
                        {"player": steve, "mutual": 3, "banner": "waves", "interests": ["pvp", "x", "pvp"], "servers": ["mc.example.net", "a b"]},
                        {"player": {"uuid": "x", "name": "Eve"}},
                    ]}),
                    "feed.list" => json!({"more": true, "list": [
                        deed("rank", "team"), deed("rank", "later"), deed("server", "https://evil.example"), deed("milestone", "100"), deed("later", ""), deed("cosmetic", "<b>"),
                    ]}),
                    "player.card" => json!({"card": {"name": "Steve", "friend": true, "follow": {"offered": true}, "profile": {
                        "interests": ["events"],
                        "friendship": {"level": 99, "percent": 44, "badges": ["days_30", "x", "hours_"]},
                        "shared": [{"address": "mc.example.net", "minutes": 90, "first": 1}, {"address": "../x", "minutes": 1}],
                    }}}),
                    _ => json!({}),
                };
                answer["op"] = json!("ok");
                answer["rid"] = asked["rid"].clone();
                write(&mut ws, answer).await;
                told.send(asked).unwrap();
            }
        }
    })
    .await;
    let (alex, _) = client(&url, "Alex", ALEX, proven());
    until("told", || !state(&alex)["discover"].is_null()).await;
    let d = state(&alex)["discover"].clone();
    assert_eq!((&d["feed"], &d["levels"], &d["history"], &d["hidden"]), (&json!(["rank"]), &json!(true), &json!(false), &json!(2)));
    assert_eq!(d["following"][0]["name"], "Steve");
    assert_eq!(alex.find("Steve").await.unwrap().unwrap().uuid, STEVE);
    assert!(alex.find("Nobody").await.unwrap().is_none());
    let players = serde_json::to_value(alex.suggestions().await.unwrap()).unwrap();
    assert_eq!(players.as_array().unwrap().len(), 1);
    assert_eq!((&players[0]["interests"], &players[0]["servers"], &players[0]["mutual"]), (&json!(["pvp"]), &json!(["mc.example.net"]), &json!(3)));
    let (deeds, more) = alex.activities(-1).await.unwrap();
    let shown: Vec<_> = deeds.iter().map(|d| (d.kind, d.detail.as_str())).collect();
    assert_eq!((shown, more), (vec![("rank", "team"), ("milestone", "100"), ("cosmetic", "")], true));
    for _ in 0..3 {
        seen.recv().await.unwrap();
    }
    assert_eq!(seen.recv().await.unwrap()["before"], 0);
    let card = serde_json::to_value(alex.card(STEVE).await.unwrap()).unwrap();
    assert_eq!(card["follow"], json!({"following": false, "follower": false, "offered": true}));
    assert_eq!(card["profile"]["friendship"], json!({"level": 10, "percent": 44, "badges": ["days_30"]}));
    assert_eq!(card["profile"]["shared"], json!([{"address": "mc.example.net", "minutes": 90, "first": 1}]));
}

/// The profile and the history as the server tells them; what friends do is only here.
#[tokio::test]
async fn profile_and_history_follow_the_server() {
    let (told, mut seen) = tokio::sync::mpsc::unbounded_channel::<Value>();
    let url = server(move |mut ws, _| {
        let told = told.clone();
        async move {
            let steve = json!({"uuid": STEVE, "name": "Steve"});
            let friend = json!({"profile": steve, "presence": {"state": "OFFLINE"}, "since": 1});
            sign_in(&mut ws, json!({"op": "welcome", "caps": ["profile", "notify"], "friends": [friend]})).await;
            let notice = |id: i64, kind: &str| json!({"id": id, "kind": kind, "player": steve, "read": false});
            write(&mut ws, json!({"op": "profile", "profile": {"about": "Hi", "banner": "waves", "links": [{"service": "x", "name": "a/b"}], "count": false}})).await;
            write(&mut ws, json!({"op": "notices", "list": [notice(5, "friend_accepted")]})).await;
            write(&mut ws, json!({"op": "presence", "uuid": STEVE, "presence": {"state": "MENU"}})).await;
            write(&mut ws, json!({"op": "notices", "list": [notice(9, "party_invite"), notice(7, "later"), notice(5, "friend_accepted")]})).await;
            loop {
                let asked = read(&mut ws).await;
                write(&mut ws, json!({"op": "ok", "rid": asked["rid"], "card": {"name": "Steve", "profile": {"total": 90, "about": "x"}}})).await;
                told.send(asked).unwrap();
            }
        }
    })
    .await;
    let (alex, log) = client(&url, "Alex", ALEX, proven());
    let alerts = || log.lock().unwrap().iter().filter_map(|e| if let Event::Alert(a) = e { Some(a.kind) } else { None }).collect::<Vec<_>>();
    until("told", || alerts().len() == 2).await;
    assert_eq!(alerts(), ["online", "party_invite"], "what was there before the login is not new");
    let s = state(&alex);
    assert_eq!(s["profile"], json!({"about": "Hi", "color": 0, "banner": "waves", "links": [], "servers": [], "interests": [], "count": false}));
    let ids = |s: &Value| s["history"].as_array().unwrap().iter().map(|e| e["id"].as_i64().unwrap()).collect::<Vec<_>>();
    assert_eq!(ids(&s), [-1, 9, 5], "newest first, the own ones with other numbers");
    alex.mark(Some(vec![-1, 9]), false).await.unwrap();
    let asked = seen.recv().await.unwrap();
    assert_eq!((asked["op"].as_str(), &asked["ids"]), (Some("notify.read"), &json!([9])), "the server learns nothing about the other one");
    alex.mark(Some(vec![-1]), true).await.unwrap();
    assert_eq!(ids(&state(&alex)), [9, 5]);
    alex.mark(None, true).await.unwrap();
    assert_eq!(seen.recv().await.unwrap()["all"], true);
    let card = serde_json::to_value(alex.card(STEVE).await.unwrap()).unwrap();
    assert_eq!((card["name"].as_str(), &card["profile"]["total"], &card["profile"]["stats"]), (Some("Steve"), &json!(90), &Value::Null));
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
    // what an old client does
    alex.call(json!({"op": "msg.send", "conv": conv, "text": "Hallo Steve", "nonce": "1"})).await.unwrap();
    until("message", || seen.lock().unwrap().iter().any(|e| matches!(e, Event::Message(m) if m.text == "Hallo Steve"))).await;
    until("unread", || state(&steve)["conversations"][&conv]["unread"] == 1).await;
    steve.focus(Some(conv.clone()));
    until("read by steve", || state(&alex)["conversations"][&conv]["othersRead"].as_i64() > Some(0)).await;
    let group = json!({"op": "group.create", "name": "Squad", "description": "Test", "icon": "flag", "color": 0x8B5CF6});
    let id = alex.call(group).await.unwrap()["id"].as_str().unwrap().to_string();
    alex.call(json!({"op": "group.add", "id": id, "uuid": STEVE})).await.unwrap();
    let role = json!({"name": "Stratege", "icon": "star", "color": 0x4F7CFF, "manage": true});
    alex.call(json!({"op": "group.role.save", "id": id, "role": role})).await.unwrap();
    until("role", || state(&steve)["groups"][0]["roles"].as_array().is_some_and(|r| r.len() == 3)).await;
    let roles = state(&steve)["groups"][0]["roles"].clone();
    assert_eq!((roles[0]["id"].as_str(), roles[1]["name"].as_str(), roles[2]["id"].as_str()), (Some("owner"), Some("Stratege"), Some("member")));
    let denied = act(&steve, Action::DeleteGroup { id: id.clone() }).await.unwrap_err();
    assert_eq!(denied.error.key, "social.server.group.owner_delete");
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

/// A file goes to the server and comes back; what is not what the message says is not taken.
#[tokio::test]
async fn files_go_there_and_back() {
    use super::files::{give, load, whole};
    use wiremock::matchers::{header, method, path};
    use wiremock::{Mock, MockServer, ResponseTemplate};

    let http = MockServer::start().await;
    let sealed = lumora_e2ee::seal_file("Liste.txt", vec![7; 200_000]).map_err(|e| e.code()).unwrap();
    let file = lumora_e2ee::FileRef { id: [0xab; 16], ..sealed.file };
    let route = format!("/api/v1/social/files/{}", "ab".repeat(16));
    let size = sealed.data.len().to_string();
    let put = Mock::given(method("PUT")).and(path(&route)).and(header("Authorization", "Bearer t1")).and(header("Content-Length", size.as_str()));
    put.respond_with(ResponseTemplate::new(204)).expect(1).mount(&http).await;
    let get = |ticket: &str| Mock::given(method("GET")).and(path(&route)).and(header("Authorization", format!("Bearer {ticket}").as_str()));
    get("t2").respond_with(ResponseTemplate::new(200).set_body_bytes(sealed.data.clone())).mount(&http).await;
    let mut wrong = sealed.data.clone();
    wrong[5] ^= 1;
    get("t3").respond_with(ResponseTemplate::new(200).set_body_bytes(wrong)).mount(&http).await;
    get("t4").respond_with(ResponseTemplate::new(200).set_body_bytes([&sealed.data[..], b"x"].concat())).mount(&http).await;
    let away = ResponseTemplate::new(307).insert_header("Location", "/other");
    get("t5").respond_with(away).mount(&http).await;

    let url = server(|mut ws, _| async move {
        sign_in(&mut ws, json!({"op": "welcome", "self": {"uuid": ALEX, "name": "Alex"}})).await;
        for n in 2.. {
            let m = read(&mut ws).await;
            assert_eq!((&m["op"], &m["id"]), (&json!("file.open"), &json!("ab".repeat(16))));
            write(&mut ws, json!({"op": "ok", "rid": m["rid"], "size": 1, "ticket": format!("t{n}")})).await;
        }
    })
    .await;
    let (c, log) = client(&url, "Alex", ALEX, proven());
    c.files.at(&http.uri());
    until("signed in", || state(&c)["status"] == "online").await;
    give(&c, &"ab".repeat(16), "t1", sealed.data.clone(), |part| part).await.map_err(|e| e.error.key).unwrap();
    let body = &http.received_requests().await.unwrap()[0].body;
    assert!(*body == sealed.data);
    let told: Vec<u64> = log.lock().unwrap().iter().filter_map(|e| if let Event::Sending { percent } = e { Some(*percent) } else { None }).collect();
    assert!(told.len() > 2 && told.is_sorted() && told.last() == Some(&100), "{told:?}");

    assert_eq!(load(&c, file.clone(), whole).await.map_err(|e| e.error.key).unwrap(), vec![7; 200_000]);
    assert_eq!(load(&c, file.clone(), whole).await.err().unwrap().error.key, "chat.file.wrong");
    assert_eq!(load(&c, file.clone(), whole).await.err().unwrap().error.key, "chat.file.wrong", "longer");
    assert_eq!(load(&c, file, whole).await.err().unwrap().error.key, "chat.file.failed");
    assert!(http.received_requests().await.unwrap().iter().all(|r| r.url.path() != "/other"), "a ticket goes nowhere else");
}

#[tokio::test]
async fn worlds_of_friends_can_be_joined() {
    let url = server(|mut ws, _| async move {
        let friend = json!({"profile": {"uuid": STEVE, "name": "Steve"}, "presence": {"state": "SINGLEPLAYER"}, "since": 1});
        sign_in(&mut ws, json!({"op": "welcome", "caps": ["worlds"], "friends": [friend]})).await;
        let world = json!({"version": "1.21.4", "players": 2, "max": 7, "name": "Base", "invited": false});
        write(&mut ws, json!({"op": "worlds", "worlds": [{"uuid": STEVE, "world": world}, {"uuid": "broken", "world": world}, {"uuid": ALEX}]})).await;
        write(&mut ws, json!({"op": "world.invited", "uuid": STEVE, "world": world})).await;
        write(&mut ws, json!({"op": "world.invited", "uuid": ALEX, "world": world})).await;
        read(&mut ws).await;
        write(&mut ws, json!({"op": "world", "uuid": STEVE, "world": null})).await;
        std::future::pending::<()>().await;
    })
    .await;
    let (alex, log) = client(&url, "Alex", ALEX, proven());
    let world = || state(&alex)["friends"][0]["world"].clone();
    let alerts = || log.lock().unwrap().iter().filter_map(|e| if let Event::Alert(a) = e { Some(a.kind) } else { None }).collect::<Vec<_>>();
    until("invited", || !alerts().is_empty()).await;
    assert_eq!(world(), json!({"version": "1.21.4", "players": 2, "max": 7, "name": "Base", "invited": false}));
    alex.send(json!({"op": "ping"}));
    until("closed", || world().is_null()).await;
    assert_eq!(alerts(), ["world_invite"], "only friends invite");
}
