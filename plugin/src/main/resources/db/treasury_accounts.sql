CREATE TABLE IF NOT EXISTS treasury_accounts (
    account_id   VARCHAR(32) NOT NULL,
    display_name VARCHAR(48) NOT NULL,
    balance      BIGINT      NOT NULL DEFAULT 0,
    created_at   BIGINT      NOT NULL,
    PRIMARY KEY (account_id),
    CONSTRAINT chk_treasury_balance CHECK (balance >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
