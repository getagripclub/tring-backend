CREATE TYPE device_platform AS ENUM ('WEB', 'IOS', 'ANDROID');
REVOKE ALL ON TYPE device_platform FROM PUBLIC;

CREATE TABLE device (
    id UUID PRIMARY KEY,
    installation_id UUID NOT NULL,
    platform device_platform NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    last_login_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_device_installation UNIQUE (platform, installation_id)
);

-- One installation can be shared by several accounts; only the authenticated account is linked.
CREATE TABLE account_device (
    user_id UUID NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    device_id UUID NOT NULL REFERENCES device (id),
    linked_at TIMESTAMP WITH TIME ZONE NOT NULL,
    last_login_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (user_id, device_id)
);
CREATE INDEX idx_account_device_device ON account_device (device_id);

CREATE TABLE login_session (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    device_id UUID,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_login_session_owner UNIQUE (user_id, id),
    CONSTRAINT fk_login_session_device FOREIGN KEY (user_id, device_id) REFERENCES account_device (user_id, device_id)
);

-- Preserve existing family IDs used in issued JWTs; legacy sessions have no asserted device.
-- Expiry stays in refresh_token so a rolling expiry is not duplicated in a second table.
INSERT INTO login_session (id, user_id, device_id, created_at, revoked_at)
SELECT family_id, user_id, NULL, min(created_at),
       CASE WHEN bool_or(revoked_at IS NULL) THEN NULL ELSE max(revoked_at) END
FROM refresh_token
GROUP BY family_id, user_id;

ALTER TABLE refresh_token
    ADD CONSTRAINT fk_refresh_token_session FOREIGN KEY (user_id, family_id)
    REFERENCES login_session (user_id, id) ON DELETE CASCADE;

CREATE INDEX idx_login_session_device ON login_session (device_id);

-- Successful sign-in events only. The session carries the immutable device association.
-- Do not fabricate past login events from token timestamps during the migration.
CREATE TABLE login_log (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    session_id UUID NOT NULL UNIQUE,
    provider VARCHAR(16) NOT NULL CHECK (provider IN ('google', 'naver', 'kakao', 'apple')),
    logged_in_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT fk_login_log_session FOREIGN KEY (user_id, session_id)
        REFERENCES login_session (user_id, id)
);

CREATE INDEX idx_login_log_user_time ON login_log (user_id, logged_in_at DESC);
-- Keep successful login history for three calendar months, independent of token expiry.
CREATE INDEX idx_login_log_expiry ON login_log (logged_in_at, id);
CREATE INDEX idx_login_session_creation ON login_session (created_at, id);
SELECT set_config('search_path', format('%I, pg_temp', current_schema()), true);

CREATE FUNCTION cleanup_expired_login_history()
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path FROM CURRENT
SET timezone = 'Asia/Seoul'
AS $$
DECLARE
    cutoff TIMESTAMPTZ := statement_timestamp() - INTERVAL '3 months';
    deleted_count BIGINT;
BEGIN
    WITH expired AS (
        SELECT id FROM login_log
        WHERE logged_in_at < cutoff
        ORDER BY logged_in_at, id
        LIMIT 5000
        FOR UPDATE SKIP LOCKED
    )
    DELETE FROM login_log l USING expired
    WHERE l.id = expired.id AND l.logged_in_at < cutoff;
    GET DIAGNOSTICS deleted_count = ROW_COUNT;

    -- A session still needed by a refresh credential or retained login record must survive.
    -- Old orphan sessions also contain login timestamps, so purge those instead of keeping a second history indefinitely.
    WITH orphaned AS (
        SELECT s.id FROM login_session s
        WHERE s.created_at < cutoff
          AND NOT EXISTS (SELECT 1 FROM refresh_token r WHERE r.family_id = s.id)
          AND NOT EXISTS (SELECT 1 FROM login_log l WHERE l.session_id = s.id)
        ORDER BY s.created_at, s.id
        LIMIT 5000
        FOR UPDATE OF s SKIP LOCKED
    )
    DELETE FROM login_session s USING orphaned
    WHERE s.id = orphaned.id;
    RETURN deleted_count;
END;
$$;

REVOKE ALL ON FUNCTION cleanup_expired_login_history() FROM PUBLIC;
