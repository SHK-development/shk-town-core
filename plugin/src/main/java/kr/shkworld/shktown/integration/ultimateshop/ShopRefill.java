package kr.shkworld.shktown.integration.ultimateshop;

import cn.superiormc.ultimateshop.managers.CacheManager;
import kr.shkworld.shktown.config.time.TimeSettings;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 재고 제한 상품({@code shk-refill: true}, {@code buy-limits.global})을 마인크래프트 하루(현실 20분)마다 가득 채운다.
 * UltimateShop의 TIMER 초기화는 "마지막 구매 + 시간"이라 구매가 이어지면 충전이 밀리므로 서버 전체 구매 횟수를 직접 0으로
 * 돌린다. 한 번도 읽히지 않은 상품은 구매 기록이 없어 이미 가득 차 있다. 충전 주기는 서버 기동 시점부터 센다.
 *
 * <p>주기는 {@code store.refill-minutes}에 time.yml {@code scale.store-refill}을 곱한다. 한 번 충전할 때마다 다음 충전을 새로
 * 예약하므로, /shktime reload로 바꾼 배율은 이미 예약된 충전이 끝난 다음 주기부터 적용된다.
 */
public final class ShopRefill {
    /** 기본 충전 주기(분). 설정 {@code store.refill-minutes}가 없을 때. */
    public static final int DEFAULT_MINUTES = 20;
    /** 설정 허용 범위(분): 너무 짧으면 재고 상한이 사실상 사라지고, 하루를 넘으면 충전이 없는 것과 같다. */
    public static final int MIN_MINUTES = 1;
    public static final int MAX_MINUTES = 1440;
    private static final int TICKS_PER_MINUTE = 20 * 60;

    private ShopRefill() {}

    /** 범위를 벗어난 값은 기본값으로 바꾸고 경고한다 (편의점 재고만의 문제로 플러그인 전체를 끄지 않는다). */
    static int minutes(JavaPlugin plugin) {
        return minutes(plugin.getConfig().getInt("store.refill-minutes", DEFAULT_MINUTES), plugin.getLogger()::warning);
    }

    /**
     * 메뉴 문구용 충전 주기(분): 범위를 벗어나면 실제 동작과 같은 기본값이고 배율도 곱한다 (경고는 {@link #schedule}이 한 번 남긴다).
     * 1분에 못 미치면 1분, 나누어떨어지지 않으면 올림으로 보인다.
     */
    public static int displayedMinutes(JavaPlugin plugin) {
        int minutes = minutes(plugin.getConfig().getInt("store.refill-minutes", DEFAULT_MINUTES), warning -> { });
        return displayedMinutes(TimeSettings.ticks("store-refill", TICKS_PER_MINUTE * minutes));
    }

    static int displayedMinutes(int periodTicks) {
        return Math.max(1, (periodTicks + TICKS_PER_MINUTE - 1) / TICKS_PER_MINUTE);
    }

    static int minutes(int minutes, java.util.function.Consumer<String> warn) {
        if (minutes < MIN_MINUTES || minutes > MAX_MINUTES) {
            warn.accept("store.refill-minutes는 " + MIN_MINUTES + "~" + MAX_MINUTES + "분이어야 합니다: "
                    + minutes + " → 기본 " + DEFAULT_MINUTES + "분으로 동작합니다.");
            return DEFAULT_MINUTES;
        }
        return minutes;
    }

    public static void schedule(JavaPlugin plugin) {
        // 경고는 기동할 때 한 번만 남긴다. 이후 주기는 조용히 같은 값으로 다시 읽는다.
        scheduleNext(plugin, TimeSettings.ticks("store-refill", TICKS_PER_MINUTE * minutes(plugin)));
    }

    private static void scheduleNext(JavaPlugin plugin, long delayTicks) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            refill();
            int minutes = minutes(plugin.getConfig().getInt("store.refill-minutes", DEFAULT_MINUTES), warning -> { });
            scheduleNext(plugin, TimeSettings.ticks("store-refill", TICKS_PER_MINUTE * minutes));
        }, delayTicks);
    }

    private static void refill() {
        CacheManager.cacheManager.serverCache.getUseTimesCache().forEach((item, cache) -> {
            if (item.getItemConfig().getBoolean("shk-refill") && cache.getBuyUseTimes() > 0) {
                cache.setBuyUseTimes(0, true, true);
            }
        });
    }
}
