package kr.shkworld.shktown.persistence.alpha;

import kr.shkworld.shktown.core.alpha.PlayEvent;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 플레이 이벤트 저장 (ADATA-REQ-002). H2(MySQL 모드)와 실제 MySQL에서 같은 동작을 확인한다. */
abstract class PlayEventStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private DataSource db;
    private final PlayEventStorage storage = new PlayEventStorage();
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
        storage.initialize(db);
    }

    private List<String> rows() throws Exception {
        var rows = new ArrayList<String>();
        try (var c = db.getConnection(); var s = c.createStatement(); var r = s.executeQuery(
                "SELECT occurred_at, player_uuid, kind, detail, world, x, y, z FROM play_events ORDER BY event_id")) {
            while (r.next()) {
                rows.add(r.getLong(1) + "|" + r.getString(2) + "|" + r.getString(3) + "|" + r.getString(4) + "|"
                        + r.getString(5) + "|" + r.getInt(6) + "|" + r.getInt(7) + "|" + r.getInt(8));
            }
        }
        return rows;
    }

    @Test
    void batchIsStoredInOrderWithNullableDetail() throws Exception {
        var batch = List.of(
                new PlayEvent(1_000, player, "gui_open", "WorkbenchMenu", "world", 1, 64, -2),
                new PlayEvent(2_000, player, "revive", null, "world_nether", 0, 70, 0));

        JdbcTransaction.run(db, c -> { storage.insertAll(c, batch); return null; });

        assertEquals(List.of(
                "1000|" + player + "|gui_open|WorkbenchMenu|world|1|64|-2",
                "2000|" + player + "|revive|null|world_nether|0|70|0"), rows());
    }

    @Test
    void koreanDetailSurvivesTheRoundTrip() throws Exception {
        JdbcTransaction.run(db, c -> {
            storage.insertAll(c, List.of(new PlayEvent(1, player, "command", "벌목", "world", 0, 0, 0)));
            return null;
        });

        assertEquals("1|" + player + "|command|벌목|world|0|0|0", rows().getFirst());
    }

    @Test
    void emptyBatchIsHarmless() throws Exception {
        JdbcTransaction.run(db, c -> { storage.insertAll(c, List.of()); return null; });

        assertEquals(List.of(), rows());
    }
}
