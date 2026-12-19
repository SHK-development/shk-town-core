CREATE TABLE IF NOT EXISTS config_snapshots (
    snapshot_id BIGINT       NOT NULL AUTO_INCREMENT,
    taken_at    BIGINT       NOT NULL,
    name        VARCHAR(32)  NOT NULL,
    cause       VARCHAR(16)  NOT NULL,
    sha256      CHAR(12)     NOT NULL,
    applied     VARCHAR(500) NOT NULL,
    content     TEXT         NOT NULL,
    PRIMARY KEY (snapshot_id),
    KEY idx_config_snapshots_name (name, taken_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
