package kr.shkworld.shktown.service.treasury;

import kr.shkworld.shktown.core.treasury.RevenueShare;
import kr.shkworld.shktown.persistence.treasury.ShopPurchaseStorage;
import org.bukkit.configuration.ConfigurationSection;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/** config.yml {@code treasury}의 국고 귀속 비율. 잘못된 값은 예외로 알린다 (켤 때는 호출자가 0%로 시작하고, 다시 읽을 때는 거절한다). */
public final class TreasuryRates {
    private TreasuryRates() {
    }

    /** {@code treasury.shop-purchase-percent} (확정 정책 10). 0이면 누적하지 않는다. */
    public static RevenueShare shopPurchases(ConfigurationSection config) {
        var value = config.getString("treasury.shop-purchase-percent", "10");
        try {
            var percent = new BigDecimal(value);
            return percent.signum() == 0 ? RevenueShare.none()
                    : new RevenueShare(Map.of(ShopPurchaseStorage.SOURCE, percent));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("treasury.shop-purchase-percent가 올바르지 않습니다: " + value, e);
        }
    }

    /** {@code treasury.revenue-percent} (수입원 → 비율). */
    public static RevenueShare revenue(ConfigurationSection config) {
        var section = config.getConfigurationSection("treasury.revenue-percent");
        var percents = new HashMap<String, BigDecimal>();
        if (section != null) {
            for (var key : section.getKeys(false)) {
                var value = String.valueOf(section.get(key, 0));
                try {
                    percents.put(key, new BigDecimal(value));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("treasury.revenue-percent." + key + "가 숫자가 아닙니다: " + value, e);
                }
            }
        }
        return new RevenueShare(percents);
    }
}
