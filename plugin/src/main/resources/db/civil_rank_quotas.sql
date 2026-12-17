CREATE TABLE IF NOT EXISTS civil_rank_quotas (
    agency      VARCHAR(24) NOT NULL,
    rank_code   VARCHAR(32) NOT NULL,
    quota       INT         NOT NULL,
    updated_by  VARCHAR(64) NOT NULL,
    updated_at  BIGINT      NOT NULL,
    PRIMARY KEY (agency, rank_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
