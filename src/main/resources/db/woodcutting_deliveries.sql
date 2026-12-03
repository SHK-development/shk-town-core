CREATE TABLE IF NOT EXISTS woodcutting_deliveries (
    player_uuid CHAR(36)   NOT NULL,
    tier        VARCHAR(8) NOT NULL,
    day_number  BIGINT     NOT NULL,
    PRIMARY KEY (player_uuid, tier)
) ENGINE=InnoDB;
