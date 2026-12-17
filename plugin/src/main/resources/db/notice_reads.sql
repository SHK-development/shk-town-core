CREATE TABLE IF NOT EXISTS notice_reads (
    player_uuid CHAR(36)    NOT NULL,
    notice_id   VARCHAR(32) NOT NULL,
    read_at     BIGINT      NOT NULL,
    PRIMARY KEY (player_uuid, notice_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
