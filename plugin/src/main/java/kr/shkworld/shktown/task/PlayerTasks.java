package kr.shkworld.shktown.task;

import kr.shkworld.shktown.core.common.BusyMarks;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 플레이어 요청의 DB 작업을 비동기 스레드에서 실행하고 결과를 메인 스레드 콜백으로 돌려준다.
 * 작업 중인 플레이어는 {@link #busy}로 표시된다 (메인 스레드에서만 접근). 같은 플레이어의 작업이 겹칠 수 있으므로
 * (예: 승급 중 낚시 보상 저장) 표시는 작업 수로 센다. 먼저 끝난 작업이 다른 작업의 표시를 지우지 않는다 (M5).
 *
 * <p>작업 하나는 연결을 최대 하나만 쓴다 (코드 리뷰 R1-④): {@link #run}은 연결을 하나 열어 넘겨 주므로 그 안에서
 * 다시 연결을 열면 안 된다. 스스로 연결을 여는 서비스 메서드는 {@link #runSelfConnecting}으로 부른다. 풀 크기가 작을 때
 * 한 작업이 두 연결을 기다리며 서로 막는 일을 없앤다.
 *
 * <p>대기 수는 같은 플러그인의 모든 인스턴스에서 자동으로 합산된다 ({@link #pendingAll}, R1-⑦). 모듈이 늘어도 안전 종료
 * 대기 조건에서 빠지지 않는다. 플러그인이 꺼지는 중이면 콜백을 실행하지 않고, 버린 결과는 로그로 남긴다 (R1-③).
 */
public final class PlayerTasks {
    @FunctionalInterface
    public interface Query<T> {
        T execute(Connection connection) throws SQLException;
    }

    /** 스스로 연결을 열고 닫는 작업 (예: 연결을 받지 않는 서비스 메서드). */
    @FunctionalInterface
    public interface SelfConnecting<T> {
        T execute() throws SQLException;
    }

    /** 플러그인별 결과 콜백이 끝나지 않은 작업 수의 합. 인스턴스를 만들 때 자동으로 등록된다. */
    private static final Map<Object, AtomicInteger> PENDING_BY_OWNER = new ConcurrentHashMap<>();

    private final Executor async;
    private final Executor main;
    private final BooleanSupplier enabled;
    private final Logger logger;
    private final DataSource dataSource;
    private final BusyMarks busy = new BusyMarks();
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicInteger ownerPending;

    public PlayerTasks(JavaPlugin plugin, DataSource dataSource) {
        this(plugin,
                task -> plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task),
                task -> plugin.getServer().getScheduler().runTask(plugin, task),
                plugin::isEnabled, plugin.getLogger(), dataSource);
    }

    /** 테스트용: 스레드와 활성 상태를 직접 준다. {@code owner}가 같은 인스턴스끼리 대기 수를 합산한다. */
    PlayerTasks(Object owner, Executor async, Executor main, BooleanSupplier enabled, Logger logger,
                DataSource dataSource) {
        this.async = async;
        this.main = main;
        this.enabled = enabled;
        this.logger = logger;
        this.dataSource = dataSource;
        this.ownerPending = PENDING_BY_OWNER.computeIfAbsent(owner, ignored -> new AtomicInteger());
    }

    /** 이 플러그인의 모든 {@code PlayerTasks}에서 결과 콜백이 아직 끝나지 않은 작업 수 (안전 종료 대기 조건). */
    public static int pendingAll(Plugin plugin) {
        var count = PENDING_BY_OWNER.get(plugin);
        return count == null ? 0 : count.get();
    }

    /**
     * 플레이어 요청이 아닌 비동기 작업(관리자 명령의 DB 조회·기록, 국고 기록 등)을 안전 종료 대기 수({@link #pendingAll})에
     * 넣어 실행한다 (T-CORE-022): 플러그인이 꺼지기 전에 작업 안의 DB 트랜잭션이 끝난다. 메인 스레드 후속(안내 문구 등)은
     * 작업 안에서 직접 예약하며, 종료 중이면 그 안내만 유실될 수 있다. 작업에서 난 예외는 로그로 남긴다.
     */
    public static void background(JavaPlugin plugin, Runnable task) {
        background(plugin, job -> plugin.getServer().getScheduler().runTaskAsynchronously(plugin, job), plugin.getLogger(),
                task);
    }

    /** 테스트용: 스레드를 직접 준다. */
    static void background(Object owner, Executor async, Logger logger, Runnable task) {
        var count = PENDING_BY_OWNER.computeIfAbsent(owner, ignored -> new AtomicInteger());
        count.incrementAndGet();
        try {
            async.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException error) {
                    logger.log(Level.WARNING, "비동기 작업 실패", error);
                } finally {
                    count.decrementAndGet();
                }
            });
        } catch (RuntimeException error) {
            count.decrementAndGet();
            throw error;
        }
    }

    static int pendingAllOf(Object owner) {
        var count = PENDING_BY_OWNER.get(owner);
        return count == null ? 0 : count.get();
    }

    public boolean busy(UUID id) {
        return busy.busy(id);
    }

    /** 이 인스턴스에서 결과 콜백이 아직 끝나지 않은 작업 수. */
    public int pending() {
        return pending.get();
    }

    public <T> void run(Player player, Query<T> query, Consumer<T> success, Runnable failure) {
        run(player.getUniqueId(), query, success, failure);
    }

    /** 플레이어가 접속해 있지 않아도 끝까지 기록해야 하는 작업용 (예: 출금 후 결과 기록). 연결은 이 클래스가 연다. */
    public <T> void run(UUID id, Query<T> query, Consumer<T> success, Runnable failure) {
        submit(id, () -> {
            try (var connection = dataSource.getConnection()) {
                return query.execute(connection);
            }
        }, success, failure);
    }

    /** 연결을 스스로 여는 작업. 여기서는 연결을 열지 않으므로 작업 하나가 연결을 두 개 잡지 않는다. */
    public <T> void runSelfConnecting(UUID id, SelfConnecting<T> work, Consumer<T> success, Runnable failure) {
        submit(id, work, success, failure);
    }

    private <T> void submit(UUID id, SelfConnecting<T> work, Consumer<T> success, Runnable failure) {
        busy.mark(id);
        increment();
        try {
            async.execute(() -> execute(id, work, success, failure));
        } catch (RuntimeException error) {
            busy.unmark(id);
            decrement();
            throw error;
        }
    }

    private <T> void execute(UUID id, SelfConnecting<T> work, Consumer<T> success, Runnable failure) {
        T value;
        try {
            value = work.execute();
        } catch (Throwable error) {
            // Error도 처리한다: 콜백을 보내지 않으면 busy가 해제되지 않아 재시작 전까지 요청을 못 한다 (S9 L3).
            logger.log(Level.WARNING, "플레이어 DB 작업 실패: " + id, error);
            complete(id, false, failure);
            if (error instanceof VirtualMachineError fatal) {
                throw fatal;
            }
            return;
        }
        complete(id, true, () -> success.accept(value));
    }

    private void complete(UUID id, boolean succeeded, Runnable callback) {
        if (!enabled.getAsBoolean()) {
            dropped(id, succeeded);
            decrement();
            return;
        }
        try {
            main.execute(() -> {
                try {
                    busy.unmark(id);
                    // 비활성화 중 남은 콜백은 실행하지 않는다 (종료 기록의 전제: 비활성화 후 재료를 건드리지 않음).
                    if (enabled.getAsBoolean()) {
                        callback.run();
                    } else {
                        dropped(id, succeeded);
                    }
                } finally {
                    decrement();
                }
            });
        } catch (RuntimeException error) {
            // 그 사이 플러그인이 꺼져 예약이 거부됨.
            dropped(id, succeeded);
            decrement();
        }
    }

    /** DB 작업은 끝났지만 종료 중이라 메인 스레드 후속 처리(지급·안내 등)를 하지 않았다. 운영자가 대조할 수 있게 남긴다. */
    private void dropped(UUID id, boolean succeeded) {
        logger.warning("종료 중이라 DB 작업 결과의 후속 처리를 하지 않았습니다: player=" + id + ", 작업 " + (succeeded ? "성공" : "실패"));
    }

    private void increment() {
        pending.incrementAndGet();
        ownerPending.incrementAndGet();
    }

    private void decrement() {
        pending.decrementAndGet();
        ownerPending.decrementAndGet();
    }
}
