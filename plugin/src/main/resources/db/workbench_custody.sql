CREATE TABLE IF NOT EXISTS workbench_custody (
    player_uuid CHAR(36)    NOT NULL,
    station_id  VARCHAR(64) NOT NULL,
    contents    MEDIUMBLOB  NULL,
    revision    BIGINT      NOT NULL DEFAULT 0,
    updated_at  TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (player_uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
