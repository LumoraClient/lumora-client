//! What is inside a message, see `docs/social-e2ee/CHAT.md` and `GROUPS.md`. Only the devices of the players in the chat ever
//! see it.

use crate::roster::{ChatId, Info};
use crate::wire::{random, Reader};
use crate::{Account, Error, Result};

pub type MessageId = [u8; 16];

/// Characters of the longest text.
pub const MAX_TEXT: usize = 500;
/// Players that can be mentioned in one message.
pub const MAX_MENTIONS: usize = 20;
/// The reactions there are: 1 to this.
pub const REACTIONS: u8 = 8;
const VERSION: u8 = 1;
/// Longer than anything we write; a newer version may need more.
pub(crate) const MAX_CONTENT: usize = 3500;

#[derive(Clone, PartialEq, Eq)]
pub enum Content {
    Text { text: String, quote: Option<MessageId>, forwarded: bool, mentions: Vec<Account> },
    Edit { target: MessageId, text: String },
    Delete { target: MessageId },
    /// 0 takes it back.
    Reaction { target: MessageId, code: u8 },
    Pin { target: MessageId, on: bool },
    /// Everything up to this message.
    Read { target: MessageId },
    /// Into a group, from one friend to another; the server only knows that there is an invitation.
    Invite { chat: ChatId, name: String },
}

pub(crate) enum Parsed {
    Known(MessageId, Content),
    /// Something the player should know of, written by a newer build.
    Newer,
    Ignored,
}

impl Content {
    /// Cleans the text; `Invalid` if nothing of it is left or if it is too long.
    pub(crate) fn checked(mut self) -> Result<Self> {
        if let Content::Text { text, .. } | Content::Edit { text, .. } = &mut self {
            *text = clean(text, MAX_TEXT)?;
        }
        match self {
            Content::Text { ref mentions, .. } if mentions.len() > MAX_MENTIONS => Err(Error::Invalid),
            Content::Reaction { code, .. } if code > REACTIONS => Err(Error::Invalid),
            _ => Ok(self),
        }
    }

    pub(crate) fn bytes(&self, id: &MessageId) -> Result<Vec<u8>> {
        let kind = match self {
            Content::Text { .. } => 1,
            Content::Edit { .. } => 2,
            Content::Delete { .. } => 3,
            Content::Reaction { .. } => 4,
            Content::Pin { .. } => 5,
            Content::Read { .. } => 6,
            Content::Invite { .. } => 7,
        };
        let mut out = vec![VERSION, kind];
        out.extend_from_slice(id);
        // for message franking later on: random from the first message, so that it says nothing
        out.extend_from_slice(&random::<32>()?);
        let long = |out: &mut Vec<u8>, text: &str| {
            out.extend_from_slice(&(text.len() as u16).to_be_bytes());
            out.extend_from_slice(text.as_bytes());
        };
        match self {
            Content::Text { text, quote, forwarded, mentions } => {
                out.push(u8::from(*forwarded));
                out.extend_from_slice(&quote.unwrap_or_default());
                out.push(mentions.len() as u8);
                mentions.iter().for_each(|account| out.extend_from_slice(account));
                long(&mut out, text);
            }
            Content::Edit { target, text } => {
                out.extend_from_slice(target);
                long(&mut out, text);
            }
            Content::Delete { target } | Content::Read { target } => out.extend_from_slice(target),
            Content::Reaction { target, code } => {
                out.extend_from_slice(target);
                out.push(*code);
            }
            Content::Pin { target, on } => {
                out.extend_from_slice(target);
                out.push(u8::from(*on));
            }
            Content::Invite { chat, name } => {
                out.extend_from_slice(chat);
                long(&mut out, name);
            }
        }
        Ok(out)
    }

    pub(crate) fn parse(bytes: &[u8]) -> Result<Parsed> {
        if bytes.len() > MAX_CONTENT {
            return Err(Error::Invalid);
        }
        let mut reader = Reader(bytes);
        if reader.u8()? != VERSION {
            return Ok(Parsed::Newer);
        }
        let kind = reader.u8()?;
        let id = reader.take()?;
        reader.take::<32>()?;
        let content = match kind {
            1 => {
                let forwarded = reader.flag()?;
                let quote = Some(reader.take()?).filter(|quote| *quote != [0; 16]);
                let mentions = (0..reader.u8()?).map(|_| reader.take()).collect::<Result<_>>()?;
                Content::Text { text: text(&mut reader)?, quote, forwarded, mentions }
            }
            2 => Content::Edit { target: reader.take()?, text: text(&mut reader)? },
            3 => Content::Delete { target: reader.take()? },
            4 => Content::Reaction { target: reader.take()?, code: reader.u8()? },
            5 => Content::Pin { target: reader.take()?, on: reader.flag()? },
            6 => Content::Read { target: reader.take()? },
            7 => {
                let chat = reader.take()?;
                let name = text(&mut reader)?;
                if line(&name, Info::MAX_NAME)? != name {
                    return Err(Error::Invalid);
                }
                Content::Invite { chat, name }
            }
            128.. => return Ok(Parsed::Ignored),
            _ => return Ok(Parsed::Newer),
        };
        reader.end()?;
        // a reaction we do not know is one of a newer build
        match content.checked() {
            Err(_) if kind == 4 => Ok(Parsed::Ignored),
            content => Ok(Parsed::Known(id, content?)),
        }
    }
}

fn text(reader: &mut Reader) -> Result<String> {
    let n = usize::from(u16::from_be_bytes(reader.take()?));
    reader.text(n)
}

/// The same as [`clean`] for something that has only one line.
pub(crate) fn line(text: &str, max: usize) -> Result<String> {
    clean(&text.replace('\n', " "), max)
}

/// The same rules as `Rules.clean` in Java. They count on both sides: whoever sends may use another program.
pub(crate) fn clean(text: &str, max: usize) -> Result<String> {
    let mut out = String::with_capacity(text.len());
    let mut chars = text.chars();
    let mut space = false;
    while let Some(c) = chars.next() {
        if c == '\u{a7}' {
            // a colour code of Minecraft
            chars.next();
        } else if c == '\n' {
            out.truncate(out.trim_end_matches(' ').len());
            if !out.ends_with("\n\n") {
                out.push('\n');
            }
            space = false;
        } else if c.is_whitespace() {
            space = true;
        } else if !invisible(c) {
            if space && !out.is_empty() && !out.ends_with('\n') {
                out.push(' ');
            }
            space = false;
            out.push(c);
        }
    }
    let out = out.trim();
    if out.is_empty() || out.chars().count() > max { Err(Error::Invalid) } else { Ok(out.to_owned()) }
}

/// Control and format characters, also those that turn the direction of the text around, and private ones.
fn invisible(c: char) -> bool {
    c.is_control()
        || matches!(c,
            '\u{ad}' | '\u{600}'..='\u{605}' | '\u{61c}' | '\u{6dd}' | '\u{70f}' | '\u{890}'..='\u{891}' | '\u{8e2}' | '\u{180e}'
            | '\u{200b}'..='\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2060}'..='\u{206f}' | '\u{e000}'..='\u{f8ff}' | '\u{feff}'
            | '\u{fff0}'..='\u{fffb}' | '\u{110bd}' | '\u{110cd}' | '\u{13430}'..='\u{1343f}' | '\u{1bca0}'..='\u{1bca3}'
            | '\u{1d173}'..='\u{1d17a}' | '\u{e0000}'..='\u{e0fff}' | '\u{f0000}'..)
}
