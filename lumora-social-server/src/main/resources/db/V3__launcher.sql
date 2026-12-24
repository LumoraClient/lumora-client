-- Lumora backend, schema version 3: versions of the launcher itself (docs/BUILD_UPDATES.md).

-- the signed list never changes once a version was released; status and notes may
CREATE TABLE launcher_releases (
    version     VARCHAR(40)  PRIMARY KEY,
    prerelease  BOOLEAN      NOT NULL,
    status      VARCHAR(16)  NOT NULL CHECK (status IN ('draft', 'active', 'withdrawn')),
    notes       TEXT         NOT NULL DEFAULT '',
    sums        BYTEA        NOT NULL,
    signature   VARCHAR(200) NOT NULL,
    registered  BIGINT       NOT NULL
);

CREATE TABLE launcher_files (
    version     VARCHAR(40)  NOT NULL REFERENCES launcher_releases (version) ON DELETE CASCADE,
    name        VARCHAR(100) NOT NULL,
    sha256      CHAR(64)     NOT NULL REFERENCES release_files (sha256),
    PRIMARY KEY (version, name)
);
CREATE INDEX launcher_files_sha256 ON launcher_files (sha256);
