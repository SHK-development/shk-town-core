CREATE TABLE IF NOT EXISTS market_breaker_events (
    breaker_id   VARCHAR(32)   NOT NULL,
    seq          INT           NOT NULL,
    event_type   VARCHAR(16)   NOT NULL,
    trip_id      CHAR(36)      NULL,
    actor_type   VARCHAR(16)   NOT NULL,
    actor_uuid   CHAR(36)      NULL,
    note         VARCHAR(500)  NULL,
    occurred_at  DATETIME(3)   NOT NULL,
    created_at   DATETIME(3)   NOT NULL,
    PRIMARY KEY (breaker_id, seq),
    CONSTRAINT uq_market_breaker_trip UNIQUE (trip_id),
    CONSTRAINT fk_market_breaker_event FOREIGN KEY (breaker_id) REFERENCES market_breaker (breaker_id),
    CONSTRAINT ck_market_breaker_event_seq CHECK (seq >= 1),
    CONSTRAINT ck_market_breaker_event_type CHECK (event_type IN ('AUTO_TRIP', 'MANUAL_TRIP', 'RESET')),
    CONSTRAINT ck_market_breaker_event_trip CHECK ((event_type = 'RESET') = (trip_id IS NULL)),
    CONSTRAINT ck_market_breaker_event_actor CHECK (actor_type IN ('SYSTEM', 'ADMIN', 'CONSOLE')),
    CONSTRAINT ck_market_breaker_event_actor_uuid CHECK ((actor_type = 'ADMIN') = (actor_uuid IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
