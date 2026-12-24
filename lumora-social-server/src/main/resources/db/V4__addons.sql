-- Lumora backend, schema version 4: the addon store (docs/ADDON_STORE.md).

-- one row per addon; what it is called comes from its newest released version
CREATE TABLE addons (
    id          VARCHAR(64)  PRIMARY KEY,
    icon        CHAR(64)     REFERENCES release_files (sha256),
    created     BIGINT       NOT NULL,
    downloads   BIGINT       NOT NULL DEFAULT 0
);
CREATE INDEX addons_icon ON addons (icon);

-- the jar, its statement and signature never change once published; notes and status may
CREATE TABLE addon_versions (
    addon       VARCHAR(64)  NOT NULL REFERENCES addons (id),
    version     VARCHAR(40)  NOT NULL,
    descriptor  TEXT         NOT NULL,
    sha256      CHAR(64)     NOT NULL REFERENCES release_files (sha256),
    statement   BYTEA        NOT NULL,
    signature   VARCHAR(200) NOT NULL,
    notes       TEXT         NOT NULL DEFAULT '',
    status      VARCHAR(16)  NOT NULL CHECK (status IN ('active', 'withdrawn')),
    published   BIGINT       NOT NULL,
    PRIMARY KEY (addon, version)
);
CREATE INDEX addon_versions_sha256 ON addon_versions (sha256);
