CREATE TABLE IF NOT EXISTS slaughter_daily (
    player_uuid CHAR(36)    NOT NULL,
    kind        VARCHAR(16) NOT NULL,
    day_number  BIGINT      NOT NULL,
    used        INT         NOT NULL,
    PRIMARY KEY (player_uuid, kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
