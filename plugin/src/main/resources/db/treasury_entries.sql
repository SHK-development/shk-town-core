CREATE TABLE IF NOT EXISTS treasury_entries (
    entry_id      BIGINT       NOT NULL AUTO_INCREMENT,
    account_id    VARCHAR(32)  NOT NULL,
    delta         BIGINT       NOT NULL,
    balance_after BIGINT       NOT NULL,
    kind          VARCHAR(16)  NOT NULL,
    ref_key       VARCHAR(80)  NULL,
    actor         VARCHAR(64)  NOT NULL,
    note          VARCHAR(200) NULL,
    created_at    BIGINT       NOT NULL,
    PRIMARY KEY (entry_id),
    UNIQUE KEY uq_treasury_entries_ref (account_id, ref_key),
    KEY idx_treasury_entries_account (account_id, entry_id),
    CONSTRAINT fk_treasury_entries_account FOREIGN KEY (account_id) REFERENCES treasury_accounts (account_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
