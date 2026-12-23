CREATE TABLE IF NOT EXISTS farm_crops (
    world       VARCHAR(64) NOT NULL,
    x           INT         NOT NULL,
    y           INT         NOT NULL,
    z           INT         NOT NULL,
    plot_id     VARCHAR(64) NOT NULL,
    player_uuid CHAR(36)    NOT NULL,
    crop_id     VARCHAR(64) NOT NULL,
    planted_at  BIGINT      NOT NULL,
    seed_kept   BOOLEAN     NOT NULL DEFAULT FALSE,
    PRIMARY KEY (world, x, y, z),
    KEY idx_farm_crops_plot (plot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
