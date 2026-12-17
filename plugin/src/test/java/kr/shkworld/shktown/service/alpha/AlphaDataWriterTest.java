package kr.shkworld.shktown.service.alpha;

import kr.shkworld.shktown.testsupport.SwitchableDataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 쓰기 스레드: 실패는 경고뿐이고 던지지 않으며, 같은 경고는 반복하지 않고, 종료 뒤에는 조용히 버린다 (ADATA 원칙: 게임 흐름을 막지 않는다). */
class AlphaDataWriterTest {
    private final List<LogRecord> warnings = new ArrayList<>();
    private final Logger logger = Logger.getAnonymousLogger();

    AlphaDataWriterTest() {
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
    }

    private static SwitchableDataSource database() {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return new SwitchableDataSource(db);
    }

    @Test
    void databaseDownLogsOneWarningForManyWrites() {
        var source = database();
        source.down = true;
        var writer = new AlphaDataWriter(source, logger);

        for (int i = 0; i < 20; i++) {
            writer.write("테스트", c -> {});
        }
        writer.close(Duration.ofSeconds(5));

        synchronized (warnings) {
            assertEquals(1, warnings.size(), "연속 실패는 경고 한 번만");
        }
    }

    @Test
    void failingWorkNeverReachesTheCaller() {
        var writer = new AlphaDataWriter(database(), logger);

        assertDoesNotThrow(() -> writer.write("테스트", c -> {
            throw new IllegalStateException("작업 오류");
        }));
        writer.close(Duration.ofSeconds(5));
        synchronized (warnings) {
            assertEquals(1, warnings.size());
        }
    }

    @Test
    void writesAfterCloseAreDroppedQuietly() {
        var writer = new AlphaDataWriter(database(), logger);
        writer.close(Duration.ofSeconds(1));

        assertDoesNotThrow(() -> writer.write("테스트", c -> {}));
        synchronized (warnings) {
            assertTrue(warnings.isEmpty());
        }
    }

    @Test
    void closeWaitsForQueuedWorkWithinTheTimeLimit() throws Exception {
        var writer = new AlphaDataWriter(database(), logger);
        var done = new CountDownLatch(1);
        writer.write("테스트", c -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            done.countDown();
        });

        writer.close(Duration.ofSeconds(5));

        assertTrue(done.await(0, TimeUnit.MILLISECONDS), "대기 중인 쓰기는 끝난 뒤에 닫힌다");
    }

    @Test
    void closeGivesUpAfterTheTimeLimitWithAWarning() {
        var writer = new AlphaDataWriter(database(), logger);
        writer.write("테스트", c -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });

        writer.close(Duration.ofMillis(100));

        synchronized (warnings) {
            assertEquals(1, warnings.size());
        }
    }
}
