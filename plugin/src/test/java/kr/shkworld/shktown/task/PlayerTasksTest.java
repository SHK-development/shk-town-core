package kr.shkworld.shktown.task;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 코드 리뷰 R1: 작업 하나는 연결을 하나만 쓴다(④), 대기 수는 인스턴스를 가로질러 자동 합산된다(⑦),
 * 종료 중 버린 결과는 로그로 남는다(③). 운영과 같은 HikariCP를 <b>풀 크기 1</b>로 띄워 확인한다.
 */
class PlayerTasksTest {
    private HikariDataSource pool;
    private ExecutorService async;
    private final List<LogRecord> logs = java.util.Collections.synchronizedList(new ArrayList<>());
    private Logger logger;

    @BeforeEach
    void setUp() {
        var config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        config.setMaximumPoolSize(1);
        config.setConnectionTimeout(500);
        pool = new HikariDataSource(config);
        async = Executors.newFixedThreadPool(4);
        logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
    }

    @AfterEach
    void tearDown() {
        async.shutdownNow();
        pool.close();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private PlayerTasks tasks(Object owner, AtomicBoolean enabled) {
        return new PlayerTasks(owner, async, Runnable::run, enabled::get, logger, pool);
    }

    @Test
    void manyTasksFinishOnAPoolOfOne() throws Exception {
        var owner = new Object();
        // 작업 접수와 콜백을 한 스레드(서버 메인 스레드 역할)에서 돌린다. BusyMarks는 메인 스레드 전용이라
        // 콜백을 작업 스레드에서 바로 실행하면(Runnable::run) 표시 맵이 경쟁해 콜백이 유실되고 간헐적으로 실패했다.
        var main = Executors.newSingleThreadExecutor();
        try {
            var tasks = new PlayerTasks(owner, async, main, () -> true, logger, pool);
            var results = main.submit(() -> submitMany(tasks)).get(10, TimeUnit.SECONDS);
            for (int i = 0; i < results.size(); i++) {
                assertEquals(i, results.get(i).get(10, TimeUnit.SECONDS));
            }
            assertEquals(0, main.submit(() -> PlayerTasks.pendingAllOf(owner)).get(10, TimeUnit.SECONDS));
        } finally {
            main.shutdownNow();
        }
    }

    private List<CompletableFuture<Integer>> submitMany(PlayerTasks tasks) {
        var results = new ArrayList<CompletableFuture<Integer>>();
        for (int i = 0; i < 20; i++) {
            var done = new CompletableFuture<Integer>();
            int n = i;
            if (i % 2 == 0) {
                tasks.run(UUID.randomUUID(), c -> {
                    try (var s = c.createStatement(); var r = s.executeQuery("SELECT " + n)) {
                        r.next();
                        return r.getInt(1);
                    }
                }, done::complete, () -> done.completeExceptionally(new AssertionError("실패 콜백")));
            } else {
                // 연결을 스스로 여는 서비스 메서드 (전문 라이센스·창고 확장 등)
                tasks.runSelfConnecting(UUID.randomUUID(), () -> {
                    try (var c = pool.getConnection(); var s = c.createStatement(); var r = s.executeQuery("SELECT " + n)) {
                        r.next();
                        return r.getInt(1);
                    }
                }, done::complete, () -> done.completeExceptionally(new AssertionError("실패 콜백")));
            }
            results.add(done);
        }
        return results;
    }

    @Test
    void openingASecondConnectionInsideRunStallsOnAPoolOfOne() throws Exception {
        // 고치기 전 경로(작업이 받은 연결을 두고 서비스가 연결을 또 연다)가 풀 1에서 실패함을 보여 준다.
        // runSelfConnecting이 필요한 이유다.
        var tasks = tasks(new Object(), new AtomicBoolean(true));
        var failed = new CompletableFuture<Boolean>();
        tasks.run(UUID.randomUUID(), c -> {
            try (var second = pool.getConnection()) {
                return true;
            }
        }, ok -> failed.complete(false), () -> failed.complete(true));
        assertTrue(failed.get(10, TimeUnit.SECONDS), "두 번째 연결은 시간 초과로 실패해야 한다");
    }

    @Test
    void pendingIsSummedAcrossInstancesOfTheSameOwner() throws Exception {
        var owner = new Object();
        var enabled = new AtomicBoolean(true);
        var first = tasks(owner, enabled);
        var second = tasks(owner, enabled);
        var release = new CountDownLatch(1);
        var done = new CountDownLatch(2);
        for (var tasks : List.of(first, second)) {
            tasks.runSelfConnecting(UUID.randomUUID(), () -> {
                await(release);
                return 1;
            }, ignored -> done.countDown(), done::countDown);
        }
        assertEquals(2, PlayerTasks.pendingAllOf(owner), "두 인스턴스의 작업이 함께 센다");
        assertEquals(1, first.pending());
        release.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        // 성공 콜백이 작업 스레드에서 감소(finally)보다 먼저 돌므로 0이 될 때까지 기다린다 (불안정 테스트 수정, QA 12-18)
        long until = System.currentTimeMillis() + 10_000;
        while (PlayerTasks.pendingAllOf(owner) > 0 && System.currentTimeMillis() < until) {
            Thread.sleep(10);
        }
        assertEquals(0, PlayerTasks.pendingAllOf(owner));
    }

    @Test
    void backgroundWorkCountsTowardShutdownWaitUntilItFinishes() throws Exception {
        // T-CORE-022: 관리자 명령 등 플레이어와 무관한 비동기 작업도 안전 종료 대기 수에 들어간다
        var owner = new Object();
        var release = new CountDownLatch(1);
        var done = new CountDownLatch(1);
        PlayerTasks.background(owner, async, logger, () -> {
            await(release);
            done.countDown();
        });
        assertEquals(1, PlayerTasks.pendingAllOf(owner), "끝나기 전에는 대기 수에 있다");
        release.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        long until = System.currentTimeMillis() + 10_000;
        while (PlayerTasks.pendingAllOf(owner) > 0 && System.currentTimeMillis() < until) {
            Thread.sleep(10);
        }
        assertEquals(0, PlayerTasks.pendingAllOf(owner));
        PlayerTasks.background(owner, async, logger, () -> {
            throw new IllegalStateException("실패");
        });
        until = System.currentTimeMillis() + 10_000;
        while (PlayerTasks.pendingAllOf(owner) > 0 && System.currentTimeMillis() < until) {
            Thread.sleep(10);
        }
        assertEquals(0, PlayerTasks.pendingAllOf(owner), "실패해도 대기 수가 남지 않는다");
        assertTrue(List.copyOf(logs).stream().anyMatch(r -> r.getMessage().contains("비동기 작업 실패")));
    }

    @Test
    void backgroundWorkRejectedBySchedulerDoesNotStayInShutdownWait() {
        // 예약이 거부되면(플러그인 비활성화 중 등) 바로 대기 수에서 빼고 예외를 그대로 알린다 (QA L2 T-QA-030 권고)
        var owner = new Object();
        java.util.concurrent.Executor rejecting = job -> {
            throw new java.util.concurrent.RejectedExecutionException("예약 거부");
        };
        org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.RejectedExecutionException.class,
                () -> PlayerTasks.background(owner, rejecting, logger, () -> {}));
        assertEquals(0, PlayerTasks.pendingAllOf(owner), "거부된 작업이 대기 수에 남지 않는다");
    }

    @Test
    void resultsDroppedDuringShutdownAreLogged() throws Exception {
        var owner = new Object();
        var enabled = new AtomicBoolean(true);
        var tasks = tasks(owner, enabled);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var callbackRan = new AtomicBoolean(false);
        var player = UUID.randomUUID();
        tasks.runSelfConnecting(player, () -> {
            started.countDown();
            await(release);
            return 1;
        }, ignored -> callbackRan.set(true), () -> callbackRan.set(true));
        assertTrue(started.await(10, TimeUnit.SECONDS));
        enabled.set(false);
        release.countDown();
        long until = System.currentTimeMillis() + 10_000;
        while (PlayerTasks.pendingAllOf(owner) > 0 && System.currentTimeMillis() < until) {
            Thread.sleep(10);
        }
        assertEquals(0, PlayerTasks.pendingAllOf(owner));
        assertFalse(callbackRan.get(), "종료 중에는 후속 처리를 하지 않는다");
        assertTrue(List.copyOf(logs).stream().anyMatch(r -> r.getMessage().contains("후속 처리를 하지 않았습니다")
                && r.getMessage().contains(player.toString())), "버린 결과를 로그로 남긴다");
    }
}
