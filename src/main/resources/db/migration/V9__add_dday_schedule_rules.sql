ALTER TABLE dday ADD COLUMN start_date DATE;
ALTER TABLE dday ADD CONSTRAINT ck_dday_date_range CHECK (start_date IS NULL OR start_date <= target_date);
ALTER TABLE dday ADD COLUMN repeat_rule VARCHAR(16) DEFAULT 'NONE' NOT NULL;
ALTER TABLE dday ADD CONSTRAINT ck_dday_repeat_rule CHECK (repeat_rule IN ('NONE', 'WEEKLY', 'BIWEEKLY', 'MONTHLY', 'YEARLY'));
