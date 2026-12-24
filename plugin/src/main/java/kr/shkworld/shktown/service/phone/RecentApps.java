package kr.shkworld.shktown.service.phone;

import kr.shkworld.shktown.persistence.PlayerSettingsStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;

/**
 * 폰 최근 앱 (UI/UX 2026-12-22): 폰 메뉴가 앱을 열 때 {@code /폰 최근 <앱 이름>}을 조용히 보내면 앞에 기록한다.
 * 플레이어별 최대 {@value #MAX}개, 이미 있으면 맨 앞으로 옮긴다(중복 없음). player_settings 키 {@value #KEY}에 쉼표로 저장해
 * 다시 접속해도 남는다. PAPI {@code phone_recent_1~4}는 앱 이름(1이 가장 최근, 없으면 빈 값). 공무직에서 나간 사람처럼 지금 볼 수
 * 없는 앱은 빼고 앞으로 당긴다(기록은 남아 다시 임명되면 보인다).
 */
public final class RecentApps implements Listener {
    public static final String KEY = "phone.recent";
    public static final String PREFIX = "phone_recent_";
    public static final int MAX = 4;
    /** 폰 메뉴의 앱 이름. 이 밖의 이름은 무시한다(아무 문자열이나 저장되지 않게). */
    public static final Set<String> APPS = Set.of("수첩", "은행", "연락처", "119", "크레딧", "알바", "프리미엄", "시청", "공지",
            "내비", "택시", "설정", "도감", "선물함", "순위", "공무직", "장비");

    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final PlayerSettingsStorage storage;
    private final Clock clock;
    private final BiPredicate<UUID, String> visible;
    private final Map<UUID, List<String>> cache = new ConcurrentHashMap<>();

    /** @param visible 이 플레이어의 폰에 지금 보이는 앱인가 */
    public RecentApps(JavaPlugin plugin, PlayerTasks tasks, PlayerSettingsStorage storage, Clock clock,
                      BiPredicate<UUID, String> visible) {
        this.plugin = plugin;
        this.tasks = tasks;
        this.storage = storage;
        this.clock = clock;
        this.visible = visible;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getOnlinePlayers().forEach(this::load);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cache.remove(event.getPlayer().getUniqueId());
    }

    private void load(Player player) {
        var id = player.getUniqueId();
        tasks.run(id, connection -> storage.find(connection, id, KEY),
                // 불러오기 전에 연 앱이 있으면 그것이 앞에 온다.
                value -> value.ifPresent(v -> cache.merge(id, parse(v), RecentApps::recordedFirst)),
                () -> plugin.getLogger().warning("최근 앱을 불러오지 못했습니다: " + player.getName()));
    }

    /** 메인 스레드. 화면은 바로 바뀌고(캐시), 저장은 비동기다. 저장에 실패해도 이번 접속 동안은 남는다. */
    public void record(Player player, String app) {
        if (!APPS.contains(app)) {
            return;
        }
        var id = player.getUniqueId();
        var current = cache.getOrDefault(id, List.of());
        var next = push(current, app);
        if (next.equals(current)) {
            return;
        }
        cache.put(id, next);
        var value = String.join(",", next);
        long now = clock.millis();
        tasks.run(id, connection -> {
            storage.save(connection, id, KEY, value, now);
            return null;
        }, saved -> { }, () -> plugin.getLogger().warning("최근 앱을 저장하지 못했습니다: " + player.getName()));
    }

    /** {@code phone_recent_<n>} (1~4). 다른 키는 null. */
    public String placeholder(OfflinePlayer player, String params) {
        if (!params.startsWith(PREFIX)) {
            return null;
        }
        int n;
        try {
            n = Integer.parseInt(params.substring(PREFIX.length()));
        } catch (NumberFormatException e) {
            return null;
        }
        var id = player.getUniqueId();
        var apps = cache.getOrDefault(id, List.of()).stream().filter(app -> visible.test(id, app)).toList();
        return n >= 1 && n <= apps.size() ? apps.get(n - 1) : "";
    }

    /** {@code app}을 맨 앞에 두고 같은 이름은 빼며 {@value #MAX}개까지 남긴다. */
    static List<String> push(List<String> current, String app) {
        var next = new ArrayList<String>(MAX);
        next.add(app);
        for (var existing : current) {
            if (next.size() == MAX) {
                break;
            }
            if (!existing.equals(app)) {
                next.add(existing);
            }
        }
        return List.copyOf(next);
    }

    static List<String> recordedFirst(List<String> recorded, List<String> stored) {
        var merged = stored;
        for (int i = recorded.size() - 1; i >= 0; i--) {
            merged = push(merged, recorded.get(i));
        }
        return merged;
    }

    /** 저장값을 읽는다. 지금 목록에 없는 이름(앱 이름이 바뀐 경우)과 중복은 버린다. */
    static List<String> parse(String stored) {
        var apps = new ArrayList<String>(MAX);
        for (var app : Arrays.stream(Objects.requireNonNullElse(stored, "").split(",")).map(String::trim).toList()) {
            if (APPS.contains(app) && !apps.contains(app) && apps.size() < MAX) {
                apps.add(app);
            }
        }
        return List.copyOf(apps);
    }
}
