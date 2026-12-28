-- Expiry is checked independently of cleanup; this ordered index bounds each cleanup batch.
CREATE INDEX idx_refresh_token_expiry ON refresh_token (expires_at, id);

-- Restrict resolution to the migration-owned schema, then pg_temp last.
SELECT set_config('search_path', format('%I, pg_temp', current_schema()), true);

CREATE FUNCTION cleanup_expired_refresh_tokens()
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path FROM CURRENT
AS $$
DECLARE
    cutoff TIMESTAMPTZ := statement_timestamp();
    deleted_count BIGINT;
BEGIN
    -- A refresh that is still in flight may hold a row lock; leave that row for a later job.
    WITH expired AS (
        SELECT id FROM refresh_token
        WHERE expires_at <= cutoff
        ORDER BY expires_at, id
        LIMIT 5000
        FOR UPDATE SKIP LOCKED
    )
    DELETE FROM refresh_token rt
    USING expired
    WHERE rt.id = expired.id
      AND rt.expires_at <= cutoff;
    GET DIAGNOSTICS deleted_count = ROW_COUNT;
    RETURN deleted_count;
END;
$$;

-- Only the migration owner can run it until the separate cron role is granted execution.
REVOKE ALL ON FUNCTION cleanup_expired_refresh_tokens() FROM PUBLIC;