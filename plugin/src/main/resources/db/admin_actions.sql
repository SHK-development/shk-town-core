CREATE TABLE IF NOT EXISTS admin_actions (
    action_id    BIGINT       NOT NULL AUTO_INCREMENT,
    actor_type   VARCHAR(8)   NOT NULL,
    actor_uuid   CHAR(36)     NULL,
    actor_name   VARCHAR(64)  NOT NULL,
    source       VARCHAR(8)   NOT NULL,
    action       VARCHAR(48)  NOT NULL,
    target_uuid  CHAR(36)     NULL,
    target       VARCHAR(64)  NULL,
    detail       VARCHAR(200) NOT NULL,
    before_value VARCHAR(500) NULL,
    after_value  VARCHAR(500) NULL,
    reason       VARCHAR(200) NOT NULL,
    created_at   BIGINT       NOT NULL,
    PRIMARY KEY (action_id),
    KEY idx_admin_actions_target (target_uuid, action_id),
    KEY idx_admin_actions_actor (actor_uuid, action_id),
    KEY idx_admin_actions_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
