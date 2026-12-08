CREATE TABLE IF NOT EXISTS market_breaker (
    breaker_id  VARCHAR(32)   NOT NULL,
    state       VARCHAR(16)   NOT NULL,
    version     INT           NOT NULL,
    reason      VARCHAR(500)  NULL,
    updated_at  DATETIME(3)   NOT NULL,
    PRIMARY KEY (breaker_id),
    CONSTRAINT ck_market_breaker_state CHECK (state IN ('ALLOWED', 'BLOCKED')),
    CONSTRAINT ck_market_breaker_version CHECK (version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
