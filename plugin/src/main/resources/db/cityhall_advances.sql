CREATE TABLE IF NOT EXISTS cityhall_advances (
    advance_id  BIGINT      NOT NULL AUTO_INCREMENT,
    player_uuid CHAR(36)    NOT NULL,
    reason      VARCHAR(32) NOT NULL,
    created_at  BIGINT      NOT NULL,
    PRIMARY KEY (advance_id),
    KEY idx_cityhall_advances_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
