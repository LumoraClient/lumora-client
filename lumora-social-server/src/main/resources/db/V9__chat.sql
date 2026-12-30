-- schema version 9: encrypted direct chats. Only additions: a server of version 8 still runs on it, it does not know these
-- tables, and deleting an account takes them along. Nothing here can be read without the keys on the devices of the players.

-- the group of a direct chat (conv as in "conversations", which is for the old chat only); epoch counts its commits
CREATE TABLE mls_groups (
    conv           VARCHAR(80) PRIMARY KEY,
    user_a         CHAR(32)    NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    user_b         CHAR(32)    NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    group_id       BYTEA       NOT NULL CHECK (octet_length(group_id) = 32),
    epoch          BIGINT      NOT NULL CHECK (epoch > 0),
    CHECK (user_a < user_b)
);
CREATE INDEX mls_groups_user_a ON mls_groups (user_a);
CREATE INDEX mls_groups_user_b ON mls_groups (user_b);

-- the devices in the group; lost: it cannot read it any more and gets nothing, the next commit removes it
CREATE TABLE mls_members (
    conv           VARCHAR(80) NOT NULL REFERENCES mls_groups (conv) ON DELETE CASCADE,
    device         CHAR(32)    NOT NULL REFERENCES user_devices (id) ON DELETE CASCADE,
    lost           BOOLEAN     NOT NULL,
    PRIMARY KEY (conv, device)
);
CREATE INDEX mls_members_device ON mls_members (device);

-- encrypted messages, commits and welcomes until every device they are for has them, 30 days at most
CREATE TABLE mls_entries (
    n              BIGINT      PRIMARY KEY,
    conv           VARCHAR(80) NOT NULL REFERENCES mls_groups (conv) ON DELETE CASCADE,
    sender         CHAR(32)    NOT NULL,
    group_id       BYTEA       NOT NULL CHECK (octet_length(group_id) = 32),
    epoch          BIGINT      NOT NULL,
    kind           VARCHAR(8)  NOT NULL CHECK (kind IN ('message', 'commit', 'welcome')),
    id             BYTEA       NOT NULL CHECK (octet_length(id) = 16),
    at             BIGINT      NOT NULL,
    data           BYTEA       NOT NULL CHECK (octet_length(data) BETWEEN 1 AND 32768)
);
CREATE INDEX mls_entries_conv ON mls_entries (conv);
CREATE INDEX mls_entries_at ON mls_entries (at);

CREATE TABLE mls_deliveries (
    device         CHAR(32)    NOT NULL REFERENCES user_devices (id) ON DELETE CASCADE,
    n              BIGINT      NOT NULL REFERENCES mls_entries (n) ON DELETE CASCADE,
    PRIMARY KEY (device, n)
);
CREATE INDEX mls_deliveries_n ON mls_deliveries (n);

-- the highest number given to an entry
INSERT INTO counters (name, value) VALUES ('last_entry', 0) ON CONFLICT (name) DO NOTHING;

ALTER TABLE conversation_members ADD COLUMN archived BOOLEAN NOT NULL DEFAULT FALSE;

-- messages the reporter chose to show, as JSON. Nobody can prove that they were written like this
ALTER TABLE user_reports ADD COLUMN messages TEXT;
