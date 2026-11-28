CREATE TABLE holiday (
    locdate INTEGER NOT NULL,
    seq INTEGER NOT NULL,
    date_name VARCHAR(200) NOT NULL,
    is_holiday BOOLEAN NOT NULL,
    date_kind VARCHAR(20) NOT NULL,
    PRIMARY KEY (locdate, seq)
);
