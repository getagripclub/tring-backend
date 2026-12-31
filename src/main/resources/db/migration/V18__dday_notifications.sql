SET LOCAL lock_timeout = '5s';

ALTER TABLE dday ADD COLUMN notification_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN target_time TIME WITHOUT TIME ZONE;

-- Device-row serialization defines the last accepted login, not request timestamps.
CREATE TABLE device_push_session (
    device_id UUID PRIMARY KEY REFERENCES device (id) ON DELETE CASCADE,
    user_id UUID NOT NULL,
    session_id UUID NOT NULL UNIQUE,
    CONSTRAINT fk_push_current_account_device FOREIGN KEY (user_id, device_id)
        REFERENCES account_device (user_id, device_id) ON DELETE CASCADE,
    CONSTRAINT fk_push_current_session FOREIGN KEY (user_id, session_id)
        REFERENCES login_session (user_id, id) ON DELETE CASCADE
);
INSERT INTO device_push_session(device_id,user_id,session_id)
SELECT DISTINCT ON (device_id) device_id,user_id,id FROM login_session
WHERE device_id IS NOT NULL ORDER BY device_id,created_at DESC,id DESC;

CREATE TABLE device_push_subscription (
    device_id UUID PRIMARY KEY REFERENCES device (id) ON DELETE CASCADE,
    user_id UUID NOT NULL,
    session_id UUID NOT NULL,
    target TEXT NOT NULL CHECK (length(target) BETWEEN 1 AND 4096),
    target_kind VARCHAR(5) NOT NULL CHECK (target_kind IN ('FID','TOKEN')),
    target_hash BYTEA NOT NULL UNIQUE CHECK (octet_length(target_hash) = 32),
    registered_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT fk_push_account_device FOREIGN KEY (user_id, device_id)
        REFERENCES account_device (user_id, device_id) ON DELETE CASCADE,
    CONSTRAINT fk_push_session FOREIGN KEY (user_id, session_id)
        REFERENCES login_session (user_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_push_subscription_owner ON device_push_subscription (user_id);

CREATE TABLE dday_push_job (
    dday_id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    occurrence_date DATE NOT NULL,
    scheduled_at TIMESTAMPTZ NOT NULL,
    next_check_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT fk_push_job_dday FOREIGN KEY (user_id, dday_id)
        REFERENCES dday (user_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_push_job_due ON dday_push_job (next_check_at, dday_id);
CREATE TABLE dday_push_delivery (
    user_id UUID NOT NULL,
    dday_id UUID NOT NULL,
    device_id UUID NOT NULL,
    occurrence_date DATE NOT NULL,
    state VARCHAR(12) NOT NULL CHECK (state IN ('CLAIMED','SENT','RETRY','FAILED')),
    attempts SMALLINT NOT NULL CHECK (attempts BETWEEN 1 AND 3),
    claim_id UUID NOT NULL,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (dday_id, device_id, occurrence_date),
    CONSTRAINT fk_push_delivery_dday FOREIGN KEY (user_id, dday_id)
        REFERENCES dday (user_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_push_delivery_account_device FOREIGN KEY (user_id, device_id)
        REFERENCES account_device (user_id, device_id) ON DELETE CASCADE
);
CREATE INDEX idx_push_delivery_expiry ON dday_push_delivery (occurrence_date);

CREATE POLICY push_current_owner ON device_push_session FOR SELECT TO tring_app
    USING (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid);
ALTER TABLE device_push_session ENABLE ROW LEVEL SECURITY;
CREATE POLICY push_subscription_owner ON device_push_subscription FOR ALL TO tring_app
    USING (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid)
    WITH CHECK (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid);
ALTER TABLE device_push_subscription ENABLE ROW LEVEL SECURITY;
CREATE POLICY push_job_owner ON dday_push_job FOR ALL TO tring_app
    USING (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid)
    WITH CHECK (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid);
ALTER TABLE dday_push_job ENABLE ROW LEVEL SECURITY;
CREATE POLICY push_delivery_owner ON dday_push_delivery FOR ALL TO tring_app
    USING (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid)
    WITH CHECK (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid);
ALTER TABLE dday_push_delivery ENABLE ROW LEVEL SECURITY;

SELECT set_config('search_path', format('%I, pg_temp', current_schema()), true);
CREATE FUNCTION register_device_push(session UUID, target_value TEXT, target_type VARCHAR)
RETURNS BOOLEAN LANGUAGE plpgsql SECURITY DEFINER SET search_path FROM CURRENT AS $$
DECLARE
    owner_id UUID := NULLIF(current_setting('app.user_id', true), '')::uuid;
    target_device UUID;
BEGIN
    PERFORM 1 FROM app_user WHERE id=owner_id FOR KEY SHARE;
    IF NOT FOUND THEN RETURN FALSE; END IF;
    SELECT s.device_id INTO target_device FROM login_session s
    WHERE s.id=session AND s.user_id=owner_id AND s.revoked_at IS NULL
      AND EXISTS (SELECT 1 FROM refresh_token rt WHERE rt.user_id=owner_id AND rt.family_id=s.id
                  AND rt.revoked_at IS NULL AND rt.expires_at > statement_timestamp());
    IF target_device IS NULL THEN RETURN FALSE; END IF;
    PERFORM 1 FROM device d WHERE d.id=target_device FOR UPDATE;
    PERFORM 1 FROM login_session s WHERE s.id=session AND s.device_id=target_device
        AND s.user_id=owner_id AND s.revoked_at IS NULL
        AND EXISTS (SELECT 1 FROM refresh_token rt WHERE rt.user_id=owner_id AND rt.family_id=s.id
            AND rt.revoked_at IS NULL AND rt.expires_at > statement_timestamp())
        AND EXISTS (SELECT 1 FROM device_push_session d WHERE d.device_id=s.device_id AND d.session_id=s.id AND d.user_id=s.user_id)
        FOR SHARE;
    IF NOT FOUND THEN RETURN FALSE; END IF;
    INSERT INTO device_push_subscription(device_id,user_id,session_id,target,target_kind,target_hash,registered_at)
    VALUES (target_device,owner_id,session,target_value,target_type,sha256(convert_to(target_value,'UTF8')),statement_timestamp())
    ON CONFLICT (device_id) DO UPDATE SET user_id=EXCLUDED.user_id,session_id=EXCLUDED.session_id,
        target=EXCLUDED.target,target_kind=EXCLUDED.target_kind,target_hash=EXCLUDED.target_hash,registered_at=EXCLUDED.registered_at;
    RETURN TRUE;
EXCEPTION WHEN unique_violation THEN RETURN FALSE;
END;
$$;
CREATE FUNCTION invalidate_device_push_session()
RETURNS TRIGGER LANGUAGE plpgsql SECURITY DEFINER SET search_path FROM CURRENT AS $$
BEGIN
    IF TG_OP='INSERT' THEN
        IF NEW.device_id IS NOT NULL THEN
            INSERT INTO device_push_session(device_id,user_id,session_id) VALUES (NEW.device_id,NEW.user_id,NEW.id)
            ON CONFLICT (device_id) DO UPDATE SET user_id=EXCLUDED.user_id,session_id=EXCLUDED.session_id;
            DELETE FROM device_push_subscription WHERE device_id=NEW.device_id AND session_id<>NEW.id;
        END IF;
    ELSIF NEW.revoked_at IS NOT NULL AND OLD.revoked_at IS NULL THEN
        DELETE FROM device_push_subscription WHERE user_id=NEW.user_id AND session_id=NEW.id;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER invalidate_device_push_session AFTER INSERT OR UPDATE OF revoked_at ON login_session
FOR EACH ROW EXECUTE FUNCTION invalidate_device_push_session();
REVOKE ALL ON FUNCTION invalidate_device_push_session() FROM PUBLIC;

CREATE FUNCTION push_due_jobs()
RETURNS TABLE(owner_id UUID,schedule_id UUID) LANGUAGE sql SECURITY DEFINER SET search_path FROM CURRENT STABLE AS $$
    SELECT j.user_id,j.dday_id FROM dday_push_job j WHERE j.next_check_at <= statement_timestamp()
    ORDER BY j.next_check_at,j.dday_id LIMIT 100
$$;
CREATE FUNCTION cleanup_push_deliveries()
RETURNS BIGINT LANGUAGE plpgsql SECURITY DEFINER SET search_path FROM CURRENT AS $$
DECLARE deleted_count BIGINT;
BEGIN
    WITH expired AS (
      SELECT dday_id,device_id,occurrence_date FROM dday_push_delivery
      WHERE occurrence_date < (statement_timestamp() AT TIME ZONE 'Asia/Seoul')::date - 7
      ORDER BY occurrence_date LIMIT 5000 FOR UPDATE SKIP LOCKED
    )
    DELETE FROM dday_push_delivery d USING expired e
    WHERE (d.dday_id,d.device_id,d.occurrence_date)=(e.dday_id,e.device_id,e.occurrence_date);
    GET DIAGNOSTICS deleted_count=ROW_COUNT;
    RETURN deleted_count;
END;
$$;
REVOKE ALL ON FUNCTION register_device_push(UUID,TEXT,VARCHAR),push_due_jobs(),cleanup_push_deliveries() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION register_device_push(UUID,TEXT,VARCHAR),push_due_jobs(),cleanup_push_deliveries() TO tring_app;
REVOKE ALL ON device_push_session,device_push_subscription,dday_push_delivery,dday_push_job FROM PUBLIC,tring_app;
GRANT SELECT ON device_push_session TO tring_app;
GRANT SELECT,DELETE ON device_push_subscription TO tring_app;
GRANT SELECT,INSERT ON dday_push_delivery TO tring_app;
GRANT UPDATE (state,attempts,claim_id,next_attempt_at) ON dday_push_delivery TO tring_app;
GRANT SELECT,INSERT,DELETE ON dday_push_job TO tring_app;
GRANT UPDATE (occurrence_date,scheduled_at,next_check_at) ON dday_push_job TO tring_app;
