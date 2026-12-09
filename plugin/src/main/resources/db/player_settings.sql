CREATE TABLE IF NOT EXISTS player_settings (
    player_uuid   CHAR(36)    NOT NULL,
    setting_key   VARCHAR(48) NOT NULL,
    setting_value VARCHAR(64) NOT NULL,
    updated_at    BIGINT      NOT NULL,
    PRIMARY KEY (player_uuid, setting_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
