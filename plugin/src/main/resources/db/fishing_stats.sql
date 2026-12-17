CREATE TABLE IF NOT EXISTS fishing_stats (
    player_uuid CHAR(36) NOT NULL,
    attempts    BIGINT   NOT NULL DEFAULT 0,
    successes   BIGINT   NOT NULL DEFAULT 0,
    PRIMARY KEY (player_uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
