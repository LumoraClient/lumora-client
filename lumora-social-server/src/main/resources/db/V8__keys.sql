-- schema version 8: identities, devices and their keys. Only additions, and nothing here holds a private key. A server of
-- version 7 still runs on it: it only does not know these tables, and deleting an account takes them along.

-- the devices of an account as its identity signed them, see DeviceList; generation counts the identities of the account
CREATE TABLE user_identities (
    uuid           CHAR(32) PRIMARY KEY REFERENCES users (uuid) ON DELETE CASCADE,
    public_key     BYTEA    NOT NULL CHECK (octet_length(public_key) = 32),
    generation     BIGINT   NOT NULL CHECK (generation > 0),
    since          BIGINT   NOT NULL,
    list_number    BIGINT   NOT NULL CHECK (list_number > 0),
    list           BYTEA    NOT NULL CHECK (octet_length(list) <= 8192),
    list_signature BYTEA    NOT NULL CHECK (octet_length(list_signature) = 64)
);

-- an identity that is to replace the one above, once no device of the old one refused it in time
CREATE TABLE identity_resets (
    uuid           CHAR(32)    PRIMARY KEY REFERENCES user_identities (uuid) ON DELETE CASCADE,
    list           BYTEA       NOT NULL CHECK (octet_length(list) <= 8192),
    list_signature BYTEA       NOT NULL CHECK (octet_length(list_signature) = 64),
    name           VARCHAR(32) NOT NULL,
    requested      BIGINT      NOT NULL,
    due            BIGINT      NOT NULL
);

-- id is made from the key; revoked ones stay, so that their keys never count again. last_active: the beginning of the day
CREATE TABLE user_devices (
    id             CHAR(32)    PRIMARY KEY,
    uuid           CHAR(32)    NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    pc             CHAR(32)    NOT NULL,
    kind           VARCHAR(8)  NOT NULL CHECK (kind IN ('launcher', 'game')),
    name           VARCHAR(32) NOT NULL,
    public_key     BYTEA       NOT NULL UNIQUE CHECK (octet_length(public_key) = 32),
    state          VARCHAR(8)  NOT NULL CHECK (state IN ('active', 'revoked')),
    since          BIGINT      NOT NULL,
    last_active    BIGINT      NOT NULL,
    revoked        BIGINT,
    CHECK ((state = 'revoked') = (revoked IS NOT NULL))
);
CREATE INDEX user_devices_uuid ON user_devices (uuid);

-- a new PC that asks to be let in; one for each account
CREATE TABLE device_requests (
    uuid           CHAR(32)    PRIMARY KEY REFERENCES users (uuid) ON DELETE CASCADE,
    pc             CHAR(32)    NOT NULL,
    name           VARCHAR(32) NOT NULL,
    launcher_key   BYTEA       NOT NULL CHECK (octet_length(launcher_key) = 32),
    game_key       BYTEA       NOT NULL CHECK (octet_length(game_key) = 32),
    nonce          BYTEA       NOT NULL CHECK (octet_length(nonce) = 32),
    expires        BIGINT      NOT NULL
);

-- issued: given to somebody. Then only the hash stays, so that the same package is never taken and given out again
CREATE TABLE key_packages (
    id             BIGSERIAL   PRIMARY KEY,
    device         CHAR(32)    NOT NULL REFERENCES user_devices (id) ON DELETE CASCADE,
    hash           BYTEA       NOT NULL UNIQUE CHECK (octet_length(hash) = 32),
    data           BYTEA       CHECK (octet_length(data) BETWEEN 1 AND 4096),
    last_resort    BOOLEAN     NOT NULL,
    created        BIGINT      NOT NULL,
    issued         BIGINT,
    CHECK ((issued IS NULL) = (data IS NOT NULL)),
    CHECK (NOT last_resort OR issued IS NULL)
);
CREATE INDEX key_packages_free ON key_packages (device, id) WHERE issued IS NULL AND NOT last_resort;
CREATE INDEX key_packages_issued ON key_packages (device, id) WHERE issued IS NOT NULL;
CREATE UNIQUE INDEX key_packages_last_resort ON key_packages (device) WHERE last_resort;
CREATE INDEX key_packages_created ON key_packages (created);

-- the identity, encrypted with the recovery key of the player, which the server never sees
CREATE TABLE recovery_blobs (
    uuid           CHAR(32) PRIMARY KEY REFERENCES user_identities (uuid) ON DELETE CASCADE,
    data           BYTEA    NOT NULL CHECK (octet_length(data) = 89),
    changed        BIGINT   NOT NULL
);
