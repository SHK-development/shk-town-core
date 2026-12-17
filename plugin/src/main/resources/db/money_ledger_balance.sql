CREATE TABLE IF NOT EXISTS money_ledger_balance (
    player_uuid  CHAR(36)      NOT NULL,
    balance      DECIMAL(20,2) NOT NULL,
    updated_at   BIGINT        NOT NULL,
    PRIMARY KEY (player_uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4