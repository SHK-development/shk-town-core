CREATE TABLE IF NOT EXISTS cityhall_arrival_pending (
    player_uuid CHAR(36)    NOT NULL,
    stage       VARCHAR(16) NOT NULL,
    created_at  BIGINT      NOT NULL,
    PRIMARY KEY (player_uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
