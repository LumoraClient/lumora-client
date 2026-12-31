//! Everything a client does with its chats as one function with JSON on both sides, so that launcher and game cannot differ:
//! `{"do": …}` gives `{"result": …, "out": …}`. `out` is what the [`Courier`] wants to send and show now.

use base64::prelude::{Engine, BASE64_STANDARD as B64};
use serde_json::{json, Map, Value};

use crate::content::{Content, MessageId, Text};
use crate::courier::{hex, name, text, Courier, Output, Refusal};
use crate::file::FileRef;
use crate::roster::{ChatId, Edit, Info, Roster, OWNER};
use crate::{Account, Error, Link, Result, Store, Trust};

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

fn content(store: &Store, command: &Value) -> Result<Content> {
    let target = || id(command, "id");
    let written = || text(command, "text").to_string();
    Ok(match text(command, "kind") {
        "text" => {
            let quote: Option<MessageId> = command.get("quote").filter(|quote| !quote.is_null()).map(|_| id(command, "quote")).transpose()?;
            let mentions = command.get("mentions").and_then(Value::as_array).into_iter().flatten();
            let mentions = mentions.map(|account| account.as_str().and_then(hex).ok_or(Error::Invalid)).collect::<Result<_>>()?;
            let files = command.get("files").and_then(Value::as_array).into_iter().flatten();
            let files = files.map(FileRef::from_json).collect::<Result<_>>()?;
            let link = command.get("link").filter(|link| !link.is_null()).cloned();
            let link = link.map(serde_json::from_value).transpose().map_err(|_| Error::Invalid)?;
            Content::Text(Text { text: written(), quote, forwarded: false, mentions, files, link })
        }
        // whoever gets it can open the same files: their keys go along
        "forward" => {
            let Text { text, files, link, .. } = store.written(&id(command, "from")?, &target()?)?;
            Content::Text(Text { text, files, link, forwarded: true, ..Text::default() })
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

fn byte(command: &Value, key: &str) -> Result<u8> {
    command.get(key).and_then(Value::as_u64).and_then(|value| u8::try_from(value).ok()).ok_or(Error::Invalid)
}

fn count(command: &Value, key: &str) -> u64 {
    command.get(key).and_then(Value::as_u64).unwrap_or_default()
}

fn info(command: &Value) -> Info {
    Info {
        name: text(command, "name").into(),
        description: text(command, "description").into(),
        icon: text(command, "icon").into(),
        color: u32::try_from(count(command, "color")).unwrap_or(u32::MAX),
    }
}

/// What the player wants to change in a group.
fn wish(courier: &mut Courier, store: &Store, chat: &ChatId, command: &Value) -> Result<u64> {
    let edit = match text(command, "kind") {
        "info" => Edit::Info(info(command)),
        "invite" => Edit::Invite(id(command, "who")?),
        "assign" => Edit::Assign { account: id(command, "who")?, role: byte(command, "role")? },
        "role" => {
            let role = match command.get("role") {
                None | Some(Value::Null) => store.roster(chat)?.and_then(|roster| roster.free_role()).ok_or(Error::Invalid)?,
                Some(_) => byte(command, "role")?,
            };
            let Info { name, icon, color, .. } = info(command);
            Edit::SaveRole { id: role, rights: byte(command, "rights")?, name, icon, color }
        }
        "drop_role" => Edit::DropRole(byte(command, "role")?),
        "link" => {
            let uses = u32::try_from(count(command, "uses")).map_err(|_| Error::Invalid)?;
            return courier.link(store, chat, uses, count(command, "until"));
        }
        "unlink" => Edit::DropLink(id(command, "link")?),
        _ => return Err(Error::Invalid),
    };
    Ok(courier.edit(chat, edit))
}

/// Everything about a group that is shown, from the view of this player.
fn details(store: &Store, chat: &ChatId, roster: &Roster) -> Result<Value> {
    let me = &store.device().account;
    let role = roster.player(me).map(|player| player.role);
    let codes = store.links(chat)?;
    let code = |id| codes.iter().find(|(known, _)| known == id).map(|(_, code)| code.as_str());
    Ok(json!({
        "uuid": name(chat),
        "name": roster.info.name,
        "description": roster.info.description,
        "icon": roster.info.icon,
        "color": roster.info.color,
        "owner": roster.owner().map(name),
        "rights": roster.rights(me),
        "roles": roster.roles.iter().map(|one| json!({
            "id": one.id, "rights": one.rights, "name": one.name, "icon": one.icon, "color": one.color,
            // whether this player may change or hand out the role
            "under": one.id != OWNER && role.is_some_and(|role| roster.over(role, one.rights)),
        })).collect::<Vec<_>>(),
        "players": roster.players.iter().map(|player| json!({
            "uuid": name(&player.account), "role": player.role, "joined": player.joined, "under": roster.above(me, &player.account),
        })).collect::<Vec<_>>(),
        "links": roster.links.iter().map(|link| json!({"id": name(&link.id), "code": code(&link.id)})).collect::<Vec<_>>(),
    }))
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
            "done": json(self.done)?,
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
            let mut out = vec![];
            for info in store.chats()? {
                let mut chat = json(&info)?;
                chat["problem"] = json(courier.problem(&info.uuid))?;
                if info.group {
                    chat["who"] = courier.troublemakers(&info.uuid).iter().map(name).collect::<Vec<_>>().into();
                    // back in a group this device was in before
                    chat["gone"] = (info.gone && !courier.is_in(&info.uuid)).into();
                }
                if let Some(roster) = &info.roster {
                    chat["name"] = roster.info.name.as_str().into();
                    chat["icon"] = roster.info.icon.as_str().into();
                    chat["color"] = roster.info.color.into();
                    chat["members"] = roster.players.iter().filter(|player| player.joined).count().into();
                    chat["rights"] = roster.rights(&store.device().account).into();
                }
                out.push(chat);
            }
            return Ok(json!({"result": out}));
        }
        "group" => {
            let chat = partner()?;
            let roster = store.roster(&chat)?;
            return Ok(json!({"result": roster.map(|roster| details(store, &chat, &roster)).transpose()?}));
        }
        // what somebody with a code tells the server, and what the server's answer means
        "code" => {
            let link = Link::parse(text(command, "code"))?;
            let mut out = json!({"lookup": B64.encode(link.lookup())});
            if command.get("chat").is_some() {
                let chat = id(command, "chat")?;
                let Info { name, description, icon, color } = link.open(&chat, &B64.decode(text(command, "data")).map_err(|_| Error::Invalid)?)?;
                out["info"] = json!({"name": name, "description": description, "icon": icon, "color": color});
                out["sig"] = B64.encode(link.join(&chat, &store.device().account)).into();
            }
            return Ok(json!({"result": out}));
        }
        "history" => return Ok(json!({"result": json(store.messages(&partner()?, before(command), PAGE)?)?})),
        "pins" => return Ok(json!({"result": json(store.pins(&partner()?)?)?})),
        "search" => {
            let partner = command.get("uuid").filter(|uuid| !uuid.is_null()).map(|_| partner()).transpose()?;
            return Ok(json!({"result": json(store.search(partner.as_ref(), text(command, "text"), before(command), PAGE)?)?}));
        }
        // the key of a file, for the part of the client that loads it: never for the page
        "file" => {
            let index = usize::try_from(count(command, "index")).map_err(|_| Error::Invalid)?;
            let written = store.written(&partner()?, &id(command, "id")?)?;
            return Ok(json!({"result": written.files.get(index).ok_or(Error::Invalid)?.json()}));
        }
        // what goes to the moderation with a report
        "evidence" => {
            let ids = command.get("ids").and_then(Value::as_array).into_iter().flatten();
            let ids = ids.map(|id| id.as_str().and_then(hex).ok_or(Error::Invalid)).collect::<Result<Vec<_>>>()?;
            let all = store.evidence(&partner()?, &ids)?;
            let all = all.iter().map(|one| json!({"content": B64.encode(&one.content), "at": one.at, "stamp": B64.encode(one.stamp)}));
            return Ok(json!({"result": all.collect::<Vec<_>>()}));
        }
        // the connection
        "connected" => {
            courier.connected();
            Value::Null
        }
        "groups" => {
            courier.groups(command.get("chats").and_then(Value::as_array).into_iter().flatten().filter_map(|chat| hex(chat.as_str()?)));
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
            let answer = match command.get("answer") {
                Some(answer) => Ok(answer.clone()),
                None => Err(Refusal { code: text(command, "code").into(), retry_after: count(command, "retryAfter") }),
            };
            done = courier.answered(store, trust, count(command, "id"), answer, now);
            Value::Null
        }
        "trusted" => {
            done = courier.trusted(store, trust, &partner()?);
            Value::Null
        }
        "step" => Value::Null,
        // the player
        "found" => {
            let (chat, wish) = courier.found(store, info(command))?;
            json!({"uuid": name(&chat), "wish": wish})
        }
        "edit" => {
            let chat = partner()?;
            json!({"wish": wish(courier, store, &chat, command)?})
        }
        "write" => {
            let partner = partner()?;
            let content = content(store, command)?;
            let files = match &content {
                Content::Delete { target } => store.only_here(&partner, target)?,
                _ => vec![],
            };
            let id = store.write(&partner, content)?;
            courier.drop_files(files);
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
