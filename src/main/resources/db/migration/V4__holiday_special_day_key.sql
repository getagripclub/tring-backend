CREATE TABLE holiday_next (
    locdate INTEGER NOT NULL,
    seq INTEGER NOT NULL,
    date_name VARCHAR(200) NOT NULL,
    is_holiday BOOLEAN NOT NULL,
    date_kind VARCHAR(20) NOT NULL,
    source VARCHAR(20) NOT NULL DEFAULT 'rest',
    PRIMARY KEY (locdate, date_name)
);

INSERT INTO holiday_next (locdate, seq, date_name, is_holiday, date_kind, source)
SELECT h.locdate, h.seq, h.date_name, h.is_holiday, h.date_kind, 'rest'
FROM holiday h
INNER JOIN (
    SELECT locdate, date_name, MIN(seq) AS seq
    FROM holiday
    GROUP BY locdate, date_name
) chosen
    ON chosen.locdate = h.locdate
   AND chosen.date_name = h.date_name
   AND chosen.seq = h.seq;

DROP TABLE holiday;

ALTER TABLE holiday_next RENAME TO holiday;
