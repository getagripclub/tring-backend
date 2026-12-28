CREATE TABLE admin_alert (
    id UUID PRIMARY KEY,
    kind VARCHAR(64) NOT NULL,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    delivery_status VARCHAR(16) NOT NULL CHECK (delivery_status IN ('PENDING', 'SENT', 'FAILED', 'DISABLED')),
    finished_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT ck_admin_alert_delivery_time CHECK (
        (delivery_status = 'PENDING' AND finished_at IS NULL)
        OR (delivery_status <> 'PENDING' AND finished_at IS NOT NULL)
    )
);
CREATE INDEX idx_admin_alert_time ON admin_alert (occurred_at DESC, id);
