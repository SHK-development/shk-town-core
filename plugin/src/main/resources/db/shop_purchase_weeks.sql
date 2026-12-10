CREATE TABLE IF NOT EXISTS shop_purchase_weeks (
    week_start   VARCHAR(10) NOT NULL,
    bought_total BIGINT      NOT NULL,
    deposited    BIGINT      NULL,
    settled_at   BIGINT      NULL,
    PRIMARY KEY (week_start)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
