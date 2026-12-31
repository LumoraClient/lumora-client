//! The format of a message, without any database.

use super::*;
use crate::content::Parsed;

const ID: MessageId = [7; 16];

fn read(bytes: &[u8]) -> Option<(MessageId, Content)> {
    match Content::parse(bytes) {
        Ok(Parsed::Known(id, content)) => Some((id, content)),
        _ => None,
    }
}

#[test]
fn everything_comes_back() {
    let longest = "\u{1f600}".repeat(MAX_TEXT);
    for content in [
        Content::Text(Text { text: "Hallo\n\nWelt".into(), ..Text::default() }),
        Content::Text(Text { text: longest.clone(), quote: Some([1; 16]), forwarded: true, mentions: vec![], ..Text::default() }),
        Content::Text(Text { text: longest.clone(), quote: None, forwarded: false, mentions: (0..MAX_MENTIONS as u8).map(|n| [n; 16]).collect(), ..Text::default() }),
        Content::Invite { chat: [8; 16], name: "Die Bauleute".into() },
        Content::Edit { target: [2; 16], text: longest },
        Content::Delete { target: [3; 16] },
        Content::Reaction { target: [4; 16], code: 0 },
        Content::Reaction { target: [4; 16], code: REACTIONS },
        Content::Pin { target: [5; 16], on: true },
        Content::Pin { target: [5; 16], on: false },
        Content::Read { target: [6; 16] },
    ] {
        let bytes = content.bytes(&ID).unwrap();
        assert!(bytes.len() < 2100 + MAX_MENTIONS * 16);
        assert!(read(&bytes) == Some((ID, content)));
        // not one byte more or less
        assert!(Content::parse(&bytes[..bytes.len() - 1]).is_err());
        assert!(Content::parse(&[&bytes[..], &[0]].concat()).is_err());
    }
}

#[test]
fn newer_builds() {
    let mut bytes = Content::Delete { target: [3; 16] }.bytes(&ID).unwrap();
    bytes[1] = 8;
    assert!(matches!(Content::parse(&bytes), Ok(Parsed::Newer)));
    bytes[1] = 128;
    assert!(matches!(Content::parse(&bytes), Ok(Parsed::Ignored)));
    bytes[0] = 2;
    assert!(matches!(Content::parse(&bytes), Ok(Parsed::Newer)));
    let mut reaction = Content::Reaction { target: [4; 16], code: 1 }.bytes(&ID).unwrap();
    *reaction.last_mut().unwrap() = REACTIONS + 1;
    assert!(matches!(Content::parse(&reaction), Ok(Parsed::Ignored)));
    assert!(Content::parse(&[]).is_err());
}

/// The same results as `Rules.clean` in Java.
#[test]
fn texts_are_clean() {
    let clean = |text: &str| match (Content::Text(Text { text: text.into(), ..Text::default() })).checked() {
        Ok(Content::Text(Text { text, .. })) => Some(text),
        _ => None,
    };
    for (dirty, expected) in [
        ("  a \t b  ", "a b"),
        ("a\n\n\n\nb", "a\n\nb"),
        ("a  \nb", "a\nb"),
        ("§4rot§", "rot"),
        ("a\u{202e}b\u{200d}c\u{0}d\u{7f}", "abcd"),
        ("\u{a0}\u{2003}x\u{3000}y", "x y"),
        ("\r\nx\r\n", "x"),
    ] {
        assert_eq!(clean(dirty).as_deref(), Some(expected), "{dirty:?}");
    }
    for nothing in ["", " \n ", "§a", "\u{200b}"] {
        assert_eq!(clean(nothing), None);
    }
    assert!(clean(&"x".repeat(MAX_TEXT)).is_some() && clean(&"x".repeat(MAX_TEXT + 1)).is_none());
}

/// The server (`FrankingTest` in Java) comes to the same one.
#[test]
fn the_value_of_a_proof() {
    let content: Vec<u8> = (0..100).collect();
    let value = crate::frank::commitment(&content).unwrap();
    assert_eq!(value.iter().map(|byte| format!("{byte:02x}")).collect::<String>(), "8a2df14bda4d482d1d3cd00fb62d935eead6dfe74c823463771f768b3f2bbf72");
    assert!(crate::frank::commitment(&content[..49]).is_err());
}
