-- schema version 10: encrypted groups. Only additions and wider limits: a server up to version 8 still runs on it. One of
-- version 9 does as long as there is no encrypted group. Names, texts and keys are not here: the devices have them.

-- owner: NULL after the owner left, until the members have settled who follows
CREATE TABLE chat_groups (
    id             CHAR(32)    PRIMARY KEY,
    owner          CHAR(32)    REFERENCES users (uuid) ON DELETE SET NULL,
    created        BIGINT      NOT NULL
);

-- what the server has to enforce; how a role is called it does not know
CREATE TABLE chat_group_roles (
    group_id       CHAR(32)    NOT NULL REFERENCES chat_groups (id) ON DELETE CASCADE,
    role           SMALLINT    NOT NULL CHECK (role BETWEEN 0 AND 255),
    rights         SMALLINT    NOT NULL CHECK (rights BETWEEN 0 AND 127),
    PRIMARY KEY (group_id, role)
);

-- link, proof: of somebody who came with a link, for the device that lets the player in
CREATE TABLE chat_group_members (
    group_id       CHAR(32)    NOT NULL REFERENCES chat_groups (id) ON DELETE CASCADE,
    uuid           CHAR(32)    NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    role           SMALLINT    NOT NULL,
    joined         BIGINT      NOT NULL,
    link           CHAR(32),
    proof          BYTEA       CHECK (octet_length(proof) = 64),
    position       INTEGER     NOT NULL,
    PRIMARY KEY (group_id, uuid)
);
CREATE INDEX chat_group_members_uuid ON chat_group_members (uuid);

CREATE TABLE chat_group_invites (
    group_id       CHAR(32)    NOT NULL REFERENCES chat_groups (id) ON DELETE CASCADE,
    uuid           CHAR(32)    NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    invited_by     CHAR(32)    REFERENCES users (uuid) ON DELETE SET NULL,
    role           SMALLINT    NOT NULL,
    until          BIGINT      NOT NULL,
    position       INTEGER     NOT NULL,
    PRIMARY KEY (group_id, uuid)
);
CREATE INDEX chat_group_invites_uuid ON chat_group_invites (uuid);

-- id: a hash of something that is made from the code; data: what somebody with the code sees, encrypted with another part of it
CREATE TABLE chat_group_links (
    id             CHAR(32)    PRIMARY KEY,
    group_id       CHAR(32)    NOT NULL REFERENCES chat_groups (id) ON DELETE CASCADE,
    made_by        CHAR(32)    REFERENCES users (uuid) ON DELETE SET NULL,
    data           BYTEA       NOT NULL CHECK (octet_length(data) BETWEEN 1 AND 2048),
    uses           INTEGER     NOT NULL,
    used           INTEGER     NOT NULL,
    until          BIGINT      NOT NULL
);
CREATE INDEX chat_group_links_group ON chat_group_links (group_id);

-- the chat of a group has no two players
ALTER TABLE mls_groups ALTER COLUMN user_a DROP NOT NULL;
ALTER TABLE mls_groups ALTER COLUMN user_b DROP NOT NULL;
ALTER TABLE mls_groups ADD COLUMN chat_group CHAR(32) REFERENCES chat_groups (id) ON DELETE CASCADE;
ALTER TABLE mls_groups ADD CONSTRAINT mls_groups_kind
    CHECK ((user_a IS NULL) = (user_b IS NULL) AND (user_a IS NULL) <> (chat_group IS NULL));
CREATE INDEX mls_groups_chat_group ON mls_groups (chat_group);

-- a device of a deleted account stays in a group until the others have taken it out: before that nobody may write there
ALTER TABLE mls_members DROP CONSTRAINT mls_members_device_fkey;

-- whoever comes into a large group gets the keys of all others at once
ALTER TABLE mls_entries DROP CONSTRAINT mls_entries_data_check;
ALTER TABLE mls_entries ADD CONSTRAINT mls_entries_data_check CHECK (octet_length(data) BETWEEN 1 AND 262144);
