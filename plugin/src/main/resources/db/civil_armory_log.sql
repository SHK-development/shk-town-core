CREATE TABLE IF NOT EXISTS civil_armory_log (
    log_id      BIGINT      NOT NULL AUTO_INCREMENT,
    agency      VARCHAR(24) NOT NULL,
    actor_uuid  CHAR(36)    NOT NULL,
    actor_name  VARCHAR(16) NOT NULL,
    action      VARCHAR(8)  NOT NULL,
    alert_level VARCHAR(24) NOT NULL,
    created_at  BIGINT      NOT NULL,
    PRIMARY KEY (log_id),
    KEY idx_civil_armory_log_agency (agency, log_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
