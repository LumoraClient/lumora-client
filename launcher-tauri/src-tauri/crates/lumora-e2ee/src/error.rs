use std::fmt;

/// Fixed reasons without any content: they end up in logs and in the game.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Error {
    /// No encryption here: SQLCipher is missing or does not work as expected.
    Unavailable,
    /// Another process has the database open.
    Locked,
    /// Written by a newer build.
    Newer,
    /// Damaged, or the wrong key: SQLCipher cannot tell them apart.
    Corrupt,
    /// The input does not have exactly the expected form, or a signature is wrong.
    Invalid,
    /// Not known or not accepted by the player.
    NotTrusted,
    Io,
}

pub type Result<T> = std::result::Result<T, Error>;

impl Error {
    /// The code the game and the launcher show a text for.
    pub fn code(self) -> &'static str {
        match self {
            Error::Unavailable => "unavailable",
            Error::Locked => "locked",
            Error::Newer => "newer",
            Error::Corrupt => "corrupt",
            Error::Invalid => "invalid",
            Error::NotTrusted => "not_trusted",
            Error::Io => "io",
        }
    }
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.code())
    }
}

impl std::error::Error for Error {}

// the original may contain SQL or values: only its kind goes on
impl From<rusqlite::Error> for Error {
    fn from(error: rusqlite::Error) -> Self {
        use rusqlite::ErrorCode;
        match error {
            rusqlite::Error::FromSqlConversionFailure(..)
            | rusqlite::Error::IntegralValueOutOfRange(..)
            | rusqlite::Error::InvalidColumnType(..)
            | rusqlite::Error::QueryReturnedNoRows
            // a table is missing
            | rusqlite::Error::SqlInputError { .. } => Error::Corrupt,
            other => match other.sqlite_error_code() {
                Some(ErrorCode::DatabaseBusy | ErrorCode::DatabaseLocked) => Error::Locked,
                // SQLCipher reports a page that fails its check as a general error; our own SQL is always correct
                Some(ErrorCode::DatabaseCorrupt | ErrorCode::NotADatabase | ErrorCode::Unknown) => Error::Corrupt,
                _ => Error::Io,
            },
        }
    }
}

impl From<std::io::Error> for Error {
    fn from(_: std::io::Error) -> Self {
        Error::Io
    }
}
