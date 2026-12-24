package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.persistence.living.DexContent;
import kr.shkworld.shktown.persistence.living.LifeRecords;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 폰 도감 앱 값 {@code %shktown_dex_<콘텐츠>_<값>%} (core/life-dex.md 5). 값은 읽기 전용이다.
 *
 * <ul>
 *   <li>{@code tries}: 시도 횟수, {@code success}: 성공 수, {@code kinds}: 얻어 본 아이템 종류 수</li>
 *   <li>{@code total}: 도감에 있는 전체 종류 수(설정 {@code dex.totals.<콘텐츠>}, 정해지지 않았으면 빈 값)</li>
 *   <li>{@code top_<1~5>_name}·{@code top_<1~5>_count}: 많이 얻은 순 아이템 이름과 획득 수 (없으면 빈 값)</li>
 * </ul>
 *
 * <p>PlaceholderAPI는 메인 스레드에서 부르므로 DB는 직접 읽지 않는다: 5초 캐시 값을 바로 돌려주고 오래됐으면 비동기로 다시 읽는다.
 * 처음 읽기 전에는 빈 값이다. 형식이 틀린 값 이름은 null(PlaceholderAPI가 원문을 그대로 둔다)을 돌려준다.
 */
public final class DexPlaceholders implements Listener {
    static final String PREFIX = "dex_";
    static final long FRESH_MILLIS = 5_000;
    /** 많이 얻은 순으로 보여 주는 칸 수 (폰 도감 앱 화면 계약) */
    static final int TOP = 5;

    private record Key(UUID player, DexContent content) {}

    /** stats가 null이면 읽기에 실패해 아직 값이 없다 (읽은 시각만 기억해 장애 중에 다시 읽는 횟수를 줄인다). */
    private record Snapshot(LifeRecords.Stats stats, long readAt) {}

    private final DataSource source;
    private final LifeRecords records;
    private volatile Map<DexContent, Integer> totals;
    private final Function<String, String> displayName;
    private final BooleanSupplier primaryThread;
    private final Consumer<Runnable> background;
    private final LongSupplier clock;
    private final Logger logger;
    private final Map<Key, Snapshot> snapshots = new ConcurrentHashMap<>();
    private final Set<Key> reading = ConcurrentHashMap.newKeySet();
    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private final Map<String, String> names = new ConcurrentHashMap<>();
    private final AtomicLong lastWarn = new AtomicLong();

    /** 다시 읽은 전체 종류 수로 바꾼다. */
    public void totals(Map<DexContent, Integer> totals) {
        this.totals = Map.copyOf(totals);
    }

    public DexPlaceholders(DataSource source, LifeRecords records, Map<DexContent, Integer> totals,
                           Function<String, String> displayName, BooleanSupplier primaryThread,
                           Consumer<Runnable> background, LongSupplier clock, Logger logger) {
        this.source = source;
        this.records = records;
        this.totals = Map.copyOf(totals);
        this.displayName = displayName;
        this.primaryThread = primaryThread;
        this.background = background;
        this.clock = clock;
        this.logger = logger;
    }

    /** 서버에 연결한다: 접속 중인 플레이어를 등록하고 접속·퇴장을 따라간다. */
    public static DexPlaceholders enable(JavaPlugin plugin, DataSource source, LifeRecords records,
                                         Map<DexContent, Integer> totals, Function<String, String> displayName) {
        var server = plugin.getServer();
        var placeholders = new DexPlaceholders(source, records, totals, displayName, server::isPrimaryThread,
                task -> PlayerTasks.background(plugin, task), System::currentTimeMillis, plugin.getLogger());
        server.getOnlinePlayers().forEach(player -> placeholders.join(player.getUniqueId()));
        server.getPluginManager().registerEvents(placeholders, plugin);
        return placeholders;
    }

    /** params 전체 ({@code dex_fishing_tries} 등). 이 기능의 값이 아니거나 형식이 틀리면 null. */
    public String placeholder(OfflinePlayer player, String params) {
        return value(player.getUniqueId(), params);
    }

    String value(UUID player, String params) {
        if (!params.startsWith(PREFIX)) {
            return null;
        }
        var rest = params.substring(PREFIX.length());
        int cut = rest.indexOf('_');
        var content = cut < 0 ? java.util.Optional.<DexContent>empty() : DexContent.byKey(rest.substring(0, cut));
        if (content.isEmpty() || !validValue(rest.substring(cut + 1))) {
            return null;
        }
        var value = rest.substring(cut + 1);
        if (value.equals("total")) {
            int total = totals.getOrDefault(content.get(), 0);
            return total > 0 ? String.valueOf(total) : "";
        }
        var stats = lookup(player, content.get());
        return stats == null ? "" : format(stats, value, this::name);
    }

