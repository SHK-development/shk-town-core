package kr.shkworld.shktown.persistence.alpha;

import kr.shkworld.shktown.core.alpha.EndReason;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.alpha.PlaySessionStorage.Spot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 접속 세션 저장 (ADATA-REQ-001). H2(MySQL 모드)와 실제 MySQL에서 같은 동작을 확인한다. */
abstract class PlaySessionStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private DataSource db;
    private final PlaySessionStorage storage = new PlaySessionStorage();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    /** 한 줄 요약: joined|left|lastSeen|reason|world|x|y|z|firstJoin (없는 값은 null). */
    private List<String> rows(UUID player) throws SQLException {
        var rows = new ArrayList<String>();
        try (var c = db.getConnection(); var s = c.prepareStatement("SELECT joined_at, left_at, last_seen_at, end_reason,"
                + " world, x, y, z, first_join FROM player_sessions WHERE player_uuid = ? ORDER BY session_id")) {
            s.setString(1, player.toString());
            try (var r = s.executeQuery()) {
                while (r.next()) {
                    var parts = new ArrayList<String>();
                    for (int i = 1; i <= 9; i++) {
                        parts.add(String.valueOf(r.getObject(i)));
                    }
                    rows.add(String.join("|", parts).replace("true", "T").replace("false", "F"));
                }
            }
        }
        return rows;
    }

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
        storage.initialize(db); // 재기동: 이미 있어도 다시 만들지 않는다
    }

    @Test
    void joinOpensARowAndQuitClosesItWithLocationAndReason() throws Exception {
        JdbcTransaction.run(db, c -> { storage.open(c, alice, 1_000, true); return null; });
        assertEquals(List.of("1000|null|1000|null|null|null|null|null|T"), rows(alice));

        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.close(c, alice, 5_000, EndReason.KICK, new Spot("world", 10, 64, -3))));

        assertEquals(List.of("1000|5000|5000|kick|world|10|64|-3|T"), rows(alice));
    }

    @Test
    void closingAgainOrForSomeoneElseChangesNothing() throws Exception {
        JdbcTransaction.run(db, c -> { storage.open(c, alice, 1_000, false); return null; });
        JdbcTransaction.run(db, c -> storage.close(c, alice, 2_000, EndReason.QUIT, new Spot("world", 1, 2, 3)));

        assertFalse(JdbcTransaction.<Boolean>run(db, c -> storage.close(c, alice, 9_000, EndReason.KICK, null)),
                "이미 닫힌 세션은 다시 닫지 않는다");
        assertFalse(JdbcTransaction.<Boolean>run(db, c -> storage.close(c, bob, 9_000, EndReason.QUIT, null)));
        assertEquals(List.of("1000|2000|2000|quit|world|1|2|3|F"), rows(alice));
    }

    @Test
    void closingWithoutALocationLeavesItNull() throws Exception {
        JdbcTransaction.run(db, c -> { storage.open(c, alice, 1_000, false); return null; });
        JdbcTransaction.run(db, c -> storage.close(c, alice, 2_000, EndReason.QUIT, null));

        assertEquals(List.of("1000|2000|2000|quit|null|null|null|null|F"), rows(alice));
    }

    @Test
    void rejoiningAfterQuitCreatesASeparateSession() throws Exception {
        JdbcTransaction.run(db, c -> { storage.open(c, alice, 1_000, true); return null; });
        JdbcTransaction.run(db, c -> storage.close(c, alice, 2_000, EndReason.QUIT, null));
        JdbcTransaction.run(db, c -> { storage.open(c, alice, 3_000, false); return null; });

        assertEquals(2, rows(alice).size());
        assertEquals("3000|null|3000|null|null|null|null|null|F", rows(alice).get(1));
    }

    @Test
    void heartbeatMovesLastSeenOfOpenSessionsOnly() throws Exception {
        JdbcTransaction.run(db, c -> { storage.open(c, alice, 1_000, false); storage.open(c, bob, 1_000, false); return null; });
        JdbcTransaction.run(db, c -> storage.close(c, bob, 2_000, EndReason.QUIT, null));

        JdbcTransaction.run(db, c -> { storage.heartbeat(c, List.of(alice, bob), 7_000); return null; });

        assertEquals("1000|null|7000|null|null|null|null|null|F", rows(alice).getFirst());
        assertEquals("1000|2000|2000|quit|null|null|null|null|F", rows(bob).getFirst(), "닫힌 세션은 그대로");
    }

    @Test
    void leftoverOpenSessionsAreClosedAsCrashAtTheirLastHeartbeat() throws Exception {
        JdbcTransaction.run(db, c -> { storage.open(c, alice, 1_000, false); storage.open(c, bob, 1_000, false); return null; });
        JdbcTransaction.run(db, c -> storage.close(c, bob, 2_000, EndReason.QUIT, null));
        JdbcTransaction.run(db, c -> { storage.heartbeat(c, List.of(alice), 4_000); return null; });

        assertEquals(1, JdbcTransaction.<Integer>run(db, c -> storage.closeLeftovers(c, EndReason.CRASH)));

        assertEquals(List.of("1000|4000|4000|crash|null|null|null|null|F"), rows(alice),
                "종료 시각은 마지막 생존 시각이고 사유는 crash");
        assertEquals(List.of("1000|2000|2000|quit|null|null|null|null|F"), rows(bob));
        assertEquals(0, JdbcTransaction.<Integer>run(db, c -> storage.closeLeftovers(c, EndReason.CRASH)), "두 번째는 닫을 것이 없다");
    }

    @Test
    void shutdownClosesEveryOpenSession() throws Exception {
        JdbcTransaction.run(db, c -> { storage.open(c, alice, 1_000, false); storage.open(c, bob, 1_500, false); return null; });

        assertEquals(2, JdbcTransaction.<Integer>run(db, c -> storage.closeAll(c, 8_000, EndReason.SHUTDOWN)));

        assertEquals(List.of("1000|8000|8000|shutdown|null|null|null|null|F"), rows(alice));
        assertEquals(List.of("1500|8000|8000|shutdown|null|null|null|null|F"), rows(bob));
    }
}
