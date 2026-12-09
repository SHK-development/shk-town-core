package kr.shkworld.shktown.persistence;

import kr.shkworld.shktown.testsupport.SwitchableDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 개인 설정 저장 계약: 없으면 비어 있고, 저장하면 덮어쓰며, 플레이어와 키는 서로 섞이지 않는다. */
abstract class PlayerSettingsStorageContract {
    SwitchableDataSource db;
    PlayerSettingsStorage storage = new PlayerSettingsStorage();
    UUID player = UUID.randomUUID();

    abstract DataSource newDatabase() throws SQLException;

    @BeforeEach
    void setUpDatabase() throws Exception {
        db = new SwitchableDataSource(newDatabase());
        storage.initialize(db);
    }

    @Test
    void missingSettingIsEmptySoCallerAppliesItsDefault() throws Exception {
        try (var connection = db.getConnection()) {
            assertTrue(storage.find(connection, player, "farming.protect-unripe").isEmpty());
        }
    }

    @Test
    void saveOverwritesAndKeepsOneRowPerPlayerAndKey() throws Exception {
        try (var connection = db.getConnection()) {
            storage.save(connection, player, "farming.protect-unripe", "false", 1L);
            storage.save(connection, player, "farming.protect-unripe", "true", 2L);
            assertEquals("true", storage.find(connection, player, "farming.protect-unripe").orElseThrow());
            try (var rows = connection.createStatement().executeQuery("SELECT COUNT(*) FROM player_settings")) {
                rows.next();
                assertEquals(1, rows.getInt(1));
            }
        }
    }

    @Test
    void settingsAreIsolatedByPlayerAndKey() throws Exception {
        var other = UUID.randomUUID();
        try (var connection = db.getConnection()) {
            storage.save(connection, player, "a", "1", 1L);
            storage.save(connection, player, "b", "2", 1L);
            storage.save(connection, other, "a", "3", 1L);
            assertEquals("1", storage.find(connection, player, "a").orElseThrow());
            assertEquals("2", storage.find(connection, player, "b").orElseThrow());
            assertEquals("3", storage.find(connection, other, "a").orElseThrow());
            assertTrue(storage.find(connection, other, "b").isEmpty());
        }
    }
}
