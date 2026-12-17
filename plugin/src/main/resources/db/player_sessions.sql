CREATE TABLE IF NOT EXISTS player_sessions (
    session_id   BIGINT      NOT NULL AUTO_INCREMENT,
    player_uuid  CHAR(36)    NOT NULL,
    joined_at    BIGINT      NOT NULL,
    left_at      BIGINT      NULL,
    last_seen_at BIGINT      NOT NULL,
    end_reason   VARCHAR(16) NULL,
    world        VARCHAR(64) NULL,
    x            INT         NULL,
    y            INT         NULL,
    z            INT         NULL,
    first_join   BOOLEAN     NOT NULL DEFAULT FALSE,
    PRIMARY KEY (session_id),
    KEY idx_player_sessions_player (player_uuid, joined_at),
    KEY idx_player_sessions_open (left_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
