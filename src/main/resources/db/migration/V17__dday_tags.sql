SET LOCAL lock_timeout = '5s';

-- First runtime startup registers a non-secret HMAC verifier; application writes
-- cannot proceed with a missing marker or a different key on another slot.
CREATE TABLE dday_tag_index_key (
    singleton BOOLEAN PRIMARY KEY CHECK (singleton),
    key_marker BYTEA NOT NULL CHECK (octet_length(key_marker) = 32)
);

CREATE TABLE dday_tag (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    name_ciphertext VARCHAR(256) NOT NULL CHECK (name_ciphertext <> ''),
    name_hash BYTEA NOT NULL CHECK (octet_length(name_hash) = 32),
    color VARCHAR(7) NOT NULL CHECK (color ~ '^#[0-9A-F]{6}$'),
    index_key BOOLEAN NOT NULL DEFAULT TRUE CHECK (index_key),
    CONSTRAINT fk_dday_tag_index_key FOREIGN KEY (index_key) REFERENCES dday_tag_index_key (singleton),
    CONSTRAINT uq_dday_tag_owner_name_hash UNIQUE (user_id, name_hash),
    CONSTRAINT fk_dday_tag_user FOREIGN KEY (user_id) REFERENCES app_user (id) ON DELETE CASCADE,
    CONSTRAINT uq_dday_tag_owner_id UNIQUE (user_id, id)
);

ALTER TABLE dday ADD CONSTRAINT uq_dday_owner_id UNIQUE (user_id, id);

CREATE TABLE dday_tag_assignment (
    user_id UUID NOT NULL,
    dday_id UUID NOT NULL,
    tag_id UUID NOT NULL,
    PRIMARY KEY (user_id, dday_id, tag_id),
    CONSTRAINT fk_tag_assignment_dday FOREIGN KEY (user_id, dday_id)
        REFERENCES dday (user_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_tag_assignment_tag FOREIGN KEY (user_id, tag_id)
        REFERENCES dday_tag (user_id, id) ON DELETE CASCADE
);

CREATE INDEX idx_dday_tag_assignment_filter ON dday_tag_assignment (user_id, tag_id, dday_id);

CREATE POLICY dday_tag_owner ON dday_tag
    FOR ALL TO tring_app
    USING (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid)
    WITH CHECK (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid);
ALTER TABLE dday_tag ENABLE ROW LEVEL SECURITY;

CREATE POLICY dday_tag_assignment_owner ON dday_tag_assignment
    FOR ALL TO tring_app
    USING (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid)
    WITH CHECK (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid);
ALTER TABLE dday_tag_assignment ENABLE ROW LEVEL SECURITY;

-- HMAC equality stays stable independently of the randomized AES ciphertext.
REVOKE ALL ON dday_tag, dday_tag_assignment, dday_tag_index_key FROM PUBLIC, tring_app;
GRANT SELECT, INSERT ON dday_tag_index_key TO tring_app;
GRANT SELECT, INSERT, DELETE ON dday_tag, dday_tag_assignment TO tring_app;
GRANT UPDATE (name_ciphertext, name_hash, color) ON dday_tag TO tring_app;
