-- Legacy rows remain readable until an explicitly enabled backfill converts them.
ALTER TABLE dday ALTER COLUMN name TYPE TEXT;
ALTER TABLE dday ADD COLUMN name_format SMALLINT NOT NULL DEFAULT 0;
ALTER TABLE dday ADD CONSTRAINT chk_dday_name_format CHECK (name_format IN (0, 1));
CREATE INDEX idx_dday_legacy_name ON dday (id) WHERE name_format = 0;
