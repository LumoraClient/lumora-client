//! The requests of the moderation: exactly the routes and fields of `docs/SOCIAL_API.md`.

use lumora_builds::{Admin, Error, ReleaseApi};
use serde_json::{json, Value};
use wiremock::matchers::{body_json, header, method, path, query_param, query_param_is_missing};
use wiremock::{Mock, MockServer, ResponseTemplate};

const TEAM: &str = "11111111111111111111111111111111";
const STEVE: &str = "22222222222222222222222222222222";

#[tokio::test]
async fn asks_as_the_server_expects_it() {
    let s = MockServer::start().await;
    let session = json!({"token": "secret-token", "permissions": ["lumora.social.moderate"]});
    let signed_in = ResponseTemplate::new(200).set_body_json(session);
    Mock::given(method("POST")).and(path("/api/v1/session")).respond_with(signed_in).mount(&s).await;
    let api = ReleaseApi::new(reqwest::Client::new(), &format!("{}/api/v1/", s.uri())).unwrap();
    assert!(matches!(api.admin(TEAM, &Admin::Settings).await, Err(Error::NotSignedIn)));
    api.sign_in("0", TEAM).await.unwrap();
    let ok = |n: i64| ResponseTemplate::new(200).set_body_json(json!({"data": n}));
    let on = |verb: &str, route: &str| {
        Mock::given(method(verb)).and(path(format!("/api/v1/admin/social/{route}"))).and(header("authorization", "Bearer secret-token"))
    };
    let player = format!("users/{STEVE}/sanctions");
    let open = || on("GET", "reports").and(query_param("status", "open"));
    open().and(query_param_is_missing("before")).respond_with(ok(1)).mount(&s).await;
    open().and(query_param("before", "7")).respond_with(ok(2)).mount(&s).await;
    on("PATCH", "reports/7").and(body_json(json!({"status": "closed", "note": "ok"}))).respond_with(ok(3)).mount(&s).await;
    on("GET", &player).respond_with(ok(4)).mount(&s).await;
    let punishment = json!({"kind": "mute", "reason": "Spam", "expires": 9});
    on("POST", &player).and(body_json(punishment)).respond_with(ok(5)).mount(&s).await;
    on("DELETE", "sanctions/8").respond_with(ok(6)).mount(&s).await;
    on("GET", "settings").respond_with(ok(7)).mount(&s).await;
    on("PATCH", "settings").and(body_json(json!({"key": "friends.max", "value": 9}))).respond_with(ok(8)).mount(&s).await;
    let profile = format!("users/{STEVE}/profile");
    on("GET", &profile).respond_with(ok(9)).mount(&s).await;
    on("DELETE", &profile).respond_with(ok(10)).mount(&s).await;
    let all = [
        Admin::Reports { before: None },
        Admin::Reports { before: Some(7) },
        Admin::CloseReport { id: 7, note: "ok".into() },
        Admin::Sanctions { uuid: STEVE.into() },
        Admin::Punish { uuid: STEVE.into(), kind: "mute", reason: "Spam".into(), expires: 9 },
        Admin::Lift { id: 8 },
        Admin::Settings,
        Admin::Set { key: "friends.max".into(), value: 9 },
        Admin::Profile { uuid: STEVE.into() },
        Admin::ClearProfile { uuid: STEVE.into() },
    ];
    for (n, what) in all.iter().enumerate() {
        let data = api.admin(TEAM, what).await.unwrap().unwrap();
        assert_eq!(serde_json::from_str::<Value>(data.get()).unwrap(), json!(n + 1), "{what:?}");
    }
    assert!(matches!(api.admin(TEAM, &Admin::Sanctions { uuid: "../../me".into() }).await, Err(Error::NotFound)));
    assert!(matches!(api.admin(STEVE, &Admin::Settings).await, Err(Error::NotSignedIn)), "another account");
}

#[tokio::test]
async fn a_missing_right_is_told() {
    let s = MockServer::start().await;
    let signed_in = ResponseTemplate::new(200).set_body_json(json!({"token": "t", "permissions": []}));
    Mock::given(path("/api/v1/session")).respond_with(signed_in).mount(&s).await;
    let refused = json!({"error": {"code": "not_allowed", "args": []}});
    Mock::given(path("/api/v1/admin/social/settings")).respond_with(ResponseTemplate::new(403).set_body_json(refused)).mount(&s).await;
    let api = ReleaseApi::new(reqwest::Client::new(), &format!("{}/api/v1/", s.uri())).unwrap();
    api.sign_in("0", TEAM).await.unwrap();
    match api.admin(TEAM, &Admin::Settings).await {
        Err(Error::Refused { code, .. }) => assert_eq!(code, "not_allowed"),
        r => panic!("{r:?}"),
    }
}
