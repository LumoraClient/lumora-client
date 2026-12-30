//! The requests about the own social account: only with a session of exactly this account, and no token in an error.

use lumora_builds::{Error, Own, ReleaseApi};
use serde_json::json;
use wiremock::matchers::{header, method, path};
use wiremock::{Mock, MockServer, ResponseTemplate};

const ALEX: &str = "11111111111111111111111111111111";
const DASHED: &str = "11111111-1111-1111-1111-111111111111";
const STEVE: &str = "22222222222222222222222222222222";
const TOKEN: &str = "secret-token";

async fn start() -> (MockServer, ReleaseApi) {
    let s = MockServer::start().await;
    let session = json!({"token": TOKEN, "permissions": []});
    Mock::given(method("POST")).and(path("/api/v1/session")).respond_with(ResponseTemplate::new(200).set_body_json(session)).mount(&s).await;
    let api = ReleaseApi::new(reqwest::Client::new(), &format!("{}/api/v1/", s.uri())).unwrap();
    (s, api)
}

async fn answer(s: &MockServer, verb: &str, route: &str, r: ResponseTemplate) {
    let bearer = format!("Bearer {TOKEN}");
    Mock::given(method(verb)).and(path(format!("/api/v1/{route}"))).and(header("authorization", bearer.as_str())).respond_with(r).mount(s).await;
}

#[tokio::test]
async fn asks_with_the_session_of_this_account_only() {
    let (s, api) = start().await;
    let ok = |v: serde_json::Value| ResponseTemplate::new(200).set_body_json(json!({ "data": v }));
    answer(&s, "GET", "me", ok(json!({"name": "Alex"}))).await;
    answer(&s, "GET", "me/export", ok(json!({"z": 1, "a": [2]}))).await;
    answer(&s, "DELETE", "me", ok(json!({"due": 7}))).await;
    answer(&s, "POST", "me/restore", ResponseTemplate::new(204)).await;
    assert!(matches!(api.own(ALEX, Own::Delete).await, Err(Error::NotSignedIn)), "nobody signed in");
    api.set_token(Some(TOKEN.into()));
    assert!(matches!(api.own(ALEX, Own::Delete).await, Err(Error::NotSignedIn)), "nobody knows whose session it is");
    api.sign_in("0", DASHED).await.unwrap();
    assert!(matches!(api.own(STEVE, Own::Delete).await, Err(Error::NotSignedIn)), "the session of another account");
    let asked = || async { s.received_requests().await.unwrap().iter().filter(|r| r.url.path().contains("/me")).count() };
    assert_eq!(asked().await, 0);
    let text = |d: Option<Box<serde_json::value::RawValue>>| d.map(|d| d.get().to_string());
    assert_eq!(text(api.own(ALEX, Own::Overview).await.unwrap()).as_deref(), Some(r#"{"name":"Alex"}"#));
    let export = text(api.own(ALEX, Own::Export).await.unwrap()).unwrap();
    assert_eq!(serde_json::from_str::<serde_json::Value>(&export).unwrap(), json!({"z": 1, "a": [2]}));
    assert_eq!(text(api.own(ALEX, Own::Delete).await.unwrap()).as_deref(), Some(r#"{"due":7}"#));
    assert_eq!(text(api.own(ALEX, Own::Keep).await.unwrap()), None, "done, even without a readable answer");
}

#[tokio::test]
async fn an_open_connection_is_ended_by_its_id_only() {
    let (s, api) = start().await;
    let ok = |v: serde_json::Value| ResponseTemplate::new(200).set_body_json(json!({ "data": v }));
    answer(&s, "GET", "me/sessions", ok(json!({"sessions": []}))).await;
    answer(&s, "DELETE", "me/sessions/ab-12_C", ok(json!({"ended": true}))).await;
    api.sign_in("0", ALEX).await.unwrap();
    assert!(api.own(ALEX, Own::Sessions).await.unwrap().is_some());
    assert!(api.own(ALEX, Own::EndSession("ab-12_C")).await.unwrap().is_some());
    let before = s.received_requests().await.unwrap().len();
    for bad in ["", "..", "a/b", "../export", "a?b", "a%2fb", &"a".repeat(65)] {
        assert!(matches!(api.own(ALEX, Own::EndSession(bad)).await, Err(Error::NotFound)), "{bad}");
    }
    assert_eq!(s.received_requests().await.unwrap().len(), before, "nothing of that was sent");
}

#[tokio::test]
async fn a_refused_session_has_to_be_renewed() {
    let (s, api) = start().await;
    answer(&s, "GET", "me", ResponseTemplate::new(401).set_body_json(json!({"error": "invalid_token"}))).await;
    api.sign_in("0", ALEX).await.unwrap();
    assert!(api.signed_in());
    assert!(matches!(api.own(ALEX, Own::Overview).await, Err(Error::NotSignedIn)));
    assert!(!api.signed_in());
}

#[tokio::test]
async fn refusals_say_why() {
    let (s, api) = start().await;
    let busy = json!({"error": {"code": "rate_limited", "args": ["5", 1]}});
    answer(&s, "GET", "me/export", ResponseTemplate::new(429).insert_header("Retry-After", "60").set_body_json(busy)).await;
    // an older server, and one that is not Lumora's
    answer(&s, "GET", "me", ResponseTemplate::new(404).set_body_json(json!({"error": "not_found"}))).await;
    answer(&s, "DELETE", "me", ResponseTemplate::new(502).set_body_string("<html>")).await;
    answer(&s, "POST", "me/restore", ResponseTemplate::new(400).set_body_json(json!({"error": {"code": "../x"}}))).await;
    api.sign_in("0", ALEX).await.unwrap();
    match api.own(ALEX, Own::Export).await {
        Err(Error::Refused { code, args, retry_after }) => assert_eq!((code.as_str(), args, retry_after), ("rate_limited", vec!["5".into(), "1".into()], Some(60))),
        r => panic!("{r:?}"),
    }
    assert!(matches!(api.own(ALEX, Own::Overview).await, Err(Error::NotFound)));
    assert!(matches!(api.own(ALEX, Own::Delete).await, Err(Error::Http(502))));
    assert!(matches!(api.own(ALEX, Own::Keep).await, Err(Error::Http(400))));
}

#[tokio::test]
async fn too_much_and_unreadable_answers() {
    let (s, api) = start().await;
    answer(&s, "GET", "me", ResponseTemplate::new(200).set_body_bytes(vec![b' '; (1 << 20) + 1])).await;
    answer(&s, "GET", "me/export", ResponseTemplate::new(200).set_body_string(format!("{{\"data\": {TOKEN}"))).await;
    api.sign_in("0", ALEX).await.unwrap();
    let e = api.own(ALEX, Own::Overview).await.unwrap_err();
    assert!(e.to_string().contains("too large"), "{e}");
    let e = api.own(ALEX, Own::Export).await.unwrap_err();
    assert!(!format!("{e} {e:?}").contains(TOKEN));
}

#[tokio::test]
async fn an_unreadable_session_leaks_nothing() {
    let s = MockServer::start().await;
    Mock::given(path("/api/v1/session")).respond_with(ResponseTemplate::new(200).set_body_json(json!(TOKEN))).mount(&s).await;
    let api = ReleaseApi::new(reqwest::Client::new(), &format!("{}/api/v1/", s.uri())).unwrap();
    let e = api.sign_in("0", ALEX).await.unwrap_err();
    assert!(!format!("{e} {e:?}").contains(TOKEN), "{e}");
    assert!(!api.signed_in());
}
