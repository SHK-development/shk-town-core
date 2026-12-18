CREATE TABLE IF NOT EXISTS cityhall_stock_worn (
    worn_id    BIGINT      NOT NULL AUTO_INCREMENT,
    item_id    VARCHAR(64) NOT NULL,
    item_data  MEDIUMBLOB  NOT NULL,
    created_at BIGINT      NOT NULL,
    PRIMARY KEY (worn_id),
    KEY idx_cityhall_stock_worn_item (item_id, worn_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
