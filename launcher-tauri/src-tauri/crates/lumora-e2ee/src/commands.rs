//! Everything a client does with its chats as one function with JSON on both sides, so that launcher and game cannot differ:
//! `{"do": …}` gives `{"result": …, "out": …}`. `out` is what the [`Courier`] wants to send and show now.

use serde_json::{json, Map, Value};

use crate::content::{Content, MessageId};
use crate::courier::{hex, name, text, Courier, Output, Refusal};
use crate::{Account, Error, Result, Store, Trust};

/// Longest command: a page of `mls.sync` and more.
pub const MAX_COMMAND: usize = 4_000_000;
/// Messages one search or one part of a history gives back.
const PAGE: usize = 50;

fn id(command: &Value, key: &str) -> Result<[u8; 16]> {
    hex(text(command, key)).ok_or(Error::Invalid)
}

fn flag(command: &Value, key: &str) -> bool {
    command.get(key).and_then(Value::as_bool).unwrap_or(false)
}

fn before(command: &Value) -> i64 {
    command.get("before").and_then(Value::as_i64).filter(|before| *before > 0).unwrap_or(i64::MAX)
}

fn json<T: serde::Serialize>(value: T) -> Result<Value> {
    serde_json::to_value(value).map_err(|_| Error::Io)
}

fn content(command: &Value) -> Result<Content> {
    let target = || id(command, "id");
    let written = || text(command, "text").to_string();
    Ok(match text(command, "kind") {
        "text" => {
            let quote: Option<MessageId> = command.get("quote").filter(|quote| !quote.is_null()).map(|_| id(command, "quote")).transpose()?;
            Content::Text { text: written(), quote, forwarded: flag(command, "forwarded") }
        }
        "edit" => Content::Edit { target: target()?, text: written() },
        "delete" => Content::Delete { target: target()? },
        "react" => {
            let code = command.get("code").and_then(Value::as_u64).and_then(|code| u8::try_from(code).ok()).ok_or(Error::Invalid)?;
            Content::Reaction { target: target()?, code }
        }
        "pin" => Content::Pin { target: target()?, on: flag(command, "on") },
        _ => return Err(Error::Invalid),
    })
}

impl Output {
    fn json(self) -> Result<Value> {
        let names = |all: std::collections::BTreeSet<Account>| all.iter().map(name).collect::<Vec<_>>();
        let failed: Map<String, Value> = self.failed.into_iter().map(|(partner, code)| (name(&partner), code.into())).collect();
        Ok(json!({
            "requests": json(self.requests)?,
            "chats": names(self.chats),
            "new": json(self.new)?,
            "check": names(self.check),
            "failed": failed,
            "wake": self.wake,
        }))
    }
}

/// Runs one command. `now` is a clock in milliseconds that never goes back.
pub fn run(courier: &mut Courier, store: &mut Store, trust: &Trust, command: &Value, now: u64) -> Result<Value> {
    let partner = || id(command, "uuid");
    let mut done = Ok(());
    let result = match text(command, "do") {
        // these only look
        "chats" => {
            let mut chats = json(store.chats()?)?;
            for chat in chats.as_array_mut().into_iter().flatten() {
                let problem = hex(text(chat, "uuid")).and_then(|partner| courier.problem(&partner));
                chat["problem"] = json(problem)?;
            }
            return Ok(json!({"result": chats}));
        }
        "history" => return Ok(json!({"result": json(store.messages(&partner()?, before(command), PAGE)?)?})),
        "pins" => return Ok(json!({"result": json(store.pins(&partner()?)?)?})),
        "search" => {
            let partner = command.get("uuid").filter(|uuid| !uuid.is_null()).map(|_| partner()).transpose()?;
            return Ok(json!({"result": json(store.search(partner.as_ref(), text(command, "text"), before(command), PAGE)?)?}));
        }
        // the connection
        "connected" => {
            courier.connected();
            Value::Null
        }
        "disconnected" => {
            courier.disconnected();
            Value::Null
        }
        "pushed" => {
            command.get("messages").and_then(Value::as_array).into_iter().flatten().for_each(|message| courier.pushed(message));
            Value::Null
        }
        "answered" => {
            let number = |key: &str| command.get(key).and_then(Value::as_u64).unwrap_or_default();
            let answer = match command.get("answer") {
                Some(answer) => Ok(answer.clone()),
                None => Err(Refusal { code: text(command, "code").into(), retry_after: number("retryAfter") }),
            };
            done = courier.answered(store, trust, number("id"), answer, now);
            Value::Null
        }
        "trusted" => {
            done = courier.trusted(store, trust, &partner()?);
            Value::Null
        }
        "step" => Value::Null,
        // the player
        "write" => {
            let partner = partner()?;
            let id = store.write(&partner, content(command)?)?;
            courier.hurry(&partner);
            courier.touched(&partner);
            name(&id).into()
        }
        "retry" => {
            let partner = partner()?;
            store.retry(&partner, &id(command, "id")?)?;
            courier.hurry(&partner);
            courier.touched(&partner);
            Value::Null
        }
        "read" => {
            store.read(&partner()?, flag(command, "tell"))?;
            courier.touched(&partner()?);
            Value::Null
        }
        "forget" => {
            match command.get("id") {
                Some(_) => store.forget_message(&partner()?, &id(command, "id")?)?,
                None => store.forget_chat(&partner()?)?,
            }
            courier.touched(&partner()?);
            Value::Null
        }
        _ => return Err(Error::Invalid),
    };
    // what the command did is stored: an error now is about the connection, and the courier tries again by itself
    let out = match done.and_then(|()| courier.step(store, trust, now)) {
        Ok(out) => out.json()?,
        Err(error) => {
            let mut out = courier.interrupted(now).json()?;
            out["error"] = error.code().into();
            out
        }
    };
    let mut out = out;
    out["now"] = now.into();
    Ok(json!({"result": result, "out": out}))
}
