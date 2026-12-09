CREATE TABLE IF NOT EXISTS gift_boxes (
    gift_id     BIGINT       NOT NULL AUTO_INCREMENT,
    kind        VARCHAR(8)   NOT NULL,
    target_uuid CHAR(36)     NULL,
    item_id     VARCHAR(96)  NOT NULL,
    amount      INT          NOT NULL,
    memo        VARCHAR(100) NULL,
    created_by  VARCHAR(40)  NOT NULL,
    created_at  BIGINT       NOT NULL,
    expires_at  BIGINT       NULL,
    PRIMARY KEY (gift_id),
    KEY idx_gift_boxes_target (target_uuid),
    CONSTRAINT ck_gift_boxes_kind CHECK (
        (kind = 'ALL' AND target_uuid IS NULL) OR (kind = 'TARGET' AND target_uuid IS NOT NULL)),
    CONSTRAINT ck_gift_boxes_amount CHECK (amount BETWEEN 1 AND 64)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
