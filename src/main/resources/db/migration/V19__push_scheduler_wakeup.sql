SET LOCAL lock_timeout = '5s';
SELECT set_config('search_path', format('%I, pg_temp', current_schema()), true);

-- A scheduler operating across account scopes needs only the earliest time, not
-- future user IDs or notification content. The existing owner queue index serves it.
CREATE FUNCTION push_next_job_time()
RETURNS TABLE(next_check_at TIMESTAMPTZ)
LANGUAGE sql SECURITY DEFINER SET search_path FROM CURRENT STABLE AS $$
    SELECT j.next_check_at FROM dday_push_job j ORDER BY j.next_check_at,j.dday_id LIMIT 1
$$;
REVOKE ALL ON FUNCTION push_next_job_time() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION push_next_job_time() TO tring_app;

-- Notifications are hints delivered after commit. No user data enters the channel.
-- The durable queue remains authoritative if a listener disconnects.
CREATE FUNCTION wake_push_scheduler()
RETURNS TRIGGER LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
    PERFORM pg_notify('tring_push_wake', '');
    RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION wake_push_scheduler() FROM PUBLIC;
CREATE TRIGGER wake_push_job_change
AFTER INSERT OR UPDATE OR DELETE ON dday_push_job
FOR EACH STATEMENT EXECUTE FUNCTION wake_push_scheduler();
CREATE TRIGGER wake_push_delivery_update
AFTER UPDATE ON dday_push_delivery
FOR EACH STATEMENT EXECUTE FUNCTION wake_push_scheduler();
