CREATE TABLE IF NOT EXISTS farm_plot_owners (
    plot_id     VARCHAR(64) NOT NULL,
    player_uuid CHAR(36)    NOT NULL,
    slot        TINYINT     NOT NULL,
    acquired_at BIGINT      NOT NULL,
    PRIMARY KEY (plot_id),
    UNIQUE KEY uk_farm_plot_owner_slot (player_uuid, slot)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
