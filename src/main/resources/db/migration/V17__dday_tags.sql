SET LOCAL lock_timeout = '5s';

CREATE TABLE dday_tag (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    name_ciphertext VARCHAR(256) NOT NULL CHECK (name_ciphertext <> ''),
    color VARCHAR(7) NOT NULL CHECK (color ~ '^#[0-9A-F]{6}$'),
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

-- Ciphertext is non-deterministic; the service serializes name changes on the account row
-- and compares decrypted owned names, so rotation needs no stable duplicate-search key.
REVOKE ALL ON dday_tag, dday_tag_assignment FROM PUBLIC, tring_app;
GRANT SELECT, INSERT, DELETE ON dday_tag, dday_tag_assignment TO tring_app;
GRANT UPDATE (name_ciphertext, color) ON dday_tag TO tring_app;
