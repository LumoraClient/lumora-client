-- Lumora backend, schema version 2: Lumora's own roles, their permissions and the release service (docs/BUILD_UPDATES.md).

-- the old values were never used by any code; they get the closest new role
ALTER TABLE users DROP CONSTRAINT users_role_check;
UPDATE users SET role = 'team' WHERE role = 'moderator';
UPDATE users SET role = 'founder' WHERE role = 'admin';
ALTER TABLE users ADD CONSTRAINT users_role_check CHECK (role IN ('user', 'lac_plus', 'gremium', 'team', 'founder'));

-- the only place that says what a role may do
CREATE TABLE role_permissions (
    role        VARCHAR(16) NOT NULL CHECK (role IN ('user', 'lac_plus', 'gremium', 'team', 'founder')),
    permission  VARCHAR(64) NOT NULL,
    PRIMARY KEY (role, permission)
);
INSERT INTO role_permissions (role, permission) VALUES
    ('gremium', 'lumora.channel.snapshot.access'),
    ('team', 'lumora.channel.snapshot.access'),
    ('founder', 'lumora.channel.snapshot.access'),
    ('founder', 'lumora.release.upload'),
    ('founder', 'lumora.release.manage');

-- manifest, signature and files never change after registration; status and texts may
CREATE TABLE builds (
    channel             VARCHAR(16) NOT NULL CHECK (channel IN ('production', 'snapshot')),
    build_id            VARCHAR(40) NOT NULL,
    build_number        BIGINT      NOT NULL,
    version             VARCHAR(40) NOT NULL,
    commit_hash         VARCHAR(64) NOT NULL,
    created             VARCHAR(40) NOT NULL,
    data_schema_version INTEGER     NOT NULL,
    minecraft_versions  TEXT        NOT NULL,
    manifest            BYTEA       NOT NULL,
    signature           VARCHAR(200) NOT NULL,
    status              VARCHAR(16) NOT NULL
                        CHECK (status IN ('draft', 'active', 'deprecated', 'withdrawn', 'blocked', 'archived')),
    recommended         BOOLEAN     NOT NULL DEFAULT FALSE,
    description         TEXT        NOT NULL DEFAULT '',
    notes               TEXT        NOT NULL DEFAULT '',
    known_bugs          TEXT        NOT NULL DEFAULT '[]',
    registered          BIGINT      NOT NULL,
    PRIMARY KEY (channel, build_id),
    UNIQUE (channel, build_number)
);
CREATE UNIQUE INDEX builds_recommended ON builds (channel) WHERE recommended;

-- files on disk, once per content
CREATE TABLE release_files (
    sha256      CHAR(64)    PRIMARY KEY,
    size        BIGINT      NOT NULL,
    added       BIGINT      NOT NULL
);

CREATE TABLE build_files (
    channel     VARCHAR(16)  NOT NULL,
    build_id    VARCHAR(40)  NOT NULL,
    path        VARCHAR(200) NOT NULL,
    sha256      CHAR(64)     NOT NULL REFERENCES release_files (sha256),
    PRIMARY KEY (channel, build_id, path),
    FOREIGN KEY (channel, build_id) REFERENCES builds (channel, build_id)
);
CREATE INDEX build_files_sha256 ON build_files (sha256);

-- access for the build pipeline: only the hash of the token, one permission each
CREATE TABLE release_tokens (
    token_hash  CHAR(64)    PRIMARY KEY,
    name        VARCHAR(40) NOT NULL UNIQUE,
    permission  VARCHAR(64) NOT NULL,
    created     BIGINT      NOT NULL,
    expires     BIGINT      NOT NULL
);
