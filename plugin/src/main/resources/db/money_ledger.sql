CREATE TABLE IF NOT EXISTS money_ledger (
    entry_id     BIGINT        NOT NULL AUTO_INCREMENT,
    player_uuid  CHAR(36)      NOT NULL,
    kind         VARCHAR(24)   NOT NULL,
    amount       DECIMAL(20,2) NOT NULL,
    counterpart  VARCHAR(64)   NULL,
    ref_key      VARCHAR(160)  NOT NULL,
    memo         VARCHAR(200)  NULL,
    created_at   BIGINT        NOT NULL,
    PRIMARY KEY (entry_id),
    UNIQUE KEY uq_money_ledger_ref (player_uuid, ref_key),
    KEY idx_money_ledger_player (player_uuid, entry_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4