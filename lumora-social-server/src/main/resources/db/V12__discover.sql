-- schema version 12: interests, follows, activities, suggestions and what friends share. Only additions: a server up to
-- version 11 still runs on it.

-- known words from a list, separated by commas
ALTER TABLE user_profiles ADD COLUMN interests VARCHAR(160) NOT NULL DEFAULT '';

-- what a player switched on; none for an account that left everything off
-- feed: kinds of activities, separated by commas
CREATE TABLE user_discover (
    uuid        CHAR(32)      PRIMARY KEY REFERENCES users (uuid) ON DELETE CASCADE,
    feed        VARCHAR(120)  NOT NULL,
    levels      BOOLEAN       NOT NULL,
    history     BOOLEAN       NOT NULL
);

CREATE TABLE follows (
    uuid        CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    player      CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    since       BIGINT        NOT NULL,
    PRIMARY KEY (uuid, player)
);
CREATE INDEX follows_player ON follows (player);

-- players somebody does not want to be suggested any more
CREATE TABLE discover_hidden (
    uuid        CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    player      CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    created     BIGINT        NOT NULL,
    PRIMARY KEY (uuid, player)
);
CREATE INDEX discover_hidden_player ON discover_hidden (player);

-- for 14 days, only of kinds the player switched on, and never of a time spent invisible.
-- id: the time in milliseconds, different for all of an account
CREATE TABLE activities (
    uuid         CHAR(32)     NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    id           BIGINT       NOT NULL,
    kind         VARCHAR(16)  NOT NULL,
    detail       VARCHAR(80)  NOT NULL,
    friends_only BOOLEAN      NOT NULL,
    PRIMARY KEY (uuid, id)
);

-- cosmetics that are not new any more, only for players who share that activity
CREATE TABLE worn_cosmetics (
    uuid        CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    cosmetic    VARCHAR(64)   NOT NULL,
    PRIMARY KEY (uuid, cosmetic)
);

-- servers two friends were on together, only while both want that to be kept; the smaller uuid first
CREATE TABLE friend_servers (
    user_a      CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    user_b      CHAR(32)      NOT NULL REFERENCES users (uuid) ON DELETE CASCADE,
    address     VARCHAR(80)   NOT NULL,
    minutes     BIGINT        NOT NULL,
    first_met   BIGINT        NOT NULL,
    PRIMARY KEY (user_a, user_b, address),
    CHECK (user_a < user_b)
);
CREATE INDEX friend_servers_b ON friend_servers (user_b);
