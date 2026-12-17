package kr.shkworld.shktown.service.alpha;

import kr.shkworld.shktown.core.alpha.PlayEventQueue;
import kr.shkworld.shktown.persistence.alpha.PlayEventStorage;
import kr.shkworld.shktown.testsupport.SwitchableDataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** 이벤트 기록기: 대기열에 모아 비동기로 쓰고, 어떤 실패도 호출한 쪽으로 던지지 않는다 (ADATA-REQ-002). */
class PlayEventRecorderTest {
    private final List<LogRecord> warnings = new ArrayList<>();
    private final Logger logger = Logger.getAnonymousLogger();
    private final PlayEventStorage storage = new PlayEventStorage();
    private final UUID id = UUID.randomUUID();
    private SwitchableDataSource source;
    private AlphaDataWriter writer;
    private PlayEventQueue queue;
    private PlayEventRecorder recorder;

    @BeforeEach
    void setUp() throws Exception {
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                synchronized (warnings) {
                    warnings.add(record);
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        source = new SwitchableDataSource(db);
        storage.initialize(source);
        writer = new AlphaDataWriter(source, logger);
        queue = new PlayEventQueue(3);
        recorder = new PlayEventRecorder(writer, storage, queue, () -> 5_000L, logger);
    }

    private List<String> stored() throws Exception {
        var rows = new ArrayList<String>();
        try (var c = source.getConnection(); var s = c.createStatement(); var r = s.executeQuery(
                "SELECT occurred_at, kind, detail, world, x, y, z FROM play_events ORDER BY event_id")) {
            while (r.next()) {
                rows.add(r.getLong(1) + "|" + r.getString(2) + "|" + r.getString(3) + "|" + r.getString(4) + "|"
                        + r.getInt(5) + "|" + r.getInt(6) + "|" + r.getInt(7));
            }
        }
        return rows;
    }

    @Test
    void recordedEventsAreWrittenWithTheBlockLocation() throws Exception {
        var player = FakePlayers.at(id, "world", 10.9, 64.0, -0.5);

        recorder.record(player, "gui_open", "WorkbenchMenu");
        recorder.record(player, "revive", null);
        recorder.flush();
        writer.close(Duration.ofSeconds(5));

        assertEquals(List.of("5000|gui_open|WorkbenchMenu|world|10|64|-1", "5000|revive|null|world|10|64|-1"), stored());
    }

    @Test
    void invalidKindIsLoggedAndSwallowed() throws Exception {
        var player = FakePlayers.at(id, "world", 0, 0, 0);

        assertDoesNotThrow(() -> recorder.record(player, "Bad Kind!", null));
        recorder.flush();
        writer.close(Duration.ofSeconds(5));

        assertEquals(List.of(), stored());
        synchronized (warnings) {
            assertEquals(1, warnings.size());
        }
    }

    @Test
    void aFullQueueDropsEventsAndWarnsOnceAtFlush() throws Exception {
        var player = FakePlayers.at(id, "world", 0, 0, 0);

        for (int i = 0; i < 5; i++) {
            recorder.record(player, "command", "c" + i);
        }
        recorder.flush();
        writer.close(Duration.ofSeconds(5));

        assertEquals(3, stored().size(), "가득 차기 전의 3건만 남는다");
        synchronized (warnings) {
            assertEquals(1, warnings.size(), "버린 건수를 한 번 알린다");
        }
    }

    @Test
    void databaseFailureOnlyWarnsAndNeverThrows() {
        var player = FakePlayers.at(id, "world", 0, 0, 0);
        source.down = true;

        assertDoesNotThrow(() -> {
            recorder.record(player, "faint", "fall");
            recorder.flush();
        });
        writer.close(Duration.ofSeconds(5));

        synchronized (warnings) {
            assertEquals(1, warnings.size());
        }
    }

    @Test
    void flushWithNothingQueuedWritesNothing() throws Exception {
        recorder.flush();
        writer.close(Duration.ofSeconds(5));

        assertEquals(List.of(), stored());
    }
}
