CREATE TABLE IF NOT EXISTS civil_members (
    player_uuid  CHAR(36)     NOT NULL,
    player_name  VARCHAR(16)  NOT NULL,
    agency       VARCHAR(24)  NOT NULL,
    rank_code    VARCHAR(24)  NOT NULL,
    updated_by   VARCHAR(64)  NOT NULL,
    updated_at   BIGINT       NOT NULL,
    PRIMARY KEY (player_uuid),
    KEY idx_civil_members_agency (agency, rank_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