    static boolean validValue(String value) {
        if (value.equals("tries") || value.equals("success") || value.equals("kinds") || value.equals("total")) {
            return true;
        }
        if (!value.startsWith("top_")) {
            return false;
        }
        var parts = value.substring("top_".length()).split("_", -1);
        if (parts.length != 2 || !(parts[1].equals("name") || parts[1].equals("count"))) {
            return false;
        }
        return parts[0].length() == 1 && parts[0].charAt(0) >= '1' && parts[0].charAt(0) < '1' + TOP;
    }

    /** {@link #validValue}를 통과한 {@code tries|success|kinds|top_n_*}를 글자로. 아이템이 없는 순위 칸은 빈 값. */
    static String format(LifeRecords.Stats stats, String value, Function<String, String> name) {
        switch (value) {
            case "tries":
                return kr.shkworld.shktown.core.common.Won.format(stats.attempts());
            case "success":
                return kr.shkworld.shktown.core.common.Won.format(stats.successes());
            case "kinds":
                return String.valueOf(stats.catches().size());
            default:
                break;
        }
        var parts = value.substring("top_".length()).split("_");
        int rank = parts[0].charAt(0) - '0';
        var ranked = new ArrayList<>(stats.catches().entrySet());
        ranked.sort(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()));
        if (rank > ranked.size()) {
            return "";
        }
        var entry = ranked.get(rank - 1);
        return parts[1].equals("name") ? name.apply(entry.getKey()) : kr.shkworld.shktown.core.common.Won.format(entry.getValue());
    }

    /** 아이템 표시 이름. 이름을 읽는 일은 메인 스레드에서만 하고, 정확히 읽은 이름만 기억한다 (아이템이 아직 없으면 ID가 나온다). */
    private String name(String itemId) {
        var known = names.get(itemId);
        if (known != null) {
            return known;
        }
        if (!primaryThread.getAsBoolean()) {
            return "";
        }
        var resolved = displayName.apply(itemId);
        if (!resolved.equals(itemId)) {
            names.put(itemId, resolved);
        }
        return resolved;
    }

    private LifeRecords.Stats lookup(UUID player, DexContent content) {
        var key = new Key(player, content);
        var snapshot = snapshots.get(key);
        if (snapshot == null || clock.getAsLong() - snapshot.readAt() > FRESH_MILLIS) {
            refresh(key);
        }
        return snapshot == null ? null : snapshot.stats();
    }

    private void refresh(Key key) {
        if (!online.contains(key.player()) || !reading.add(key)) {
            return;
        }
        try {
            background.accept(() -> read(key));
        } catch (RuntimeException error) {
            reading.remove(key); // 종료 중 등: 다음 요청에 다시 시도한다
        }
    }

    private void read(Key key) {
        try (var connection = source.getConnection()) {
            var stats = records.stats(connection, key.player(), key.content());
            if (online.contains(key.player())) {
                snapshots.put(key, new Snapshot(stats, clock.getAsLong()));
            }
        } catch (Exception error) {
            // 이전 값을 두고 읽은 시각만 늦춘다: 장애 중에 요청마다 다시 읽지 않는다. 경고는 1분에 한 번.
            var previous = snapshots.get(key);
            if (online.contains(key.player())) {
                snapshots.put(key, new Snapshot(previous == null ? null : previous.stats(), clock.getAsLong()));
            }
            long now = clock.getAsLong();
            long last = lastWarn.get();
            if (now - last >= 60_000 && lastWarn.compareAndSet(last, now)) {
                logger.log(Level.WARNING, "도감 값을 읽지 못했습니다: " + key, error);
            }
        } finally {
            reading.remove(key);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        join(event.getPlayer().getUniqueId());
        preload(event.getPlayer().getUniqueId());
    }

    void join(UUID player) {
        online.add(player);
    }

    /**
     * 접속하면 모든 도감 기록을 미리 읽는다. 첫 화면을 열 때 값이 비면 폰 도감이 "아직 잡은 게 없습니다" 대신
     * 숫자 없는 줄을 보여 주기 때문이다 (POL-114 ⑤ 도감 개방, UI/UX 2026-12-21).
     */
    void preload(UUID player) {
        for (var content : DexContent.values()) {
            refresh(new Key(player, content));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        leave(event.getPlayer().getUniqueId());
    }

    void leave(UUID player) {
        online.remove(player);
        snapshots.keySet().removeIf(key -> key.player().equals(player));
    }
}
