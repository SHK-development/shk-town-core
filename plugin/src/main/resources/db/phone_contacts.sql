CREATE TABLE IF NOT EXISTS phone_contacts (
    owner_uuid   CHAR(36) NOT NULL,
    contact_uuid CHAR(36) NOT NULL,
    blocked      BOOLEAN  NOT NULL DEFAULT FALSE,
    created_at   BIGINT   NOT NULL,
    PRIMARY KEY (owner_uuid, contact_uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
