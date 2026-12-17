CREATE TABLE IF NOT EXISTS cityhall_arrivals (
    player_uuid CHAR(36)    NOT NULL,
    stage       VARCHAR(16) NOT NULL,
    started_at  BIGINT      NOT NULL,
    updated_at  BIGINT      NOT NULL,
    guided_by   CHAR(36)    NULL,
    PRIMARY KEY (player_uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
