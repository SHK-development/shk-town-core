CREATE TABLE IF NOT EXISTS life_deliveries (
    player_uuid CHAR(36)    NOT NULL,
    license_id  VARCHAR(64) NOT NULL,
    tier        VARCHAR(16) NOT NULL,
    day_number  BIGINT      NOT NULL,
    PRIMARY KEY (player_uuid, license_id, tier)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
