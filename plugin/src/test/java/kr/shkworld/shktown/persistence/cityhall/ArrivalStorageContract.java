package kr.shkworld.shktown.persistence.cityhall;

import kr.shkworld.shktown.core.cityhall.Arrival;
import kr.shkworld.shktown.core.cityhall.Arrival.Stage;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 전입 상태 저장 (CITYHALL-REQ-003, AC-004). H2(MySQL 모드)와 실제 MySQL에서 같은 동작을 확인한다. */
abstract class ArrivalStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private DataSource db;
    private final ArrivalStorage storage = new ArrivalStorage();
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
    }

    @Test
    void startTimeSurvivesARestart() throws Exception {
        var waiting = Arrival.start(player, 1, 1_000);
        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, waiting, 1_000)));

        var restarted = new ArrivalStorage();
        restarted.initialize(db);
        try (var c = db.getConnection()) {
            assertEquals(Optional.of(waiting), restarted.find(c, player), "재기동 뒤에도 대기와 시작 시각 그대로");
            assertEquals(Optional.empty(), restarted.find(c, UUID.randomUUID()));
        }
    }

    @Test
    void finishingTheTutorialAgainKeepsTheFirstStart() throws Exception {
        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 1, 1_000), 1_000)));

        assertFalse(JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 0, 9_000), 9_000)),
                "튜토리얼 완료가 다시 와도 처음 기록을 유지 (5분을 새로 세지 않는다)");
        try (var c = db.getConnection()) {
            assertEquals(new Arrival(player, Stage.WAITING, 1_000), storage.find(c, player).orElseThrow());
        }
    }

    @Test
    void onlyOneFinishWinsWhenGuideAndAdvanceOverlap() throws Exception {
        var staff = UUID.randomUUID();
        JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 1, 1_000), 1_000));

        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, player, Stage.GUIDED, staff, 2_000)));
        assertFalse(JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, player, Stage.ADVANCED, null, 2_001)),
                "먼저 안내됐으면 심화로 바뀌지 않는다");
        try (var c = db.getConnection()) {
            assertEquals(new Arrival(player, Stage.GUIDED, 1_000), storage.find(c, player).orElseThrow());
        }
    }

    @Test
    void anAdvancedStartCannotBeFinishedAgain() throws Exception {
        JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 0, 1_000), 1_000));

        assertFalse(JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, player, Stage.GUIDED, UUID.randomUUID(), 2_000)));
        assertThrows(IllegalArgumentException.class,
                () -> JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, player, Stage.WAITING, null, 2_000)));
    }
}
