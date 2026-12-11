CREATE TABLE IF NOT EXISTS player_quick_access (
    player_uuid   CHAR(36)    NOT NULL,
    scope         VARCHAR(64) NOT NULL,
    kind          CHAR(1)     NOT NULL,
    position      INT         NOT NULL,
    item_id       VARCHAR(64) NOT NULL,
    PRIMARY KEY (player_uuid, scope, kind, position)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
