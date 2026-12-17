package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.persistence.living.DexContent;
import kr.shkworld.shktown.persistence.living.LifeRecords;
import kr.shkworld.shktown.testsupport.SwitchableDataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 기록 창구: 지급 뒤 한 번 부르면 비동기 쓰기로 남고, 어떤 실패도 호출한 쪽(보상 흐름)에 예외를 던지지 않고 로그만 남긴다. */
class AsyncDexRecorderTest {
    private final List<LogRecord> logs = new ArrayList<>();
    private final List<Runnable> queued = new ArrayList<>();
    private SwitchableDataSource db;
    private LifeRecords records;
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        var h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new SwitchableDataSource(h2);
        records = new LifeRecords();
        records.initialize(db);
    }

    private AsyncDexRecorder recorder(Consumer<Runnable> background) {
        var logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record);
            }

            @Override
            public void flush() { }

            @Override
            public void close() { }
        });
        return new AsyncDexRecorder(db, records, background, logger);
    }

    private LifeRecords.Stats stats(DexContent content) throws Exception {
        try (var c = db.getConnection()) {
            return records.stats(c, player, content);
        }
    }

    @Test
    void recordIsScheduledNotRunInline_andThenWritesTriesSuccessAndItems() throws Exception {
        var recorder = recorder(queued::add);
        recorder.record(player, DexContent.MINING, true, Map.of("shktown:iron_ore", 3));

        assertEquals(1, queued.size());
        assertEquals(LifeRecords.Stats.EMPTY, stats(DexContent.MINING)); // 호출한 스레드는 DB를 쓰지 않았다
        queued.getFirst().run();
        assertEquals(new LifeRecords.Stats(1, 1, Map.of("shktown:iron_ore", 3L)), stats(DexContent.MINING));
        assertTrue(logs.isEmpty());
    }

    @Test
    void failedAttemptCountsTriesOnly() throws Exception {
        var recorder = recorder(Runnable::run);
        recorder.record(player, DexContent.COOKING, false, Map.of());
        recorder.record(player, DexContent.COOKING, true, Map.of("shktown:stew", 1));
        assertEquals(new LifeRecords.Stats(2, 1, Map.of("shktown:stew", 1L)), stats(DexContent.COOKING));
    }

    @Test
    void mapChangedAfterTheCallDoesNotChangeWhatIsRecorded() throws Exception {
        var recorder = recorder(queued::add);
        var items = new HashMap<String, Integer>(Map.of("shktown:wheat", 2));
        recorder.record(player, DexContent.FARMING, true, items);
        items.put("shktown:wheat", 99);
        items.put("shktown:corn", 1);
        queued.getFirst().run();
        assertEquals(new LifeRecords.Stats(1, 1, Map.of("shktown:wheat", 2L)), stats(DexContent.FARMING));
    }

    @Test
    void fishingGoesThroughTheSameRecorderIntoTheDeployedTables() throws Exception {
        recorder(Runnable::run).record(player, DexContent.FISHING, true, Map.of("shktown:carp", 1));
        assertEquals(new LifeRecords.Stats(1, 1, Map.of("shktown:carp", 1L)), stats(DexContent.FISHING));
    }

    @Test
    void databaseFailureOnlyLogsAndTheCallerNeverSeesIt() throws Exception {
        var recorder = recorder(Runnable::run);
        db.down = true;
        recorder.record(player, DexContent.MINING, true, Map.of("shktown:iron_ore", 3)); // 던지지 않는다
        db.down = false;

        assertEquals(1, logs.size());
        assertEquals(Level.WARNING, logs.getFirst().getLevel());
        var message = logs.getFirst().getMessage();
        // 사람이 나중에 손으로 복구할 수 있도록 누구의 무엇인지 남긴다
        assertTrue(message.contains(player.toString()) && message.contains("mining") && message.contains("shktown:iron_ore"), message);
        assertEquals(LifeRecords.Stats.EMPTY, stats(DexContent.MINING));
    }

    @Test
    void rejectedScheduleLogsInsteadOfThrowing() {
        var recorder = recorder(task -> {
            throw new IllegalStateException("서버 종료 중");
        });
        recorder.record(player, DexContent.SKINNING, true, Map.of("shktown:beef", 1));
        assertEquals(1, logs.size());
        assertEquals(Level.WARNING, logs.getFirst().getLevel());
    }

    @Test
    void halfWrittenRecordIsRolledBack() throws Exception {
        var recorder = recorder(Runnable::run);
        // item_id가 열 길이를 넘으면 쓰기가 실패한다: 시도 수만 올라간 반쪽 기록이 남으면 안 된다
        recorder.record(player, DexContent.MINING, true, Map.of("shktown:" + "x".repeat(200), 1));
        assertEquals(1, logs.size());
        assertEquals(LifeRecords.Stats.EMPTY, stats(DexContent.MINING));
    }

    @Test
    void noneRecorderDoesNothing() {
        DexRecorder.NONE.record(player, DexContent.MINING, true, Map.of("a", 1));
        assertTrue(queued.isEmpty() && logs.isEmpty());
    }
}
