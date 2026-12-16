CREATE TABLE IF NOT EXISTS civil_work_days (
    player_uuid       CHAR(36)    NOT NULL,
    work_day          DATE        NOT NULL,
    agency            VARCHAR(24) NOT NULL,
    worked_seconds    INT         NOT NULL DEFAULT 0,
    paid_hours        INT         NOT NULL DEFAULT 0,
    overtime_approved BOOLEAN     NOT NULL DEFAULT FALSE,
    approved_by       VARCHAR(64) NULL,
    updated_at        BIGINT      NOT NULL,
    PRIMARY KEY (player_uuid, work_day)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
