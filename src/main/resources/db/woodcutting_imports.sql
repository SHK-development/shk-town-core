CREATE TABLE IF NOT EXISTS woodcutting_imports (
    player_uuid CHAR(36) NOT NULL PRIMARY KEY,
    imported    BOOLEAN  NOT NULL
) ENGINE=InnoDB;
