CREATE TABLE IF NOT EXISTS fishing_catches (
    player_uuid CHAR(36)    NOT NULL,
    item_id     VARCHAR(96) NOT NULL,
    amount      BIGINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (player_uuid, item_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
