package kr.shkworld.shktown.service.alpha;

import kr.shkworld.shktown.core.alpha.EndReason;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.alpha.PlaySessionStorage;
import kr.shkworld.shktown.persistence.alpha.PlaySessionStorage.Spot;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * 접속 세션 기록 (alpha-data.md ADATA-REQ-001): 접속하면 열고, 나가면 위치·사유와 함께 닫고, 주기적으로 생존 시각을 갱신한다.
 * 이벤트는 메인 스레드에서 받아 값을 모은 뒤 DB 쓰기는 쓰기 스레드에 넘긴다.
 */
final class PlaySessions implements Listener {
    private final JavaPlugin plugin;
    private final AlphaDataWriter writer;
    private final PlaySessionStorage storage;
    private final LongSupplier clock;

    PlaySessions(JavaPlugin plugin, AlphaDataWriter writer, PlaySessionStorage storage, LongSupplier clock) {
        this.plugin = plugin;
        this.writer = writer;
        this.storage = storage;
        this.clock = clock;
    }

    /** 이벤트를 받기 시작하고 이미 접속해 있는 플레이어(/reload 등)의 세션을 연다. 생존 갱신은 호출자가 {@link #heartbeat}를 예약한다. */
    void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getOnlinePlayers().forEach(player -> open(player, false));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        open(event.getPlayer(), !event.getPlayer().hasPlayedBefore());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        close(event.getPlayer(), reasonOf(event.getReason(), plugin.getServer().isStopping()));
    }

    /** 서버가 꺼지는 중이면 사유와 상관없이 shutdown. 연결이 끊긴 경우(시간 초과)는 스스로 나간 것으로 본다. */
    static EndReason reasonOf(PlayerQuitEvent.QuitReason reason, boolean serverStopping) {
        if (serverStopping) {
            return EndReason.SHUTDOWN;
        }
        return switch (reason) {
            case KICKED, ERRONEOUS_STATE -> EndReason.KICK;
            case DISCONNECTED, TIMED_OUT -> EndReason.QUIT;
        };
    }

    /** 접속 중인 모든 플레이어의 마지막 생존 시각을 갱신한다. */
    void heartbeat() {
        List<UUID> online = plugin.getServer().getOnlinePlayers().stream().map(Player::getUniqueId).toList();
        if (online.isEmpty()) {
            return;
        }
        long now = clock.getAsLong();
        writer.write("접속 세션 생존 갱신", connection -> JdbcTransaction.run(connection, c -> {
            storage.heartbeat(c, online, now);
            return null;
        }));
    }

    /** 플러그인이 꺼진다: 접속 중인 플레이어는 위치와 함께, 남은 열린 세션은 모두 shutdown으로 닫는다. */
    void closeAll() {
        plugin.getServer().getOnlinePlayers().forEach(player -> close(player, EndReason.SHUTDOWN));
        long now = clock.getAsLong();
        writer.write("접속 세션 종료", connection -> JdbcTransaction.run(connection, c ->
                storage.closeAll(c, now, EndReason.SHUTDOWN)));
    }

    private void open(Player player, boolean firstJoin) {
        var id = player.getUniqueId();
        long now = clock.getAsLong();
        writer.write("접속 세션 시작", connection -> JdbcTransaction.run(connection, c -> {
            storage.open(c, id, now, firstJoin);
            return null;
        }));
    }

    private void close(Player player, EndReason reason) {
        var id = player.getUniqueId();
        long now = clock.getAsLong();
        var at = player.getLocation();
        var spot = new Spot(at.getWorld().getName(), at.getBlockX(), at.getBlockY(), at.getBlockZ());
        writer.write("접속 세션 종료", connection -> JdbcTransaction.run(connection, c ->
                storage.close(c, id, now, reason, spot)));
    }
}
