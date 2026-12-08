package kr.shkworld.shktown.task;

import kr.shkworld.shktown.core.common.BusyMarks;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * 플레이어 요청의 DB 작업을 비동기 스레드에서 실행하고 결과를 메인 스레드 콜백으로 돌려준다.
 * 작업 중인 플레이어는 {@link #busy}로 표시된다 (메인 스레드에서만 접근). 같은 플레이어의 작업이 겹칠 수 있으므로
 * (예: 승급 중 낚시 보상 저장) 표시는 작업 수로 센다. 먼저 끝난 작업이 다른 작업의 표시를 지우지 않는다 (M5).
 * 플러그인이 꺼지는 중이면 콜백을 실행하지 않는다.
 *
 * <p>{@link #pending()}은 결과 콜백이 아직 끝나지 않은 작업 수다 (안전 종료 대기 조건). 콜백 안에서 이어지는
 * 작업을 시작하면 그 작업이 먼저 계수되므로 중간에 0이 되지 않는다.
 */
public final class PlayerTasks {
    @FunctionalInterface
    public interface Query<T> {
        T execute(Connection connection) throws SQLException;
    }

    private final JavaPlugin plugin;
    private final DataSource dataSource;
    private final BusyMarks busy = new BusyMarks();
    private final AtomicInteger pending = new AtomicInteger();

    public PlayerTasks(JavaPlugin plugin, DataSource dataSource) {
        this.plugin = plugin;
        this.dataSource = dataSource;
    }

    public boolean busy(UUID id) {
        return busy.busy(id);
    }

    private void mark(UUID id) {
        busy.mark(id);
    }

    private void unmark(UUID id) {
        busy.unmark(id);
    }

    /** 결과 콜백이 아직 끝나지 않은 작업 수. */
    public int pending() {
        return pending.get();
    }

    public <T> void run(Player player, Query<T> query, Consumer<T> success, Runnable failure) {
        run(player.getUniqueId(), query, success, failure);
    }

    /** 플레이어가 접속해 있지 않아도 끝까지 기록해야 하는 작업용 (예: 출금 후 결과 기록). */
    public <T> void run(UUID id, Query<T> query, Consumer<T> success, Runnable failure) {
        mark(id);
        pending.incrementAndGet();
        try {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> execute(id, query, success, failure));
        } catch (RuntimeException error) {
            unmark(id);
            pending.decrementAndGet();
            throw error;
        }
    }

    private <T> void execute(UUID id, Query<T> query, Consumer<T> success, Runnable failure) {
        T value;
        try (var connection = dataSource.getConnection()) {
            value = query.execute(connection);
        } catch (Throwable error) {
            // Error도 처리한다: 콜백을 보내지 않으면 busy가 해제되지 않아 재시작 전까지 요청을 못 한다 (S9 L3).
            plugin.getLogger().log(Level.WARNING, "플레이어 DB 작업 실패: " + id, error);
            complete(id, failure);
            if (error instanceof VirtualMachineError fatal) {
                throw fatal;
            }
            return;
        }
        complete(id, () -> success.accept(value));
    }

    private void complete(UUID id, Runnable callback) {
        if (!plugin.isEnabled()) {
            pending.decrementAndGet();
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    unmark(id);
                    // 비활성화 중 남은 콜백은 실행하지 않는다 (종료 기록의 전제: 비활성화 후 재료를 건드리지 않음).
                    if (plugin.isEnabled()) {
                        callback.run();
                    }
                } finally {
                    pending.decrementAndGet();
                }
            });
        } catch (RuntimeException error) {
            // 그 사이 플러그인이 꺼져 예약이 거부됨.
            pending.decrementAndGet();
        }
    }
}
