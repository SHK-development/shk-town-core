CREATE TABLE IF NOT EXISTS economy_transaction_events (
    tx_id          CHAR(36)      NOT NULL,
    seq            INT           NOT NULL,
    event_type     VARCHAR(32)   NOT NULL,
    from_state     VARCHAR(16)   NULL,
    to_state       VARCHAR(16)   NULL,
    actor_type     VARCHAR(16)   NOT NULL,
    actor_uuid     CHAR(36)      NULL,
    outcome        VARCHAR(16)   NOT NULL,
    receipt_state  VARCHAR(16)   NULL,
    balance_before DECIMAL(20,4) NULL,
    balance_after  DECIMAL(20,4) NULL,
    note           VARCHAR(500)  NULL,
    created_at     DATETIME(3)   NOT NULL,
    PRIMARY KEY (tx_id, seq),
    KEY idx_economy_event_created (created_at),
    CONSTRAINT fk_economy_event_tx FOREIGN KEY (tx_id) REFERENCES economy_transactions (tx_id),
    CONSTRAINT ck_economy_event_seq CHECK (seq >= 1),
    CONSTRAINT ck_economy_event_actor CHECK (actor_type IN ('PLAYER', 'SYSTEM', 'ADMIN', 'CONSOLE')),
    CONSTRAINT ck_economy_event_actor_uuid CHECK (
        (actor_type IN ('PLAYER', 'ADMIN') AND actor_uuid IS NOT NULL)
        OR (actor_type IN ('SYSTEM', 'CONSOLE') AND actor_uuid IS NULL)),
    CONSTRAINT ck_economy_event_outcome CHECK (outcome IN ('OK', 'FAILED', 'UNKNOWN', 'INFO')),
    CONSTRAINT ck_economy_event_receipt CHECK (
        receipt_state IS NULL OR receipt_state IN ('MISSING', 'DEBITED', 'REFUNDED', 'UNAVAILABLE')),
    CONSTRAINT ck_economy_event_states CHECK (
        (from_state IS NULL OR from_state IN ('INTENT', 'CONFIRMED', 'CANCELLED'))
        AND (to_state IS NULL OR to_state IN ('INTENT', 'CONFIRMED', 'CANCELLED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
