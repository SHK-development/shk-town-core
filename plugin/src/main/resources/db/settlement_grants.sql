-- 정착 지원금 수령 표 (POLICIES-POL-090 OPEN-005, T-CORE-026). 플레이어마다 한 행: 이 키가 반복 수령을 막는다.
-- 지급 결과(확정·보류)는 economy_transactions(tx_type SETTLEMENT_GRANT)가 들고 있다. 입금하지 못한 것이 확실할 때만 행을 지운다.
CREATE TABLE IF NOT EXISTS settlement_grants (
    player_uuid CHAR(36)      NOT NULL,
    tx_id       CHAR(36)      NOT NULL,
    amount      DECIMAL(20,4) NOT NULL,
    created_at  BIGINT        NOT NULL,
    PRIMARY KEY (player_uuid),
    CONSTRAINT uq_settlement_tx UNIQUE (tx_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
