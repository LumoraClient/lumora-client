use super::*;
use std::sync::{Arc, Mutex};
use wiremock::matchers::{body_string_contains, header, method, path};
use wiremock::{Mock, MockServer, ResponseTemplate};

fn jwt(payload: &str) -> String {
    format!("e30.{}.sig", URL_SAFE_NO_PAD.encode(payload))
}

fn endpoints(base: &str) -> Endpoints {
    Endpoints {
        device_code: format!("{base}/devicecode"),
        token: format!("{base}/token"),
        authorize: format!("{base}/authorize"),
        xbox_user: format!("{base}/xbl"),
        xsts: format!("{base}/xsts"),
        mc_login: format!("{base}/mclogin"),
        mc_entitlements: format!("{base}/entitlements"),
        mc_profile: format!("{base}/profile"),
    }
}

fn auth(server: &MockServer) -> Authenticator {
    Authenticator::with(crate::net::client(), endpoints(&server.uri()), "client-1".into(), Duration::ZERO)
}

/// Xbox, XSTS and Minecraft answer successfully; the caller decides about the Microsoft part.
async fn chain(server: &MockServer, mc_token: &str) {
    Mock::given(method("POST"))
        .and(path("/xbl"))
        .and(body_string_contains("d=ms-access"))
        .respond_with(ResponseTemplate::new(200).set_body_json(json!({"Token": "xbl-token", "DisplayClaims": {"xui": [{"uhs": "uh5"}]}})))
        .mount(server)
        .await;
    Mock::given(method("POST"))
        .and(path("/xsts"))
        .and(body_string_contains("xbl-token"))
        .respond_with(ResponseTemplate::new(200).set_body_json(json!({"Token": "xsts-token"})))
        .mount(server)
        .await;
    Mock::given(method("POST"))
        .and(path("/mclogin"))
        .and(body_string_contains("XBL3.0 x=uh5;xsts-token"))
        .respond_with(ResponseTemplate::new(200).set_body_json(json!({"access_token": mc_token, "expires_in": 3600})))
        .mount(server)
        .await;
    Mock::given(method("GET"))
        .and(path("/entitlements"))
        .and(header("authorization", format!("Bearer {mc_token}").as_str()))
        .respond_with(ResponseTemplate::new(200).set_body_json(json!({"items": [{"name": "product_minecraft"}]})))
        .mount(server)
        .await;
    Mock::given(method("GET"))
        .and(path("/profile"))
        .respond_with(ResponseTemplate::new(200).set_body_json(json!({"id": "0123456789abcdef0123456789abcdef", "name": "Alex"})))
        .mount(server)
        .await;
}

async fn ms_token_ok(server: &MockServer) {
    Mock::given(method("POST"))
        .and(path("/token"))
        .respond_with(ResponseTemplate::new(200).set_body_json(json!({"access_token": "ms-access", "refresh_token": "ms-refresh"})))
        .mount(server)
        .await;
}

async fn device_code(server: &MockServer) {
    Mock::given(method("POST"))
        .and(path("/devicecode"))
        .and(body_string_contains("client_id=client-1"))
        .respond_with(ResponseTemplate::new(200).set_body_json(json!({
            "device_code": "dev-1", "user_code": "ABCD-EFGH", "verification_uri": "https://www.microsoft.com/link", "expires_in": 900, "interval": 0
        })))
        .mount(server)
        .await;
}

