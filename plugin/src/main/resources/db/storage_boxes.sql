CREATE TABLE IF NOT EXISTS storage_boxes (
    player_uuid CHAR(36)    NOT NULL,
    site_id     VARCHAR(16) NOT NULL,
    row_count   INT         NOT NULL,
    contents    MEDIUMBLOB  NULL,
    revision    BIGINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (player_uuid, site_id),
    CONSTRAINT chk_storage_rows CHECK (row_count BETWEEN 1 AND 6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
