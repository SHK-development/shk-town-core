CREATE TABLE IF NOT EXISTS credit_wallets (
    player_uuid CHAR(36) NOT NULL,
    balance     BIGINT   NOT NULL DEFAULT 0,
    PRIMARY KEY (player_uuid),
    CONSTRAINT chk_credit_balance CHECK (balance >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
