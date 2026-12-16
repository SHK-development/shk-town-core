CREATE TABLE IF NOT EXISTS pawn_bundle_exchanges (
    bundle_id    VARCHAR(64) NOT NULL,
    player_uuid  CHAR(36)    NOT NULL,
    item_id      VARCHAR(96) NOT NULL,
    principal    BIGINT      NOT NULL,
    paid         BIGINT      NOT NULL,
    exchanged_at BIGINT      NOT NULL,
    PRIMARY KEY (bundle_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
