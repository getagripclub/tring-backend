ALTER TABLE device ADD COLUMN last_token_issued_at TIMESTAMP WITH TIME ZONE;

-- Before V12, expired refresh history may have been deleted. Preserve the
-- most recent known issuance, but conservatively give existing installations
-- a full retention window rather than risk an immediate premature deletion.
UPDATE device d
SET last_token_issued_at = GREATEST(
    d.last_login_at,
    COALESCE((
        SELECT max(rt.created_at)
        FROM login_session s
        JOIN refresh_token rt ON rt.user_id = s.user_id AND rt.family_id = s.id
        WHERE s.device_id = d.id
    ), d.last_login_at),
    statement_timestamp()
);
-- Keep legacy V11 INSERTs compatible during a rolling app replacement.
ALTER TABLE device ALTER COLUMN last_token_issued_at SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE device ALTER COLUMN last_token_issued_at SET NOT NULL;
CREATE INDEX idx_device_last_token_issued ON device (last_token_issued_at, id);

SELECT set_config('search_path', format('%I, pg_temp', current_schema()), true);

CREATE FUNCTION cleanup_inactive_devices()
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path FROM CURRENT
SET timezone = 'UTC'
AS $$
DECLARE
    stale_ids UUID[];
    removed BIGINT;
BEGIN
    -- Retained sessions protect both active credentials and required login history.
    -- Lock the installation before its account links; concurrent login UPSERT takes the same row lock.
    SELECT array_agg(candidate.id) INTO stale_ids
    FROM (
        SELECT d.id
        FROM device d
        WHERE d.last_token_issued_at < statement_timestamp() - INTERVAL '90 days'
          AND d.last_login_at < statement_timestamp() - INTERVAL '90 days'
          AND NOT EXISTS (SELECT 1 FROM login_session s WHERE s.device_id = d.id)
        ORDER BY d.last_token_issued_at, d.id
        LIMIT 5000
        FOR UPDATE OF d SKIP LOCKED
    ) candidate;
    IF stale_ids IS NULL THEN
        RETURN 0;
    END IF;

    DELETE FROM account_device WHERE device_id = ANY(stale_ids);
    DELETE FROM device WHERE id = ANY(stale_ids);
    GET DIAGNOSTICS removed = ROW_COUNT;
    RETURN removed;
END;
$$;

REVOKE ALL ON FUNCTION cleanup_inactive_devices() FROM PUBLIC;
