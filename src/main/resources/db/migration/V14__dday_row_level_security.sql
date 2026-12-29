-- Phase 1 application slots bind the verified user UUID within the owning JDBC transaction.
SET LOCAL lock_timeout = '5s';

CREATE POLICY dday_owner ON "${flyway:defaultSchema}".dday
    FOR ALL TO tring_app
    USING (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid)
    WITH CHECK (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid);

ALTER TABLE "${flyway:defaultSchema}".dday ENABLE ROW LEVEL SECURITY;
