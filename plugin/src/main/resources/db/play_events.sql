CREATE TABLE IF NOT EXISTS play_events (
    event_id    BIGINT      NOT NULL AUTO_INCREMENT,
    occurred_at BIGINT      NOT NULL,
    player_uuid CHAR(36)    NOT NULL,
    kind        VARCHAR(24) NOT NULL,
    detail      VARCHAR(64) NULL,
    world       VARCHAR(64) NOT NULL,
    x           INT         NOT NULL,
    y           INT         NOT NULL,
    z           INT         NOT NULL,
    PRIMARY KEY (event_id),
    KEY idx_play_events_kind (kind, occurred_at),
    KEY idx_play_events_player (player_uuid, occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
