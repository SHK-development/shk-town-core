CREATE TABLE IF NOT EXISTS credit_entries (
    entry_id      BIGINT       NOT NULL AUTO_INCREMENT,
    player_uuid   CHAR(36)     NOT NULL,
    delta         BIGINT       NOT NULL,
    balance_after BIGINT       NOT NULL,
    kind          VARCHAR(16)  NOT NULL,
    ref_key       VARCHAR(80)  NULL,
    actor         VARCHAR(64)  NOT NULL,
    note          VARCHAR(200) NULL,
    created_at    BIGINT       NOT NULL,
    PRIMARY KEY (entry_id),
    UNIQUE KEY uq_credit_entries_ref (player_uuid, ref_key),
    KEY idx_credit_entries_player (player_uuid, entry_id),
    CONSTRAINT fk_credit_entries_wallet FOREIGN KEY (player_uuid) REFERENCES credit_wallets (player_uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
