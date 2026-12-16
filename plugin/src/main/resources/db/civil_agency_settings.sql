CREATE TABLE IF NOT EXISTS civil_agency_settings (
    agency      VARCHAR(24) NOT NULL,
    duty_cap    INT         NOT NULL,
    updated_by  VARCHAR(64) NOT NULL,
    updated_at  BIGINT      NOT NULL,
    PRIMARY KEY (agency)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
