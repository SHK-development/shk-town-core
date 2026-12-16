-- 폐지한 라이센스의 행 보관 (POLICIES-POL-090 OPEN-016: 채집 라이센스 폐지, 개발자 승인 2026-12-16).
-- 지우기 전에 원래 표·값을 그대로 남긴다. 복구가 필요하면 이 표에서 되돌린다. 자동으로 지우지 않는다.
CREATE TABLE IF NOT EXISTS retired_license_rows (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    source_table VARCHAR(64)  NOT NULL,
    player_uuid  CHAR(36)     NOT NULL,
    license_id   VARCHAR(64)  NOT NULL,
    grade        SMALLINT     NULL,
    grade_code   VARCHAR(16)  NULL,
    experience   INT          NULL,
    tier         VARCHAR(16)  NULL,
    day_number   BIGINT       NULL,
    reason       VARCHAR(128) NOT NULL,
    retired_at   BIGINT       NOT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
