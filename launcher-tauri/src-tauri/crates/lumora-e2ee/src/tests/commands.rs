//! The JSON around the courier: what a client may ask for, and what it gets.

use serde_json::{json, Value};

use super::{db_key, identity, ALICE, BOB};
use crate::history::Hex;
use crate::*;

#[test]
fn a_command_does_only_what_it_says() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::create(&dir.path().join("game.db"), &db_key(), &ALICE).unwrap();
    let mut trust = Trust::create(&dir.path().join("trust.db"), &db_key(), &ALICE).unwrap();
    let device = Device::new([1; 16], DeviceKind::Game, store.device().public, 1);
    let by = identity(ALICE[0]);
    let list = DeviceList::first(ALICE, 1, by.public(), 1, vec![device]).unwrap();
    trust.check(&ALICE, &IdentityData { sig: by.sign_list(&list).unwrap(), list: list.bytes(), blocked: vec![] }).unwrap();
    let mut courier = Courier::new();
    let bob = Hex(&BOB).to_string();
    let now = std::cell::Cell::new(1000);
    let mut run = |command: Value| run(&mut courier, &mut store, &trust, &command, now.get());

    for bad in [
        json!({}),
        json!({"do": "nothing"}),
        json!({"do": "write", "kind": "text", "text": "x"}),
        json!({"do": "write", "uuid": "Bob", "kind": "text", "text": "x"}),
        json!({"do": "write", "uuid": bob, "kind": "read"}),
        json!({"do": "write", "uuid": bob, "kind": "react", "id": bob, "code": 300}),
        json!({"do": "write", "uuid": bob, "kind": "text", "text": "x", "quote": "1"}),
        json!({"do": "write", "uuid": bob, "kind": "text", "text": "x".repeat(MAX_TEXT + 1)}),
        json!({"do": "forget", "uuid": bob, "id": null}), // not the whole chat
    ] {
        assert_eq!(run(bad.clone()).unwrap_err(), Error::Invalid, "{bad}");
    }
    assert_eq!(run(json!({"do": "chats"})).unwrap(), json!({"result": []}), "looking sends nothing");

    let written = run(json!({"do": "write", "uuid": bob, "kind": "text", "text": "Hello", "quote": null})).unwrap();
    assert_eq!((&written["out"]["requests"], &written["out"]["chats"], &written["out"]["now"]), (&json!([]), &json!([bob]), &json!(1000)));
    let history = run(json!({"do": "history", "uuid": bob})).unwrap();
    let message = &history["result"][0];
    assert_eq!((&message["id"], &message["text"], &message["state"]), (&written["result"], &json!("Hello"), &json!("waiting")));
    assert_eq!(run(json!({"do": "search", "text": "hell"})).unwrap()["result"][0]["id"], written["result"], "in all chats");

    let online = run(json!({"do": "connected"})).unwrap();
    assert_eq!(online["out"]["requests"][0]["body"]["op"], "mls.sync");
    let answer = json!({"do": "answered", "id": online["out"]["requests"][0]["id"], "answer": {"entries": [], "more": false}});
    let next = run(answer).unwrap();
    // nobody knows Bob's devices yet
    assert_eq!(next["out"]["check"], json!([bob]), "{next}");
    assert_eq!(run(json!({"do": "step"})).unwrap()["out"]["check"], json!([]), "not all the time");
    now.set(next["out"]["wake"].as_u64().expect("asking can fail, so it does not stay at that"));
    assert_eq!(run(json!({"do": "step"})).unwrap()["out"]["check"], json!([bob]));
    run(json!({"do": "forget", "uuid": bob})).unwrap();
    assert_eq!(run(json!({"do": "chats"})).unwrap()["result"], json!([]));
}
