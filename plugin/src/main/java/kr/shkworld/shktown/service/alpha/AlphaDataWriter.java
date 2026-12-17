package kr.shkworld.shktown.service.alpha;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 알파 데이터 기록의 DB 쓰기 전용 스레드 하나. 작업을 낸 순서대로 실행하므로 "접속 → 종료" 같은 순서가 지켜진다.
 * 게임 흐름을 막지 않는 보조 기록이라 실패하면 경고만 남기고 버린다 (경고가 쌓이지 않게 {@link #WARN_INTERVAL_MILLIS}마다 한 번).
 */
final class AlphaDataWriter {
    @FunctionalInterface
    interface Work {
        void run(Connection connection) throws SQLException;
    }

    static final long WARN_INTERVAL_MILLIS = 60_000L;

    private final DataSource dataSource;
    private final Logger logger;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "shktown-alpha-data");
        thread.setDaemon(true);
        return thread;
    });
    private long lastWarnAt = Long.MIN_VALUE;
    private int suppressed;

    AlphaDataWriter(DataSource dataSource, Logger logger) {
        this.dataSource = dataSource;
        this.logger = logger;
    }

    /** 쓰기 스레드에서 연결 하나로 실행한다. 이미 닫혔으면 버린다. 어디서 불러도 예외를 던지지 않는다. */
    void write(String what, Work work) {
        try {
            executor.execute(() -> {
                try (var connection = dataSource.getConnection()) {
                    work.run(connection);
                } catch (SQLException | RuntimeException error) {
                    warn(what, error);
                }
            });
        } catch (RejectedExecutionException closed) {
            // 종료 중: 기록하지 않는다
        }
    }

    /** 새 작업을 받지 않고 남은 작업을 {@code timeout}까지 기다린다. 못 끝낸 작업은 버린다. */
    void close(Duration timeout) {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                int dropped = executor.shutdownNow().size();
                logger.warning("[알파 데이터] 종료 시간 안에 기록을 마치지 못했습니다 (버린 작업 " + dropped + "건).");
            }
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private synchronized void warn(String what, Exception error) {
        long now = System.currentTimeMillis();
        if (lastWarnAt != Long.MIN_VALUE && now - lastWarnAt < WARN_INTERVAL_MILLIS) {
            suppressed++;
            return;
        }
        logger.log(Level.WARNING, "[알파 데이터] " + what + " 기록 실패" + (suppressed > 0 ? " (그동안 같은 경고 " + suppressed + "건 생략)" : "")
                + ": " + error.getMessage(), error);
        lastWarnAt = now;
        suppressed = 0;
    }
}
