package kr.shkworld.shktown.core.pawn;

import kr.shkworld.shktown.core.common.Won;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * 전당포 화면(Glyphwork)이 읽는 PlaceholderAPI 값 ({@code %shktown_pawn_*%}, 접두어 {@link #PREFIX}).
 *
 * <pre>
 * pawn_state                       open이면 거래할 수 있다. 그 밖에는 closed
 * pawn_price_&lt;상품&gt;                판매 단가 (쉼표 서식, 원 제외). 상품은 네임스페이스를 뺀 ID. 매입 품목이 아니면 빈 값
 * pawn_held_&lt;아이템&gt;               가방에 든 개수. 모르는 아이템은 0
 * pawn_cash_count                  교환할 수 있는 현금다발 수
 * pawn_cash_&lt;n&gt;_kind                n번째 다발 종류 (theft_cash_ 뒤 이름: small, medium)
 * pawn_cash_&lt;n&gt;_principal|fee|payout  원금·수수료·받는 돈 (쉼표 서식, 원 제외)
 * pawn_cash_&lt;n&gt;_id                  다발 고유 ID (교환 명령에 쓴다)
 * </pre>
 * 원금·ID가 기록되지 않은 다발, 원금표에 없는 다발, 이미 교환한 ID는 목록에 넣지 않는다(교환되지 않는 다발을 보여 주지 않는다).
 *
 * <p><b>스레드</b>: PlaceholderAPI 값은 어느 스레드에서든 요청될 수 있고 가방은 메인 스레드에서만 읽을 수 있다. 그래서 가방을 읽은
 * 값은 플레이어별 불변 {@link Snapshot}으로 만들어 짧은 시간({@code ttlMillis}) 재사용한다. 메인 스레드 요청은 만료됐으면 바로
 * 다시 읽고, 다른 스레드 요청은 마지막 스냅샷을 돌려주면서 메인 스레드에 갱신을 부탁한다 (아직 없으면 closed).
 */
public final class PawnBoard {
    public static final String PREFIX = "pawn_";
    /** 현금다발 종류 이름을 만들 때 아이템 ID에서 떼는 머리말. */
    private static final String CASH_PREFIX = "theft_cash_";

    /** 화면에 보이는 현금다발 한 줄 (값은 아직 서식 전 숫자). */
    public record Cash(String kind, long principal, long fee, long payout, String id) {}

    /**
     * @param held 네임스페이스를 뺀 아이템 ID → 개수
     */
    public record Snapshot(boolean open, Map<String, Integer> held, List<Cash> cash) {
        public static final Snapshot CLOSED = new Snapshot(false, Map.of(), List.of());

        public Snapshot {
            held = Map.copyOf(held);
            cash = List.copyOf(cash);
        }
    }

    private record Cached(Snapshot snapshot, long at) {}

    private volatile Map<String, Long> prices;
    private final Function<UUID, Snapshot> reader;
    private final BooleanSupplier mainThread;
    private final Consumer<Runnable> runOnMain;
    private final LongSupplier clock;
    private final long ttlMillis;
    private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> refreshing = new ConcurrentHashMap<>();

    /**
     * @param reader     메인 스레드에서 플레이어의 가방을 읽어 스냅샷을 만든다 (접속 중이 아니면 {@link Snapshot#CLOSED})
     * @param mainThread 지금 스레드가 메인 스레드인가
     * @param runOnMain  메인 스레드에서 실행을 부탁한다 (플러그인이 꺼지는 중이면 아무것도 하지 않아도 된다)
     */
    public PawnBoard(PawnRules rules, Function<UUID, Snapshot> reader, BooleanSupplier mainThread,
                     Consumer<Runnable> runOnMain, LongSupplier clock, long ttlMillis) {
        rules(rules);
        this.reader = reader;
        this.mainThread = mainThread;
        this.runOnMain = runOnMain;
        this.clock = clock;
        this.ttlMillis = ttlMillis;
    }

    /** 화면에 보여 줄 판매 가격을 바꾼다. */
    public void rules(PawnRules rules) {
        var next = new LinkedHashMap<String, Long>();
        rules.prices().forEach((item, price) -> next.put(PawnCommandLine.shortId(item), price));
        prices = next;
    }

    /** 플레이어가 나갔다. */
    public void forget(UUID player) {
        cache.remove(player);
    }

    /** 현금다발 종류 이름: {@code shktown:theft_cash_small} → {@code small}. */
    public static String kindName(String itemId) {
        var id = PawnCommandLine.shortId(itemId);
        return id.startsWith(CASH_PREFIX) ? id.substring(CASH_PREFIX.length()) : id;
    }

    /** @param params {@code pawn_}로 시작하는 전체 값 이름. 이 기능의 값이 아니거나 모르는 값이면 빈 문자열 */
    public String value(UUID player, String params) {
        if (!params.startsWith(PREFIX)) {
            return "";
        }
        var key = params.substring(PREFIX.length());
        if (key.startsWith("price_")) {
            var price = prices.get(key.substring("price_".length()));
            return price == null ? "" : Won.format(price);
        }
        var snapshot = snapshot(player);
        if (key.equals("state")) {
            return snapshot.open() ? "open" : "closed";
        }
        if (key.startsWith("held_")) {
            return String.valueOf(snapshot.held().getOrDefault(key.substring("held_".length()), 0));
        }
        if (key.equals("cash_count")) {
            return String.valueOf(snapshot.cash().size());
        }
        if (key.startsWith("cash_")) {
            return cashField(snapshot.cash(), key.substring("cash_".length()));
        }
        return "";
    }

    private static String cashField(List<Cash> cash, String key) {
        int split = key.indexOf('_');
        if (split <= 0) {
            return "";
        }
        int index;
        try {
            index = Integer.parseInt(key.substring(0, split));
        } catch (NumberFormatException e) {
            return "";
        }
        if (index < 1 || index > cash.size()) {
            return "";
        }
        var row = cash.get(index - 1);
        return switch (key.substring(split + 1)) {
            case "kind" -> row.kind();
            case "principal" -> Won.format(row.principal());
            case "fee" -> Won.format(row.fee());
            case "payout" -> Won.format(row.payout());
            case "id" -> row.id();
            default -> "";
        };
    }

    /** 이 값들을 보여 줄 때 쓰는 스냅샷 (메인 스레드면 필요할 때 읽고, 아니면 마지막 값). */
    Snapshot snapshot(UUID player) {
        var now = clock.getAsLong();
        var cached = cache.get(player);
        if (cached != null && now - cached.at() < ttlMillis) {
            return cached.snapshot();
        }
        if (mainThread.getAsBoolean()) {
            return refresh(player, now);
        }
        if (refreshing.putIfAbsent(player, Boolean.TRUE) == null) {
            try {
                runOnMain.accept(() -> {
                    try {
                        refresh(player, clock.getAsLong());
                    } finally {
                        refreshing.remove(player);
                    }
                });
            } catch (RuntimeException e) {
                refreshing.remove(player);
            }
        }
        return cached == null ? Snapshot.CLOSED : cached.snapshot();
    }

    private Snapshot refresh(UUID player, long now) {
        try {
            var fresh = reader.apply(player);
            cache.put(player, new Cached(fresh, now));
            return fresh;
        } catch (RuntimeException e) {
            // 읽지 못하면 마지막 값을 쓴다. 화면 값 때문에 거래나 틱을 막지 않는다.
            var old = cache.get(player);
            return old == null ? Snapshot.CLOSED : old.snapshot();
        }
    }

    /** 스냅샷을 만드는 쪽이 쓰는 도우미: 가진 다발 목록을 화면 행으로 바꾼다. */
    public static Cash row(PawnRules.CashKind rule, String kindItem, String id, long principal) {
        return new Cash(kindName(kindItem), principal, rule.fee(principal), rule.payout(principal), id);
    }
}
