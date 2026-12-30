//! What is inside a message, see `docs/social-e2ee/CHAT.md`. Only the devices of the two players ever see it.

use crate::wire::{random, Reader};
use crate::{Error, Result};

pub type MessageId = [u8; 16];

/// Characters of the longest text.
pub const MAX_TEXT: usize = 500;
/// The reactions there are: 1 to this.
pub const REACTIONS: u8 = 8;
const VERSION: u8 = 1;
/// Longer than anything we write; a newer version may need more.
pub(crate) const MAX_CONTENT: usize = 3500;

#[derive(Clone, PartialEq, Eq)]
pub enum Content {
    Text { text: String, quote: Option<MessageId>, forwarded: bool },
    Edit { target: MessageId, text: String },
    Delete { target: MessageId },
    /// 0 takes it back.
    Reaction { target: MessageId, code: u8 },
    Pin { target: MessageId, on: bool },
    /// Everything up to this message.
    Read { target: MessageId },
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
            *text = clean(text)?;
        }
        match self {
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
            Content::Text { text, quote, forwarded } => {
                out.push(u8::from(*forwarded));
                out.extend_from_slice(&quote.unwrap_or_default());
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
                let forwarded = flag(&mut reader)?;
                let quote = Some(reader.take()?).filter(|quote| *quote != [0; 16]);
                Content::Text { text: text(&mut reader)?, quote, forwarded }
            }
            2 => Content::Edit { target: reader.take()?, text: text(&mut reader)? },
            3 => Content::Delete { target: reader.take()? },
            4 => Content::Reaction { target: reader.take()?, code: reader.u8()? },
            5 => Content::Pin { target: reader.take()?, on: flag(&mut reader)? },
            6 => Content::Read { target: reader.take()? },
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

fn flag(reader: &mut Reader) -> Result<bool> {
    match reader.u8()? {
        0 => Ok(false),
        1 => Ok(true),
        _ => Err(Error::Invalid),
    }
}

fn text(reader: &mut Reader) -> Result<String> {
    let n = usize::from(u16::from_be_bytes(reader.take()?));
    let (text, rest) = reader.0.split_at_checked(n).ok_or(Error::Invalid)?;
    reader.0 = rest;
    Ok(std::str::from_utf8(text).map_err(|_| Error::Invalid)?.to_owned())
}

/// The same rules as `Rules.clean` in Java. They count on both sides: whoever sends may use another program.
fn clean(text: &str) -> Result<String> {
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
    if out.is_empty() || out.chars().count() > MAX_TEXT { Err(Error::Invalid) } else { Ok(out.to_owned()) }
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
