CREATE TABLE IF NOT EXISTS cityhall_advance_delays (
    delay_id    BIGINT      NOT NULL AUTO_INCREMENT,
    player_uuid CHAR(36)    NOT NULL,
    staff_uuid  CHAR(36)    NOT NULL,
    staff_name  VARCHAR(32) NOT NULL,
    created_at  BIGINT      NOT NULL,
    PRIMARY KEY (delay_id),
    KEY idx_cityhall_advance_delays_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
