CREATE TABLE web_auth_handoff (
    code_hash VARCHAR(64) PRIMARY KEY,
    challenge VARCHAR(43) NOT NULL,
    user_id UUID NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_web_auth_handoff_expires ON web_auth_handoff (expires_at);
CREATE INDEX idx_web_auth_handoff_user ON web_auth_handoff (user_id);

CREATE TABLE web_auth_session (
    token_hash VARCHAR(64) PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_web_auth_session_expires ON web_auth_session (expires_at);
CREATE INDEX idx_web_auth_session_user ON web_auth_session (user_id);
