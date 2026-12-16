CREATE TABLE IF NOT EXISTS bank_transfers (
    tx_id          CHAR(36)     NOT NULL,
    sender_uuid    CHAR(36)     NOT NULL,
    receiver_uuid  CHAR(36)     NOT NULL,
    receiver_name  VARCHAR(16)  NOT NULL,
    amount         BIGINT       NOT NULL,
    fee            BIGINT       NOT NULL,
    day_number     BIGINT       NOT NULL,
    created_at     BIGINT       NOT NULL,
    notified       BOOLEAN      NOT NULL DEFAULT FALSE,
    PRIMARY KEY (tx_id),
    KEY idx_bank_transfers_sender (sender_uuid, day_number),
    KEY idx_bank_transfers_receiver (receiver_uuid, created_at),
    CONSTRAINT ck_bank_transfers_amount CHECK (amount > 0 AND fee >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4