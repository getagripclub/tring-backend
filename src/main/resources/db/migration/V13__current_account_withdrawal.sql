-- Narrow account deletion API; runtime intentionally has no direct DELETE grant on app_user.
SET LOCAL lock_timeout = '5s';

CREATE FUNCTION "${flyway:defaultSchema}".delete_current_account()
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    actor UUID := NULLIF(current_setting('app.user_id', true), '')::uuid;
    affected INTEGER;
BEGIN
    IF actor IS NULL THEN
        RAISE EXCEPTION 'Authenticated user scope required' USING ERRCODE = '42501';
    END IF;
    DELETE FROM "${flyway:defaultSchema}".app_user WHERE id = actor;
    GET DIAGNOSTICS affected = ROW_COUNT;
    RETURN affected;
END;
$$;

REVOKE ALL ON FUNCTION "${flyway:defaultSchema}".delete_current_account() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION "${flyway:defaultSchema}".delete_current_account() TO tring_app;
