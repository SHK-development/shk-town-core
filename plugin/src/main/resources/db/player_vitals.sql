-- 플레이어 능력치 (POLICIES-POL-089 배고픔·목마름). 능력치마다 한 행이라 vitals.yml에 능력치를 더해도 표를 바꾸지 않는다.
-- 경제 자산이 아니므로 강제 종료 때 마지막 저장 이후 변화는 잃어도 되는 쪽이다. 체력은 저장 정책이 정해지면 같은 표를 쓴다.
CREATE TABLE IF NOT EXISTS player_vitals (
    player_uuid CHAR(36)    NOT NULL,
    vital       VARCHAR(32) NOT NULL,
    amount      DOUBLE      NOT NULL,
    updated_at  BIGINT      NOT NULL,
    PRIMARY KEY (player_uuid, vital)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