#[tokio::test]
async fn device_flow_full_chain() {
    let server = MockServer::start().await;
    device_code(&server).await;
    // First poll: still pending, then the token.
    Mock::given(method("POST"))
        .and(path("/token"))
        .respond_with(ResponseTemplate::new(400).set_body_json(json!({"error": "authorization_pending"})))
        .up_to_n_times(1)
        .with_priority(1)
        .mount(&server)
        .await;
    ms_token_ok(&server).await;
    let mc = jwt(r#"{"xuid":"2535412345"}"#);
    chain(&server, &mc).await;

    let prompt = Arc::new(Mutex::new(None));
    let p2 = prompt.clone();
    let s = auth(&server)
        .sign_in_device(move |p| *p2.lock().unwrap() = Some(p), &CancellationToken::new())
        .await
        .unwrap();
    assert_eq!(prompt.lock().unwrap().as_ref().unwrap().user_code, "ABCD-EFGH");
    assert_eq!((s.username.as_str(), s.uuid.as_str()), ("Alex", "0123456789abcdef0123456789abcdef"));
    assert_eq!(s.xuid.as_deref(), Some("2535412345"));
    assert_eq!(s.access_token.as_deref(), Some(mc.as_str()));
    assert_eq!(s.ms_refresh_token.as_deref(), Some("ms-refresh"));
    assert!(s.access_token_expires_at > now_secs() + 3000);
}

#[tokio::test]
async fn browser_flow_with_pkce_and_state() {
    let server = MockServer::start().await;
    ms_token_ok(&server).await;
    chain(&server, &jwt(r#"{"xuid":"1"}"#)).await;

    let challenge = Arc::new(Mutex::new(String::new()));
    let c2 = challenge.clone();
    let s = auth(&server)
        .sign_in_browser(
            move |url| {
                let u = url::Url::parse(url).unwrap();
                let q: std::collections::HashMap<_, _> = u.query_pairs().into_owned().collect();
                assert_eq!(q["code_challenge_method"], "S256");
                assert_eq!(q["client_id"], "client-1");
                *c2.lock().unwrap() = q["code_challenge"].clone();
                // The "browser": first a forged redirect with a wrong state, then the real one.
                let redirect = q["redirect_uri"].clone();
                let state = q["state"].clone();
                tokio::spawn(async move {
                    let c = reqwest::Client::new();
                    let bad = c.get(format!("{redirect}/?code=evil&state=wrong")).send().await.unwrap();
                    assert_eq!(bad.status().as_u16(), 400);
                    c.get(format!("{redirect}/?code=good-code&state={state}")).send().await.unwrap();
                });
                Ok(())
            },
            &CancellationToken::new(),
        )
        .await
        .unwrap();
    assert_eq!(s.username, "Alex");

    let reqs = server.received_requests().await.unwrap();
    let token_req = reqs.iter().find(|r| r.url.path() == "/token").unwrap();
    let form: std::collections::HashMap<String, String> =
        url::form_urlencoded::parse(&token_req.body).into_owned().collect();
    assert_eq!(form["code"], "good-code");
    assert_eq!(form["grant_type"], "authorization_code");
    let expected = URL_SAFE_NO_PAD.encode(Sha256::digest(form["code_verifier"].as_bytes()));
    assert_eq!(*challenge.lock().unwrap(), expected);
}

#[tokio::test]
async fn browser_declined() {
    let server = MockServer::start().await;
    let e = auth(&server)
        .sign_in_browser(
            |url| {
                let u = url::Url::parse(url).unwrap();
                let q: std::collections::HashMap<_, _> = u.query_pairs().into_owned().collect();
                let target = format!("{}/?error=access_denied&state={}", q["redirect_uri"], q["state"]);
                tokio::spawn(async move { reqwest::get(target).await.unwrap() });
                Ok(())
            },
            &CancellationToken::new(),
        )
        .await
        .unwrap_err();
    assert_eq!(e.reason, Reason::Declined);
}

#[tokio::test]
async fn xsts_without_xbox_profile() {
    let server = MockServer::start().await;
    Mock::given(path("/xbl"))
        .respond_with(ResponseTemplate::new(200).set_body_json(json!({"Token": "t", "DisplayClaims": {"xui": [{"uhs": "u"}]}})))
        .mount(&server)
        .await;
    Mock::given(path("/xsts"))
        .respond_with(ResponseTemplate::new(401).set_body_json(json!({"XErr": 2148916233u64})))
        .mount(&server)
        .await;
    let e = auth(&server).complete(&json!({"access_token": "ms-access"})).await.unwrap_err();
    assert_eq!((e.reason, e.key), (Reason::NoXboxAccount, "auth.no_xbox"));
}

#[tokio::test]
async fn minecraft_403_and_missing_licence() {
    let server = MockServer::start().await;
    Mock::given(path("/xbl"))
        .respond_with(ResponseTemplate::new(200).set_body_json(json!({"Token": "t", "DisplayClaims": {"xui": [{"uhs": "u"}]}})))
        .mount(&server)
        .await;
    Mock::given(path("/xsts")).respond_with(ResponseTemplate::new(200).set_body_json(json!({"Token": "x"}))).mount(&server).await;
    Mock::given(path("/mclogin")).respond_with(ResponseTemplate::new(403)).up_to_n_times(1).with_priority(1).mount(&server).await;
    Mock::given(path("/mclogin"))
        .respond_with(ResponseTemplate::new(200).set_body_json(json!({"access_token": "mc"})))
        .mount(&server)
        .await;
    Mock::given(path("/entitlements")).respond_with(ResponseTemplate::new(200).set_body_json(json!({"items": []}))).mount(&server).await;
    let a = auth(&server);
    let tok = json!({"access_token": "ms-access"});
    assert_eq!(a.complete(&tok).await.unwrap_err().reason, Reason::AppNotApproved);
    assert_eq!(a.complete(&tok).await.unwrap_err().reason, Reason::NotOwned);
}

#[tokio::test]
async fn refresh_expired_and_without_token() {
    let server = MockServer::start().await;
    Mock::given(path("/token"))
        .and(body_string_contains("grant_type=refresh_token"))
        .respond_with(ResponseTemplate::new(400).set_body_json(json!({"error": "invalid_grant"})))
        .mount(&server)
        .await;
    let a = auth(&server);
    let mut s = Session::default();
    assert_eq!(a.refresh(&s).await.unwrap_err().key, "auth.no_saved");
    s.ms_refresh_token = Some("old".into());
    assert_eq!(a.refresh(&s).await.unwrap_err().reason, Reason::SessionInvalid);
}

#[tokio::test]
async fn device_flow_can_be_cancelled() {
    let server = MockServer::start().await;
    device_code(&server).await;
    Mock::given(path("/token"))
        .respond_with(ResponseTemplate::new(400).set_body_json(json!({"error": "authorization_pending"})))
        .mount(&server)
        .await;
    let a = Authenticator::with(crate::net::client(), endpoints(&server.uri()), "client-1".into(), Duration::from_millis(50));
    let cancel = CancellationToken::new();
    let c2 = cancel.clone();
    let e = a.sign_in_device(move |_| c2.cancel(), &cancel).await.unwrap_err();
    assert_eq!(e.reason, Reason::Cancelled);
}

#[test]
fn microsoft_error_mapping() {
    let e = ms_error(&json!({"error": "invalid_request", "error_description": "AADSTS700016: app not found"}));
    assert_eq!((e.reason, e.args.clone()), (Reason::NotConfigured, vec!["AADSTS700016".to_string()]));
    assert_eq!(ms_error(&json!({"error": "temporarily_unavailable"})).key, "auth.ms_temporary");
    assert_eq!(ms_error(&json!({"error": "x"})).args, vec!["x".to_string()]);
}

#[test]
fn xuid_parsing() {
    assert_eq!(xuid_from_jwt(&jwt(r#"{"xuid":"42"}"#)), "42");
    assert_eq!(xuid_from_jwt("garbage"), "0");
}
