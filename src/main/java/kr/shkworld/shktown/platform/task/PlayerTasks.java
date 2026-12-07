package kr.shkworld.shktown.platform.task;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * 플레이어 요청의 DB 작업을 비동기 스레드에서 실행하고 결과를 메인 스레드 콜백으로 돌려준다.
 * 작업 중인 플레이어는 {@link #busy}로 표시된다 (busy 집합은 메인 스레드에서만 접근).
 * 플러그인이 꺼지는 중이면 콜백을 실행하지 않는다.
 */
public final class PlayerTasks {
    @FunctionalInterface
    public interface Query<T> {
        T execute(Connection connection) throws SQLException;
    }

    private final JavaPlugin plugin;
    private final DataSource dataSource;
    private final Set<UUID> busy = new HashSet<>();

    public PlayerTasks(JavaPlugin plugin, DataSource dataSource) {
        this.plugin = plugin;
        this.dataSource = dataSource;
    }

    public boolean busy(UUID id) {
        return busy.contains(id);
    }

    public <T> void run(Player player, Query<T> query, Consumer<T> success, Runnable failure) {
        run(player.getUniqueId(), query, success, failure);
    }

    /** 플레이어가 접속해 있지 않아도 끝까지 기록해야 하는 작업용 (예: 출금 후 결과 기록). */
    public <T> void run(UUID id, Query<T> query, Consumer<T> success, Runnable failure) {
        busy.add(id);
        var scheduler = plugin.getServer().getScheduler();
        scheduler.runTaskAsynchronously(plugin, () -> {
            T value;
            try (var connection = dataSource.getConnection()) {
                value = query.execute(connection);
            } catch (SQLException | RuntimeException error) {
                plugin.getLogger().log(Level.WARNING, "플레이어 DB 작업 실패: " + id, error);
                if (plugin.isEnabled()) {
                    scheduler.runTask(plugin, () -> {
                        busy.remove(id);
                        failure.run();
                    });
                }
                return;
            }
            if (plugin.isEnabled()) {
                scheduler.runTask(plugin, () -> {
                    busy.remove(id);
                    success.accept(value);
                });
            }
        });
    }
}
