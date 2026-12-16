package kr.shkworld.shktown.integration.ultimateshop;

import cn.superiormc.ultimateshop.managers.CacheManager;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 재고 제한 상품({@code shk-refill: true}, {@code buy-limits.global})을 마인크래프트 하루(현실 20분)마다 가득 채운다.
 * UltimateShop의 TIMER 초기화는 "마지막 구매 + 시간"이라 구매가 이어지면 충전이 밀리므로 서버 전체 구매 횟수를 직접 0으로
 * 돌린다. 한 번도 읽히지 않은 상품은 구매 기록이 없어 이미 가득 차 있다. 충전 주기는 서버 기동 시점부터 센다.
 */
public final class ShopRefill {
    /** 기본 충전 주기(분). 설정 {@code store.refill-minutes}가 없을 때. */
    public static final int DEFAULT_MINUTES = 20;
    /** 설정 허용 범위(분): 너무 짧으면 재고 상한이 사실상 사라지고, 하루를 넘으면 충전이 없는 것과 같다. */
    public static final int MIN_MINUTES = 1;
    public static final int MAX_MINUTES = 1440;

    private ShopRefill() {}

    /** 범위를 벗어난 값은 기본값으로 바꾸고 경고한다 (편의점 재고만의 문제로 플러그인 전체를 끄지 않는다). */
    static int minutes(JavaPlugin plugin) {
        return minutes(plugin.getConfig().getInt("store.refill-minutes", DEFAULT_MINUTES), plugin.getLogger()::warning);
    }

    /** 메뉴 문구용 충전 주기(분): 범위를 벗어나면 실제 동작과 같은 기본값 (경고는 {@link #schedule}이 한 번 남긴다). */
    public static int configuredMinutes(JavaPlugin plugin) {
        return minutes(plugin.getConfig().getInt("store.refill-minutes", DEFAULT_MINUTES), warning -> { });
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
        long period = 20L * 60 * minutes(plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, ShopRefill::refill, period, period);
    }

    private static void refill() {
        CacheManager.cacheManager.serverCache.getUseTimesCache().forEach((item, cache) -> {
            if (item.getItemConfig().getBoolean("shk-refill") && cache.getBuyUseTimes() > 0) {
                cache.setBuyUseTimes(0, true, true);
            }
        });
    }
}
