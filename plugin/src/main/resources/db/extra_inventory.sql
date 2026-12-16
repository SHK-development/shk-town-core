CREATE TABLE IF NOT EXISTS extra_inventory (
    player_uuid CHAR(36)   NOT NULL,
    rows_open   INT        NOT NULL DEFAULT 0,
    contents    MEDIUMBLOB NULL,
    revision    BIGINT     NOT NULL DEFAULT 0,
    PRIMARY KEY (player_uuid),
    CONSTRAINT ck_extra_inventory_rows CHECK (rows_open BETWEEN 0 AND 6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
