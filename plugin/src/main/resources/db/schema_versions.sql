CREATE TABLE IF NOT EXISTS schema_versions (
    version     INT          NOT NULL,
    description VARCHAR(200) NOT NULL,
    applied_at  BIGINT       NOT NULL,
    PRIMARY KEY (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
