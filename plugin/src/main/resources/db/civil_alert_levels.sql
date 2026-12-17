CREATE TABLE IF NOT EXISTS civil_alert_levels (
    agency      VARCHAR(24) NOT NULL,
    level       VARCHAR(24) NOT NULL,
    updated_by  VARCHAR(64) NOT NULL,
    updated_at  BIGINT      NOT NULL,
    PRIMARY KEY (agency)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
