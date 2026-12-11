CREATE TABLE IF NOT EXISTS shop_price_history (
    shop_id     VARCHAR(64)   NOT NULL,
    product_id  VARCHAR(64)   NOT NULL,
    buy_price   DECIMAL(19,2) NULL,
    sell_price  DECIMAL(19,2) NULL,
    stock       BIGINT        NOT NULL,
    recorded_at BIGINT        NOT NULL,
    PRIMARY KEY (shop_id, product_id, recorded_at),
    KEY shop_price_history_time (recorded_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
