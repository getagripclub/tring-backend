CREATE TABLE dday_tag (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    name VARCHAR(40) NOT NULL,
    CONSTRAINT uq_dday_tag_owner_name UNIQUE (user_id, name),
    CONSTRAINT uq_dday_tag_owner_id UNIQUE (user_id, id)
);

ALTER TABLE dday ADD CONSTRAINT uq_dday_owner_id UNIQUE (user_id, id);

CREATE TABLE dday_tag_assignment (
    user_id UUID NOT NULL,
    dday_id UUID NOT NULL,
    tag_id UUID NOT NULL,
    PRIMARY KEY (user_id, dday_id, tag_id),
    CONSTRAINT fk_tag_assignment_dday FOREIGN KEY (user_id, dday_id) REFERENCES dday (user_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_tag_assignment_tag FOREIGN KEY (user_id, tag_id) REFERENCES dday_tag (user_id, id) ON DELETE CASCADE
);

CREATE INDEX idx_dday_tag_assignment_filter ON dday_tag_assignment (user_id, tag_id, dday_id);
