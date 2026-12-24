package kr.shkworld.shktown.service.living;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * 메뉴에 보여 줄 플레이어별 상태 캐시. 읽기는 즉시 캐시 값을 돌려주고, 오래된 값은 비동기로 다시 읽는다
 * (PlaceholderAPI는 메인 스레드에서 호출되므로 DB를 직접 읽지 않는다). 표시 전용이다: 구매·승급·납품 가능 여부는
 * 명령이 DB에서 다시 판정한다. {@link kr.shkworld.shktown.task.PlayerTasks}를 쓰지 않아 직업 명령을 막지 않는다.
 */
final class StatusCache {
    @FunctionalInterface
    interface Loader {
        Map<String, String> load(UUID player) throws Exception;
    }

    static final long TTL_MILLIS = 2_000;
    /** 아직 읽지 못한 값 */
    static final String LOADING = "...";
    /** 읽었지만 값이 없음 (조회 실패, 꺼진 직업, 잘못된 키) */
    static final String UNKNOWN = "-";

    private record Snapshot(Map<String, String> values, long at) {}

    /** 거래가 끝났다는 알림이 오지 않아도 이 시간이 지나면 다시 읽는다 (알림 누락으로 상태가 굳지 않게). */
    static final long BUSY_MILLIS = 10_000;

    private final Loader loader;
    private final Executor async;
    private final LongSupplier clock;
    private final Consumer<Exception> onError;
    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private final Set<UUID> loading = ConcurrentHashMap.newKeySet();
    /** 읽는 중에 다시 읽으라는 요청이 온 플레이어: 이번 읽기는 바뀌기 전 값일 수 있으므로 끝나자마자 한 번 더 읽는다. */
    private final Set<UUID> again = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Snapshot> snapshots = new ConcurrentHashMap<>();
    /** 상태가 바뀌었다고 알려 온 플레이어: 다음에 읽은 값은 같더라도 화면을 다시 그린다(처리 중 → 결과). */
    private final Set<UUID> announced = ConcurrentHashMap.newKeySet();
    private volatile Consumer<UUID> onChange = player -> { };
    /** 거래 진행 중인 플레이어 → 시작 시각. 이 동안은 새로 읽지 않고 이전 값을 보여 준다(완료 전 성공 표시 금지). */
    private final Map<UUID, Long> busy = new ConcurrentHashMap<>();
    /** 거래가 시작될 때마다 오른다. 그 전에 시작된 읽기 결과(거래 도중 값일 수 있음)는 버린다. */
    private final Map<UUID, Long> epochs = new ConcurrentHashMap<>();

    StatusCache(Loader loader, Executor async, LongSupplier clock, Consumer<Exception> onError) {
        this.loader = loader;
        this.async = async;
        this.clock = clock;
        this.onError = onError;
    }

    /** 새로 읽은 값이 보이던 값과 다르면 부른다 (읽은 스레드). 열린 화면은 누를 때만 다시 그려지므로 필요하다. */
    void onChange(Consumer<UUID> listener) {
        onChange = listener;
    }

    void join(UUID player) {
        online.add(player);
        refresh(player);
    }

    /** 상태가 바뀐 것을 안다(라이센스 지급·구매 등): 다음 표시 전에 바로 다시 읽는다. 읽는 동안은 이전 값을 보여 준다. */
    void invalidate(UUID player) {
        announced.add(player);
        if (loading.contains(player)) {
            again.add(player); // 진행 중인 읽기는 바뀌기 전 값일 수 있다
        }
        refresh(player);
    }

    /** 납품·구매 같은 거래를 시작한다. {@link #end}까지 이전 값을 유지한다. */
    void begin(UUID player) {
        busy.put(player, clock.getAsLong());
        epochs.merge(player, 1L, Long::sum);
    }

    /** 거래가 끝났다(성공·실패·오류 모두). 바로 다시 읽는다. */
    void end(UUID player) {
        busy.remove(player);
        invalidate(player);
    }

    /** 거래 진행 중이면 true (오래된 표시는 {@link #BUSY_MILLIS} 뒤 풀린다). */
    boolean busy(UUID player) {
        var since = busy.get(player);
        if (since == null) {
            return false;
        }
        if (clock.getAsLong() - since < BUSY_MILLIS) {
            return true;
        }
        busy.remove(player, since);
        return false;
    }

    void quit(UUID player) {
        online.remove(player);
        snapshots.remove(player);
        busy.remove(player);
        epochs.remove(player);
        again.remove(player);
        announced.remove(player);
    }

    String text(UUID player, String key) {
        var snapshot = snapshots.get(player);
        if (snapshot == null || clock.getAsLong() - snapshot.at() >= TTL_MILLIS) {
            refresh(player);
        }
        return snapshot == null ? LOADING : snapshot.values().getOrDefault(key, UNKNOWN);
    }

    private void refresh(UUID player) {
        if (!online.contains(player) || busy(player) || !loading.add(player)) {
            return;
        }
        long epoch = epochs.getOrDefault(player, 0L);
        try {
            async.execute(() -> load(player, epoch));
        } catch (RuntimeException error) {
            loading.remove(player);
            onError.accept(error);
        }
    }

    private void load(UUID player, long epoch) {
        try {
            var values = Map.copyOf(loader.load(player));
            // 읽는 사이 거래가 시작됐으면 거래 도중의 값일 수 있으므로 버린다 (거래가 끝나면 다시 읽는다).
            if (epochs.getOrDefault(player, 0L) == epoch && !busy(player)) {
                var previous = snapshots.put(player, new Snapshot(values, clock.getAsLong()));
                // 바뀌기 전에 시작한 읽기면(again) 한 번 더 읽은 뒤에 알린다
                boolean asked = !again.contains(player) && announced.remove(player);
                if (asked || previous == null || !previous.values().equals(values)) {
                    onChange.accept(player);
                }
            }
        } catch (Exception error) {
            // 이전 값을 남기고 시각만 갱신한다 (장애 중에 매 요청마다 다시 읽지 않는다).
            var previous = snapshots.get(player);
            snapshots.put(player, new Snapshot(previous == null ? Map.of() : previous.values(), clock.getAsLong()));
            onError.accept(error);
        } finally {
            // 읽는 동안 나간 플레이어의 값은 남기지 않는다.
            if (!online.contains(player)) {
                snapshots.remove(player);
            }
            loading.remove(player);
        }
        if (again.remove(player)) {
            refresh(player);
        }
    }
}
