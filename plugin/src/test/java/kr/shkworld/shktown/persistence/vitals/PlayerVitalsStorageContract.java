package kr.shkworld.shktown.persistence.vitals;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 능력치 저장 계약: 없으면 비어 있고(최대치로 시작), 능력치별로 덮어쓰며, 플레이어끼리 섞이지 않고, 소수를 지킨다. */
abstract class PlayerVitalsStorageContract {
    DataSource db;
    final PlayerVitalsStorage storage = new PlayerVitalsStorage();

    abstract DataSource newDatabase() throws SQLException;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
        storage.initialize(db); // 두 번 불러도 된다 (서버 재기동)
    }

    @Test
    void missingIsEmptyAndSaveOverwritesPerVitalAndPlayer() throws Exception {
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        try (var connection = db.getConnection()) {
            assertTrue(storage.load(connection, a).isEmpty());
            storage.save(connection, a, Map.of("hunger", 42.75, "thirst", 80.0), 1L);
            storage.save(connection, a, Map.of("hunger", 12.5), 2L);
            storage.save(connection, b, Map.of("hunger", 0.0), 2L);
            assertEquals(Map.of("hunger", 12.5, "thirst", 80.0), storage.load(connection, a), "주지 않은 능력치는 그대로");
            assertEquals(Map.of("hunger", 0.0), storage.load(connection, b));
        }
    }
}
