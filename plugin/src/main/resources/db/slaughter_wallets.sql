CREATE TABLE IF NOT EXISTS slaughter_wallets (
    player_uuid CHAR(36) NOT NULL,
    tickets     INT      NOT NULL DEFAULT 0,
    passes      INT      NOT NULL DEFAULT 0,
    PRIMARY KEY (player_uuid),
    CONSTRAINT slaughter_wallets_non_negative CHECK (tickets >= 0 AND passes >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
