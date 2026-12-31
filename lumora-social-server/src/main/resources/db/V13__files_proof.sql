-- schema version 13: files of encrypted messages, and what proves a reported message. Only additions: a server up to version
-- 12 still runs on it.

-- encrypted files in <data>/files; nothing here says what they are or who may open them. No owner: the account is gone and a
-- report still needs the file. held: part of a report, so the player cannot delete it any more
CREATE TABLE chat_files (
    id             CHAR(32)    PRIMARY KEY,
    owner          CHAR(32)    REFERENCES users (uuid) ON DELETE SET NULL,
    size           BIGINT      NOT NULL CHECK (size > 0),
    hash           BYTEA       NOT NULL CHECK (octet_length(hash) = 32),
    created        BIGINT      NOT NULL,
    expires        BIGINT      NOT NULL,
    held           BOOLEAN     NOT NULL
);
CREATE INDEX chat_files_owner ON chat_files (owner);

-- of a message: the value its sender fixed it with, and what the server made of it
ALTER TABLE mls_entries ADD COLUMN proof BYTEA CHECK (octet_length(proof) = 64);

-- random keys the server made for itself
CREATE TABLE server_keys (
    name           VARCHAR(40) PRIMARY KEY,
    value          BYTEA       NOT NULL
);
