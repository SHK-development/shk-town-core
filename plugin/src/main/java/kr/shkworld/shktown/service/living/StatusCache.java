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

    private final Loader loader;
    private final Executor async;
    private final LongSupplier clock;
    private final Consumer<Exception> onError;
    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private final Set<UUID> loading = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Snapshot> snapshots = new ConcurrentHashMap<>();

    StatusCache(Loader loader, Executor async, LongSupplier clock, Consumer<Exception> onError) {
        this.loader = loader;
        this.async = async;
        this.clock = clock;
        this.onError = onError;
    }

    void join(UUID player) {
        online.add(player);
        refresh(player);
    }

    /** 상태가 바뀐 것을 안다(라이센스 지급·구매 등): 다음 표시 전에 바로 다시 읽는다. 읽는 동안은 이전 값을 보여 준다. */
    void invalidate(UUID player) {
        refresh(player);
    }

    void quit(UUID player) {
        online.remove(player);
        snapshots.remove(player);
    }

    String text(UUID player, String key) {
        var snapshot = snapshots.get(player);
        if (snapshot == null || clock.getAsLong() - snapshot.at() >= TTL_MILLIS) {
            refresh(player);
        }
        return snapshot == null ? LOADING : snapshot.values().getOrDefault(key, UNKNOWN);
    }

    private void refresh(UUID player) {
        if (!online.contains(player) || !loading.add(player)) {
            return;
        }
        try {
            async.execute(() -> load(player));
        } catch (RuntimeException error) {
            loading.remove(player);
            onError.accept(error);
        }
    }

    private void load(UUID player) {
        try {
            snapshots.put(player, new Snapshot(Map.copyOf(loader.load(player)), clock.getAsLong()));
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
    }
}
