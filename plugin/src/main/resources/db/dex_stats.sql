CREATE TABLE IF NOT EXISTS dex_stats (
    player_uuid CHAR(36)    NOT NULL,
    content     VARCHAR(32) NOT NULL,
    attempts    BIGINT      NOT NULL DEFAULT 0,
    successes   BIGINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (player_uuid, content)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
