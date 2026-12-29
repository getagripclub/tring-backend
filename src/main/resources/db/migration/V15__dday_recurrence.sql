SET LOCAL lock_timeout = '5s';

ALTER TABLE dday
    ADD COLUMN repeat_frequency VARCHAR(7),
    ADD COLUMN repeat_interval SMALLINT,
    ADD COLUMN repeat_weekdays SMALLINT,
    ADD COLUMN repeat_day SMALLINT,
    ADD COLUMN repeat_ordinal SMALLINT,
    ADD COLUMN repeat_weekday SMALLINT,
    ADD COLUMN repeat_month SMALLINT,
    ADD COLUMN repeat_start DATE,
    ADD COLUMN repeat_end DATE,
    ADD CONSTRAINT ck_dday_repeat_bounds CHECK (
        repeat_start IS NULL OR repeat_end IS NULL OR repeat_start <= repeat_end
    ),
    ADD CONSTRAINT ck_dday_repeat_rule CHECK (
        CASE repeat_frequency
            WHEN 'WEEKLY' THEN repeat_interval IS NOT NULL AND repeat_interval IN (1,2)
                AND repeat_weekdays IS NOT NULL AND repeat_weekdays BETWEEN 1 AND 127
                AND repeat_day IS NULL AND repeat_ordinal IS NULL AND repeat_weekday IS NULL AND repeat_month IS NULL
            WHEN 'MONTHLY' THEN repeat_interval IS NULL AND repeat_weekdays IS NULL AND repeat_month IS NULL
                AND ((repeat_day IS NOT NULL AND repeat_day BETWEEN 1 AND 31
                      AND repeat_ordinal IS NULL AND repeat_weekday IS NULL)
                  OR (repeat_day IS NULL AND repeat_ordinal IS NOT NULL
                      AND repeat_ordinal IN (-1,1,2,3,4,5) AND repeat_weekday IS NOT NULL AND repeat_weekday BETWEEN 1 AND 7))
            WHEN 'YEARLY' THEN repeat_interval IS NULL AND repeat_weekdays IS NULL AND repeat_ordinal IS NULL AND repeat_weekday IS NULL
                AND repeat_month IS NOT NULL AND repeat_month BETWEEN 1 AND 12
                AND repeat_day IS NOT NULL AND repeat_day BETWEEN 1 AND
                    CASE WHEN repeat_month = 2 THEN 29 WHEN repeat_month IN (4,6,9,11) THEN 30 ELSE 31 END
            ELSE repeat_frequency IS NULL AND repeat_interval IS NULL AND repeat_weekdays IS NULL AND repeat_day IS NULL
                AND repeat_ordinal IS NULL AND repeat_weekday IS NULL AND repeat_month IS NULL
                AND repeat_start IS NULL AND repeat_end IS NULL
        END
    );

CREATE INDEX idx_dday_repeat_owner_bounds ON dday (user_id, repeat_start, repeat_end)
    WHERE repeat_frequency IS NOT NULL;
