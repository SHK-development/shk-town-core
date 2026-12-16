CREATE TABLE IF NOT EXISTS phone_messages (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    sender_uuid   CHAR(36)     NOT NULL,
    receiver_uuid CHAR(36)     NOT NULL,
    body          VARCHAR(200) NOT NULL,
    created_at    BIGINT       NOT NULL,
    read_at       BIGINT       NULL,
    PRIMARY KEY (id),
    INDEX idx_phone_messages_receiver (receiver_uuid, read_at, created_at),
    INDEX idx_phone_messages_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
