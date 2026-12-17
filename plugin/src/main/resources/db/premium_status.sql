CREATE TABLE IF NOT EXISTS premium_status (
    player_uuid CHAR(36) NOT NULL,
    expires_at  BIGINT   NOT NULL,
    PRIMARY KEY (player_uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
