package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code %shktown_pro_slots_<key>%} 값 캐시 (LICENSE-REQ-033). PlaceholderAPI 요청은 DB를 읽지 않고 캐시를 돌려주며,
 * 캐시가 오래됐으면 비동기로 다시 읽는다. 장착·해제·확장이 커밋되면 캐시를 비우고 바로 다시 읽는다 (L4 D7):
 * 다시 읽는 동안은 빈 값이며, 바뀌기 전 칸을 보여 주지 않는다.
 */
public final class ProfessionalSlotsFeed implements Listener {
    static final String PREFIX = "pro_slots_";
    private static final long FRESH_MILLIS = 3_000;

    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final ProfessionalLicenseService licenses;
    private final SlotBoardCache cache = new SlotBoardCache(FRESH_MILLIS);
    private final Set<UUID> reading = ConcurrentHashMap.newKeySet();

    public ProfessionalSlotsFeed(JavaPlugin plugin, PlayerTasks tasks, ProfessionalLicenseService licenses) {
        this.plugin = plugin;
        this.tasks = tasks;
        this.licenses = licenses;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        licenses.onSlotsChanged(this::changed);
    }

    /** 장착·해제·확장이 커밋됐다 (어느 스레드든). 옛 값을 버리고 다시 읽는다. */
    void changed(UUID id) {
        cache.invalidate(id);
        refresh(id);
    }

    /** 칸 수·비용 설정을 다시 읽었다: 접속한 모두의 수첩 값을 새로 읽는다. */
    public void refreshAll() {
        plugin.getServer().getOnlinePlayers().forEach(player -> changed(player.getUniqueId()));
    }

    /** params 전체({@code pro_slots_...})를 받는다. 처음 읽기 전이면 빈 값, 모르는 키는 null. */
    public String value(OfflinePlayer player, String params) {
        var key = params.substring(PREFIX.length());
        var id = player.getUniqueId();
        var board = cache.board(id);
        if (cache.stale(id, System.currentTimeMillis())) {
            refresh(id);
        }
        return board == null ? "" : board.value(key);
    }

    private void refresh(UUID id) {
        if (!plugin.getServer().isPrimaryThread()) {
            // PlaceholderAPI를 비동기로 부르는 플러그인(HUD 등)도 있다. 읽기 예약은 메인 스레드에서 한다.
            plugin.getServer().getScheduler().runTask(plugin, () -> refresh(id));
            return;
        }
        if (plugin.getServer().getPlayer(id) == null || !reading.add(id)) {
            return;
        }
        long version = cache.version(id);
        try {
            tasks.runSelfConnecting(id, () -> licenses.slotBoard(id), board -> {
                reading.remove(id);
                if (plugin.getServer().getPlayer(id) == null) {
                    return;
                }
                if (!cache.put(id, version, board, System.currentTimeMillis())) {
                    refresh(id); // 읽는 사이 칸이 바뀌었다: 바뀐 뒤 값을 다시 읽는다
                }
            }, () -> reading.remove(id));
        } catch (RuntimeException e) {
            reading.remove(id);
            throw e;
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        refresh(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cache.remove(event.getPlayer().getUniqueId());
    }
}
