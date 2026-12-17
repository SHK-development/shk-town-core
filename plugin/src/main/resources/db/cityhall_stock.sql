CREATE TABLE IF NOT EXISTS cityhall_stock (
    item_id    VARCHAR(64) NOT NULL,
    quantity   BIGINT      NOT NULL,
    updated_at BIGINT      NOT NULL,
    PRIMARY KEY (item_id),
    CONSTRAINT chk_cityhall_stock_quantity CHECK (quantity >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
