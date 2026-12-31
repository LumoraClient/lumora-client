-- schema version 11: profiles, time in worlds and the history of notifications. Only additions: a server up to version 10
-- still runs on it.

-- what players write and choose; none for an account that left everything as it is.
-- old: what others go on seeing of a player who changed it while invisible; somebody who is offline could not have done that
CREATE TABLE user_profiles (
    uuid        CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    old         BOOLEAN       NOT NULL,
    about       VARCHAR(300)  NOT NULL DEFAULT '',
    color       INTEGER       NOT NULL DEFAULT 0,
    banner      VARCHAR(16)   NOT NULL DEFAULT 'plain',
    count_time  BOOLEAN       NOT NULL DEFAULT TRUE,
    PRIMARY KEY (uuid, old)
);

-- names at other services, never addresses
CREATE TABLE profile_links (
    uuid        CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    old         BOOLEAN       NOT NULL,
    service     VARCHAR(16)   NOT NULL,
    name        VARCHAR(40)   NOT NULL,
    position    INTEGER       NOT NULL,
    PRIMARY KEY (uuid, old, service)
);

-- favorite servers, chosen by hand
CREATE TABLE profile_servers (
    uuid        CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    old         BOOLEAN       NOT NULL,
    position    INTEGER       NOT NULL,
    address     VARCHAR(80)   NOT NULL,
    PRIMARY KEY (uuid, old, position)
);

-- minutes in worlds: all of them for the player, and without the time spent invisible for others
CREATE TABLE user_playtime (
    uuid                CHAR(32)  PRIMARY KEY REFERENCES users (uuid) ON DELETE CASCADE,
    total               BIGINT    NOT NULL,
    multiplayer         BIGINT    NOT NULL,
    sessions            INTEGER   NOT NULL,
    longest             BIGINT    NOT NULL,
    shown_total         BIGINT    NOT NULL,
    shown_multiplayer   BIGINT    NOT NULL,
    shown_sessions      INTEGER   NOT NULL,
    shown_longest       BIGINT    NOT NULL
);

-- minutes two friends saw each other on the same server; once for both, with the smaller uuid first
CREATE TABLE friend_playtime (
    user_a      CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    user_b      CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    minutes     BIGINT        NOT NULL,
    PRIMARY KEY (user_a, user_b),
    CHECK (user_a < user_b)
);
CREATE INDEX friend_playtime_b ON friend_playtime (user_b);

-- what happened, for 90 days. Never the text of a message, and nothing about when friends come and go.
-- id: the time in milliseconds, different for all entries of an account
CREATE TABLE notifications (
    uuid        CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    id          BIGINT        NOT NULL,
    kind        VARCHAR(24)   NOT NULL,
    player      CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    seen        BOOLEAN       NOT NULL,
    PRIMARY KEY (uuid, id)
);
CREATE INDEX notifications_player ON notifications (player);

-- a profile can be reported too
ALTER TABLE user_reports DROP CONSTRAINT user_reports_reason_check;
ALTER TABLE user_reports ADD CONSTRAINT user_reports_reason_check
    CHECK (reason IN ('spam', 'insult', 'cheating', 'name', 'skin', 'profile', 'other'));
