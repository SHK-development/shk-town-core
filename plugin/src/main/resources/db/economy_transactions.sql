CREATE TABLE IF NOT EXISTS economy_transactions (
    tx_id        CHAR(36)      NOT NULL,
    tx_type      VARCHAR(32)   NOT NULL,
    player_uuid  CHAR(36)      NOT NULL,
    scope_key    VARCHAR(64)   NOT NULL,
    currency     VARCHAR(32)   NULL,
    amount       DECIMAL(20,4) NULL,
    params       VARCHAR(2000) NOT NULL,
    state        VARCHAR(16)   NOT NULL,
    hold_reason  VARCHAR(48)   NULL,
    dedupe_key   VARCHAR(160)  NULL,
    last_seq     INT           NOT NULL,
    created_at   DATETIME(3)   NOT NULL,
    updated_at   DATETIME(3)   NOT NULL,
    PRIMARY KEY (tx_id),
    CONSTRAINT uq_economy_tx_dedupe UNIQUE (dedupe_key),
    KEY idx_economy_tx_pending (state, hold_reason, updated_at),
    KEY idx_economy_tx_player (player_uuid, created_at),
    CONSTRAINT ck_economy_tx_state CHECK (state IN ('INTENT', 'CONFIRMED', 'CANCELLED')),
    CONSTRAINT ck_economy_tx_dedupe CHECK (
        (state = 'INTENT' AND dedupe_key IS NOT NULL) OR (state <> 'INTENT' AND dedupe_key IS NULL)),
    CONSTRAINT ck_economy_tx_hold CHECK (hold_reason IS NULL OR state = 'INTENT'),
    CONSTRAINT ck_economy_tx_seq CHECK (last_seq >= 1),
    CONSTRAINT ck_economy_tx_money CHECK (
        (currency IS NULL AND amount IS NULL) OR (currency IS NOT NULL AND amount IS NOT NULL AND amount >= 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
