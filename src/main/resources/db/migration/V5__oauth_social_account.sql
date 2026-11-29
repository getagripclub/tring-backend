-- Password login is removed. Identity is a social account, not an email.
-- Email is profile data and may be missing, so it is no longer unique or required.
-- Syntax here is valid on H2 and PostgreSQL: no partial indexes, no sequences, no vendor functions.

ALTER TABLE app_user DROP CONSTRAINT uq_app_user_email;
ALTER TABLE app_user ALTER COLUMN email DROP NOT NULL;
ALTER TABLE app_user DROP COLUMN password_hash;
ALTER TABLE app_user ADD COLUMN nickname VARCHAR(100);

CREATE TABLE social_account (
    id UUID NOT NULL PRIMARY KEY,
    user_id UUID NOT NULL,
    provider VARCHAR(16) NOT NULL,
    provider_user_id VARCHAR(255) NOT NULL,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    CONSTRAINT uq_social_account_provider_user UNIQUE (provider, provider_user_id),
    CONSTRAINT fk_social_account_user FOREIGN KEY (user_id) REFERENCES app_user (id) ON DELETE CASCADE,
    CONSTRAINT ck_social_account_provider CHECK (provider IN ('google', 'naver', 'kakao', 'apple'))
);

CREATE INDEX idx_social_account_user ON social_account (user_id);
