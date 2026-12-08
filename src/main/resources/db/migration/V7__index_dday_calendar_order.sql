-- Match the monthly schedule filter and its deterministic order.
-- The new index still covers lookups by the old (user_id, target_date) prefix.
CREATE INDEX idx_dday_user_calendar_order ON dday (user_id, target_date, created_at, id);
DROP INDEX idx_dday_user_target_date;
