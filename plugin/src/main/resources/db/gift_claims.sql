CREATE TABLE IF NOT EXISTS gift_claims (
    gift_id     BIGINT   NOT NULL,
    player_uuid CHAR(36) NOT NULL,
    claimed_at  BIGINT   NOT NULL,
    PRIMARY KEY (gift_id, player_uuid),
    CONSTRAINT fk_gift_claims_gift FOREIGN KEY (gift_id) REFERENCES gift_boxes (gift_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
