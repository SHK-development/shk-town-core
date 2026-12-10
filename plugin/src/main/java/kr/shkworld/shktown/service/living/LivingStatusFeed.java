package kr.shkworld.shktown.service.living;

import java.time.LocalDate;
import java.util.UUID;
import java.util.logging.Level;
import javax.sql.DataSource;
import kr.shkworld.shktown.core.common.ServiceGate;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** {@link LivingStatus}를 {@link StatusCache}로 감싸 서버에 연결한다: 접속 시 미리 읽고, 나가면 버린다. */
public final class LivingStatusFeed implements Listener {
    static final String PREFIX = "status_";
    private static final long WARN_MILLIS = 60_000;

    private final StatusCache cache;

    private LivingStatusFeed(StatusCache cache) {
        this.cache = cache;
    }

    /** 메인 스레드에서 한 번 부른다. */
    public static LivingStatusFeed start(JavaPlugin plugin, DataSource source, LivingStatus status, ServiceGate gate) {
        var server = plugin.getServer();
        var warned = new java.util.concurrent.atomic.AtomicLong();
        var cache = new StatusCache(id -> {
            try (var connection = source.getConnection()) {
                return status.read(connection, id, LocalDate::now);
            }
        }, task -> {
            // 종료 중에는 새로 읽지 않는다.
            if (!plugin.isEnabled() || !gate.accepting()) {
                throw new java.util.concurrent.RejectedExecutionException("종료 중");
            }
            server.getScheduler().runTaskAsynchronously(plugin, task);
        }, System::currentTimeMillis, error -> {
            long now = System.currentTimeMillis();
            long last = warned.get();
            if (!(error instanceof java.util.concurrent.RejectedExecutionException)
                    && now - last >= WARN_MILLIS && warned.compareAndSet(last, now)) {
                plugin.getLogger().log(Level.WARNING, "메뉴 상태를 읽지 못했습니다.", error);
            }
        });
        var feed = new LivingStatusFeed(cache);
        server.getPluginManager().registerEvents(feed, plugin);
        server.getOnlinePlayers().forEach(player -> cache.join(player.getUniqueId()));
        return feed;
    }

    String text(UUID player, String key) {
        return cache.text(player, key);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        cache.join(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cache.quit(event.getPlayer().getUniqueId());
    }
}
