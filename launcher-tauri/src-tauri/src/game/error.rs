//! Errors of the game start: a language key with its arguments, or a technical detail shown with "play.failed".

use std::fmt;

#[derive(Debug, Clone)]
pub struct GameError {
    pub key: &'static str,
    pub args: Vec<String>,
}

pub type GResult<T> = Result<T, GameError>;

impl GameError {
    pub fn new(key: &'static str, args: &[&dyn ToString]) -> Self {
        Self { key, args: args.iter().map(|a| a.to_string()).collect() }
    }

    /// A message shown as it is (already readable, e.g. "HTTP 404 from api.modrinth.com"); the UI puts it into context.
    pub fn plain(detail: impl Into<String>) -> Self {
        Self { key: "error.plain", args: vec![detail.into()] }
    }

    /// A technical failure (network, file system, unexpected data); the UI shows it under "Start fehlgeschlagen".
    pub fn tech(detail: impl Into<String>) -> Self {
        Self { key: "play.failed_details", args: vec![crate::i18n::t("play.failed", &[]), detail.into()] }
    }
}

impl fmt::Display for GameError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", crate::i18n::t(self.key, &self.args.iter().map(String::as_str).collect::<Vec<_>>()))
    }
}

impl From<std::io::Error> for GameError {
    fn from(e: std::io::Error) -> Self {
        Self::tech(e.to_string())
    }
}

impl From<serde_json::Error> for GameError {
    fn from(e: serde_json::Error) -> Self {
        Self::tech(format!("JSON: {e}"))
    }
}

/// `Err(GameError::tech(format!(..)))`
macro_rules! bail {
    ($($arg:tt)*) => {
        return Err($crate::game::error::GameError::tech(format!($($arg)*)))
    };
}
pub(crate) use bail;
