package kr.shkworld.shktown.gathering;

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

final class GatheringTasks {
    @FunctionalInterface
    interface Query<T> {
        T execute(Connection connection) throws SQLException;
    }

    private final JavaPlugin plugin;
    private final DataSource dataSource;
    private final Set<UUID> busy = new HashSet<>();

    GatheringTasks(JavaPlugin plugin, DataSource dataSource) {
        this.plugin = plugin;
        this.dataSource = dataSource;
    }

    boolean busy(UUID id) {
        return busy.contains(id);
    }

    <T> void run(Player player, Query<T> query, Consumer<T> success, Runnable failure) {
        UUID id = player.getUniqueId();
        busy.add(id);
        var scheduler = plugin.getServer().getScheduler();
        scheduler.runTaskAsynchronously(plugin, () -> {
            T value;
            try (var connection = dataSource.getConnection()) {
                value = query.execute(connection);
            } catch (SQLException | RuntimeException error) {
                plugin.getLogger().log(Level.WARNING, "생활 직업 DB 작업 실패: " + id, error);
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
