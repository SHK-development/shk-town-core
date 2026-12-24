package kr.shkworld.shktown.service.facility;

import kr.shkworld.shktown.core.storage.StoragePrices;
import kr.shkworld.shktown.core.storage.StorageSite;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * 편의시설 메뉴에 보여 줄 읽기 전용 값 ({@code %shkfacility_<키>%}). 표시 전용이다: 구매·확장·근무 가능 여부는 명령이
 * 다시 판정한다. 메뉴는 placeholder를 비동기로 부르므로 그 스레드에서 바로 DB를 읽고, 메인 스레드에서 부르면 DB를 읽지
 * 않고 직전 값({@code ...})을 돌려준 뒤 비동기로 갱신한다.
 */
public final class FacilityStatus {
    static final long TTL_MILLIS = 2_000;
    static final String LOADING = "...";
    static final String UNKNOWN = "-";

    /** DB에서 읽는 값. */
    public record Wallet(long credit, Map<StorageSite, Integer> rows) {
        public Wallet {
            rows = Map.copyOf(rows);
        }
    }

    @FunctionalInterface
    public interface Loader {
        Wallet load(UUID player) throws Exception;
    }

    /** 잠수 알바의 메모리 상태. 어느 스레드에서 불러도 된다. */
    public interface Jobs {
        boolean working(UUID player);

        long earned(UUID player);

        long perPeriod();

        boolean hasSeat(String seat);

        boolean occupied(String seat);
    }

    private record Snapshot(Wallet wallet, long at) {}

    private final Loader loader;
    private final BooleanSupplier onMain;
    private final Executor async;
    private final LongSupplier clock;
    private final Consumer<Exception> onError;
    private final Map<UUID, Snapshot> snapshots = new ConcurrentHashMap<>();
    private final Set<UUID> loading = ConcurrentHashMap.newKeySet();
    private volatile StoragePrices prices;
    private final Jobs jobs;

    /**
     * @param prices 개인 창고를 쓰지 않으면 null
     * @param jobs 잠수 알바를 쓰지 않으면 null
     */
    public FacilityStatus(Loader loader, StoragePrices prices, Jobs jobs, BooleanSupplier onMain, Executor async,
                          LongSupplier clock, Consumer<Exception> onError) {
        this.loader = loader;
        this.prices = prices;
        this.jobs = jobs;
        this.onMain = onMain;
        this.async = async;
        this.clock = clock;
        this.onError = onError;
    }

    /** 다시 읽은 창고 가격으로 바꾼다. */
    public void reload(StoragePrices prices) {
        this.prices = prices;
    }

    public String value(UUID player, String key) {
        var prices = this.prices;
        if (key.startsWith("job_")) {
            return job(player, key.substring("job_".length()));
        }
        if (key.equals("credit")) {
            var wallet = wallet(player);
            return wallet == null ? LOADING : wallet.wallet() == null ? UNKNOWN
                    : kr.shkworld.shktown.core.common.Won.format(wallet.wallet().credit());
        }
        // storage_<장소>_rows | storage_<장소>_next
        var parts = key.split("_");
        if (prices == null || parts.length != 3 || !parts[0].equals("storage")) {
            return UNKNOWN;
        }
        var site = StorageSite.parse(parts[1]).orElse(null);
        if (site == null || !parts[2].equals("rows") && !parts[2].equals("next")) {
            return UNKNOWN;
        }
        var snapshot = wallet(player);
        if (snapshot == null) {
            return LOADING;
        }
        if (snapshot.wallet() == null) {
            return UNKNOWN;
        }
        int rows = snapshot.wallet().rows().getOrDefault(site, 0);
        if (parts[2].equals("rows")) {
            return Integer.toString(rows);
        }
        if (rows == 0) {
            return kr.shkworld.shktown.core.common.Won.format(prices.firstRow().longValue()) + "원";
        }
        return rows >= StoragePrices.MAX_ROWS ? "최대" : kr.shkworld.shktown.core.common.Won.format(prices.creditsForNext(rows)) + " CD";
    }

    public void forget(UUID player) {
        snapshots.remove(player);
    }

    private String job(UUID player, String key) {
        if (jobs == null) {
            return UNKNOWN;
        }
        if (key.equals("working")) {
            return jobs.working(player) ? "yes" : "no";
        }
        if (key.equals("earned")) {
            return kr.shkworld.shktown.core.common.Won.format(jobs.earned(player));
        }
        if (key.equals("pay")) {
            return kr.shkworld.shktown.core.common.Won.format(jobs.perPeriod());
        }
        if (key.startsWith("seat_")) {
            var seat = key.substring("seat_".length());
            return !jobs.hasSeat(seat) ? UNKNOWN : jobs.occupied(seat) ? "근무 중" : "빈자리";
        }
        return UNKNOWN;
    }

    /** @return 아직 한 번도 읽지 못했으면 null, 읽기에 실패했으면 {@code wallet}이 null */
    private Snapshot wallet(UUID player) {
        var snapshot = snapshots.get(player);
        if (snapshot != null && clock.getAsLong() - snapshot.at() < TTL_MILLIS) {
            return snapshot;
        }
        if (!onMain.getAsBoolean()) {
            return load(player);
        }
        if (loading.add(player)) {
            try {
                async.execute(() -> {
                    try {
                        load(player);
                    } finally {
                        loading.remove(player);
                    }
                });
            } catch (RuntimeException error) {
                loading.remove(player);
                onError.accept(error);
            }
        }
        return snapshot;
    }

    private Snapshot load(UUID player) {
        Wallet wallet;
        try {
            wallet = loader.load(player);
        } catch (Exception error) {
            // 이전 값을 남기고 시각만 갱신한다 (장애 중에 매 요청마다 다시 읽지 않는다).
            onError.accept(error);
            var previous = snapshots.get(player);
            wallet = previous == null ? null : previous.wallet();
        }
        var snapshot = new Snapshot(wallet, clock.getAsLong());
        snapshots.put(player, snapshot);
        return snapshot;
    }
}
