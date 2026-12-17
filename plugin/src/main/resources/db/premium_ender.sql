CREATE TABLE IF NOT EXISTS premium_ender (
    player_uuid CHAR(36)   NOT NULL,
    contents    MEDIUMBLOB NULL,
    revision    BIGINT     NOT NULL DEFAULT 0,
    PRIMARY KEY (player_uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
