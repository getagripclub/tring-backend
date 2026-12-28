-- Schema after V1 through V8. Applied only to a new database.
-- Historical migrations remain available to validate and upgrade existing databases.
CREATE TABLE holiday (
    locdate INTEGER NOT NULL,
    seq INTEGER NOT NULL,
    date_name VARCHAR(200) NOT NULL,
    is_holiday BOOLEAN NOT NULL,
    date_kind VARCHAR(20) NOT NULL,
    source VARCHAR(20) NOT NULL DEFAULT 'rest',
    CONSTRAINT holiday_next_pkey PRIMARY KEY (locdate, date_name)
);

CREATE TABLE app_user (
    id UUID NOT NULL PRIMARY KEY,
    email VARCHAR(320),
    nickname VARCHAR(100),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE refresh_token (
    id UUID NOT NULL PRIMARY KEY,
    user_id UUID NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    family_id UUID NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_refresh_token_hash UNIQUE (token_hash),
    CONSTRAINT fk_refresh_token_user FOREIGN KEY (user_id) REFERENCES app_user (id) ON DELETE CASCADE
);

CREATE INDEX idx_refresh_token_family ON refresh_token (family_id);
CREATE INDEX idx_refresh_token_user ON refresh_token (user_id);

CREATE TABLE dday (
    id UUID NOT NULL PRIMARY KEY,
    user_id UUID NOT NULL,
    name TEXT NOT NULL,
    target_date DATE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    name_format SMALLINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_dday_user FOREIGN KEY (user_id) REFERENCES app_user (id) ON DELETE CASCADE,
    CONSTRAINT chk_dday_name_format CHECK (name_format IN (0, 1))
);

CREATE INDEX idx_dday_user_calendar_order ON dday (user_id, target_date, created_at, id);
CREATE INDEX idx_dday_legacy_name ON dday (id) WHERE name_format = 0;

CREATE TABLE social_account (
    id UUID NOT NULL PRIMARY KEY,
    user_id UUID NOT NULL,
    provider VARCHAR(16) NOT NULL,
    provider_user_id VARCHAR(255) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_social_account_provider_user UNIQUE (provider, provider_user_id),
    CONSTRAINT fk_social_account_user FOREIGN KEY (user_id) REFERENCES app_user (id) ON DELETE CASCADE,
    CONSTRAINT ck_social_account_provider CHECK (provider IN ('google', 'naver', 'kakao', 'apple'))
);

CREATE INDEX idx_social_account_user ON social_account (user_id);
