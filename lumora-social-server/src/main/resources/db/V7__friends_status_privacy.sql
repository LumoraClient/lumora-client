-- schema version 7: privacy, sorting of friends, status texts, requests that end, reports. Only additions: a server of
-- version 6 still runs on it, so every new column has a default and no old one means something else.

ALTER TABLE users ADD COLUMN last_visible BIGINT NOT NULL DEFAULT 0;
-- folder ids are never given twice: other computers of the player may still know the name of a deleted one
ALTER TABLE users ADD COLUMN next_folder INTEGER NOT NULL DEFAULT 1;
UPDATE users u SET last_visible = last_seen
    WHERE NOT EXISTS (SELECT 1 FROM user_settings s WHERE s.uuid = u.uuid AND s.presence_mode = 'invisible');

-- NULL: made by an older server. All old ones end at the same moment, which costs little: only players who are online are told.
ALTER TABLE friend_requests ADD COLUMN expires BIGINT;
UPDATE friend_requests SET expires = CAST(EXTRACT(EPOCH FROM now()) * 1000 AS BIGINT) + 604800000;

-- how long somebody may not ask again after a refusal
CREATE TABLE friend_request_cooldowns (
    from_uuid   CHAR(32) NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    to_uuid     CHAR(32) NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    until       BIGINT   NOT NULL,
    PRIMARY KEY (from_uuid, to_uuid)
);
CREATE INDEX friend_request_cooldowns_to ON friend_request_cooldowns (to_uuid);

-- how a player sorted a friend; notes, tags and names of folders never come here
CREATE TABLE friend_meta (
    owner       CHAR(32) NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    friend      CHAR(32) NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    favorite    BOOLEAN  NOT NULL,
    pinned      BOOLEAN  NOT NULL,
    position    INTEGER  NOT NULL,
    color       INTEGER  NOT NULL,
    PRIMARY KEY (owner, friend)
);
CREATE INDEX friend_meta_friend ON friend_meta (friend);

CREATE TABLE friend_folders (
    owner       CHAR(32)    NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    id          INTEGER     NOT NULL,
    position    INTEGER     NOT NULL,
    color       INTEGER     NOT NULL,
    icon        VARCHAR(24) NOT NULL,
    PRIMARY KEY (owner, id)
);

CREATE TABLE friend_folder_members (
    owner       CHAR(32) NOT NULL,
    friend      CHAR(32) NOT NULL,
    folder      INTEGER  NOT NULL,
    PRIMARY KEY (owner, friend, folder),
    FOREIGN KEY (owner, friend) REFERENCES friend_meta (owner, friend) ON DELETE CASCADE,
    FOREIGN KEY (owner, folder) REFERENCES friend_folders (owner, id) ON DELETE CASCADE
);
CREATE INDEX friend_folder_members_folder ON friend_folder_members (owner, folder);

-- only what differs from the standard; who may send requests stays in user_settings.request_policy
CREATE TABLE user_privacy (
    uuid        CHAR(32)    NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    key         VARCHAR(24) NOT NULL,
    level       VARCHAR(24) NOT NULL,
    PRIMARY KEY (uuid, key)
);
-- until now everybody could invite everybody to a party; the standard for new accounts is "friends"
INSERT INTO user_privacy (uuid, key, level) SELECT uuid, 'party', 'everyone' FROM users;

CREATE TABLE user_privacy_exceptions (
    uuid        CHAR(32)    NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    player      CHAR(32)    NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    key         VARCHAR(24) NOT NULL,
    allowed     BOOLEAN     NOT NULL,
    PRIMARY KEY (uuid, player, key)
);
CREATE INDEX user_privacy_exceptions_player ON user_privacy_exceptions (player);

-- shown_*: what others see while the player is invisible, which is what they saw before
CREATE TABLE user_status (
    uuid        CHAR(32)     PRIMARY KEY REFERENCES users (uuid) ON DELETE CASCADE,
    text        VARCHAR(80)  NOT NULL,
    emoji       VARCHAR(40)  NOT NULL,
    until       BIGINT       NOT NULL,
    shown_text  VARCHAR(80)  NOT NULL,
    shown_emoji VARCHAR(40)  NOT NULL,
    shown_until BIGINT       NOT NULL
);

-- how far others still see a player having read who became invisible, -1 if it is the real mark or one for each viewer
ALTER TABLE conversation_members ADD COLUMN shown_read BIGINT NOT NULL DEFAULT -1;
-- the same for a single viewer who may not see that this player is there
CREATE TABLE conversation_shown_reads (
    conv        VARCHAR(80) NOT NULL,
    uuid        CHAR(32)    NOT NULL,
    viewer      CHAR(32)    NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    shown       BIGINT      NOT NULL,
    PRIMARY KEY (conv, uuid, viewer),
    FOREIGN KEY (conv, uuid) REFERENCES conversation_members (conv, uuid) ON DELETE CASCADE
);
CREATE INDEX conversation_shown_reads_viewer ON conversation_shown_reads (viewer);

-- an open report outlives the account of the reporter
CREATE TABLE user_reports (
    id          BIGINT        PRIMARY KEY,
    reporter    CHAR(32)      REFERENCES users (uuid) ON DELETE SET NULL,
    target      CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    reason      VARCHAR(16)   NOT NULL CHECK (reason IN ('spam', 'insult', 'cheating', 'name', 'skin', 'other')),
    text        VARCHAR(1000) NOT NULL,
    created     BIGINT        NOT NULL,
    status      VARCHAR(8)    NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'closed')),
    closed      BIGINT,
    closed_by   CHAR(32)      REFERENCES users (uuid) ON DELETE SET NULL,
    note        VARCHAR(500)  NOT NULL DEFAULT ''
);
CREATE INDEX user_reports_status ON user_reports (status, id DESC);
CREATE INDEX user_reports_reporter ON user_reports (reporter);
CREATE INDEX user_reports_target ON user_reports (target);
CREATE INDEX user_reports_closed_by ON user_reports (closed_by);
INSERT INTO counters (name, value) VALUES ('next_report_id', 1);

-- deleting and exporting an account look for all messages of one sender
CREATE INDEX messages_sender ON messages (sender);
