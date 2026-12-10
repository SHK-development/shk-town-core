package kr.shkworld.shktown.integration.ultimateshop;

import cn.superiormc.ultimateshop.managers.CacheManager;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 재고 제한 상품({@code shk-refill: true}, {@code buy-limits.global})을 마인크래프트 하루(현실 20분)마다 가득 채운다.
 * UltimateShop의 TIMER 초기화는 "마지막 구매 + 시간"이라 구매가 이어지면 충전이 밀리므로 서버 전체 구매 횟수를 직접 0으로
 * 돌린다. 한 번도 읽히지 않은 상품은 구매 기록이 없어 이미 가득 차 있다. 충전 주기는 서버 기동 시점부터 센다.
 */
public final class ShopRefill {
    private static final long PERIOD_TICKS = 20L * 60 * 20;

    private ShopRefill() {}

    public static void schedule(JavaPlugin plugin) {
        plugin.getServer().getScheduler().runTaskTimer(plugin, ShopRefill::refill, PERIOD_TICKS, PERIOD_TICKS);
    }

    private static void refill() {
        CacheManager.cacheManager.serverCache.getUseTimesCache().forEach((item, cache) -> {
            if (item.getItemConfig().getBoolean("shk-refill") && cache.getBuyUseTimes() > 0) {
                cache.setBuyUseTimes(0, true, true);
            }
        });
    }
}
