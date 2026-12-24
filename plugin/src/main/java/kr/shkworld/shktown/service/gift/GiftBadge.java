package kr.shkworld.shktown.service.gift;

import kr.shkworld.shktown.persistence.gift.GiftStorage;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 폰 배지: 받을 수 있는 선물 수 {@code %shktown_badge_gifts%} (PM 지시 2026-12-17). 5초 캐시 후 비동기로 다시 센다.
 * 처음 읽기 전이면 빈 값. 수가 바뀌면 열려 있는 화면을 다시 그리게 알린다.
 */
public final class GiftBadge implements Listener {
    private static final long FRESH_MILLIS = 5_000;

    private record Count(int count, long readAt) {}

    private final JavaPlugin plugin;
    private final GiftStorage storage;
    /** 보관 중인 장비도 함께 센다. 장비 기능이 꺼져 있으면 null. */
    private final EquipmentService equipment;
    private final PlayerTasks tasks;
    private final Map<UUID, Count> counts = new ConcurrentHashMap<>();
    private final Consumer<Player> changed;
    private final Set<UUID> reading = ConcurrentHashMap.newKeySet();
    /** 읽는 사이에 수가 바뀐 플레이어. 읽기가 끝나면 한 번 더 읽는다. */
    private final Set<UUID> again = ConcurrentHashMap.newKeySet();

    public GiftBadge(JavaPlugin plugin, GiftStorage storage, EquipmentService equipment, PlayerTasks tasks,
                     Consumer<Player> changed) {
        this.changed = changed;
        this.equipment = equipment;
        this.plugin = plugin;
        this.storage = storage;
        this.tasks = tasks;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** params 전체 ({@code badge_gifts}). */
    public String placeholder(OfflinePlayer player, String params) {
        if (!params.equals("badge_gifts")) {
            return null;
        }
        var id = player.getUniqueId();
        var cached = counts.get(id);
        if (cached == null || System.currentTimeMillis() - cached.readAt() > FRESH_MILLIS) {
            refresh(player);
        }
        return cached == null ? "" : String.valueOf(cached.count());
    }

    /** 선물을 받았거나 새로 왔다. 다음에 화면이 읽을 때까지 기다리지 않고 바로 다시 센다. 메인 스레드에서 부른다. */
    public void recount(Player player) {
        if (reading.contains(player.getUniqueId())) {
            again.add(player.getUniqueId()); // 지금 읽는 값은 이 변화보다 먼저 읽었을 수 있다
        } else {
            refresh(player);
        }
    }

    private void refresh(OfflinePlayer player) {
        if (!plugin.getServer().isPrimaryThread()) {
            // PlaceholderAPI를 비동기로 부르는 플러그인(HUD 등)도 있다. 읽기 예약은 메인 스레드에서 한다.
            plugin.getServer().getScheduler().runTask(plugin, () -> refresh(player));
            return;
        }
        var id = player.getUniqueId();
        if (plugin.getServer().getPlayer(id) == null || !reading.add(id)) {
            return;
        }
        long firstSeen = player.getFirstPlayed();
        try {
            tasks.run(id, c -> storage.claimable(c, id, System.currentTimeMillis(), firstSeen).size(), count -> {
                reading.remove(id);
                var online = plugin.getServer().getPlayer(id);
                if (online != null) {
                    int now = count + (equipment == null ? 0 : equipment.mailCount(online));
                    var before = counts.put(id, new Count(now, System.currentTimeMillis()));
                    if (before == null || before.count() != now) {
                        changed.accept(online);
                    }
                    if (again.remove(id)) {
                        refresh(online);
                    }
                }
            }, () -> reading.remove(id));
        } catch (RuntimeException e) {
            reading.remove(id);
            throw e;
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        counts.remove(event.getPlayer().getUniqueId());
        again.remove(event.getPlayer().getUniqueId());
    }
}
