package kr.shkworld.shktown.core.market;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;

/**
 * 시세 기록용 공통 가격: 서버 거래 횟수만 넣어 계산할 수 있는 가격식만 다룬다. 플레이어에 따라 달라지는 식은
 * 계산하지 않는다 (market.md 시세 이력).
 */
public final class CommonPriceFormula {
    private static final Set<String> KNOWN_KEYS =
            Set.of("economy-plugin", "amount", "min-amount", "max-amount", "placeholder");

    private CommonPriceFormula() {}

    /** 조건·적용 구간처럼 알 수 없는 설정이 있으면 거래 가격과 다를 수 있으므로 계산하지 않는다. */
    public static boolean supported(Set<String> priceKeys) {
        return priceKeys.contains("amount") && KNOWN_KEYS.containsAll(priceKeys);
    }

    /** 서버 거래 횟수를 넣은 계산식. 다른 placeholder가 남으면 비어 있다. */
    public static Optional<String> substitute(String formula, int serverBuyTimes, int serverSellTimes) {
        var result = formula.replace("{buy-times-server}", String.valueOf(serverBuyTimes))
                .replace("{sell-times-server}", String.valueOf(serverSellTimes));
        return result.contains("{") || result.contains("%") ? Optional.empty() : Optional.of(result);
    }

    /** UltimateShop과 같은 순서로 상한·하한을 적용한다. {@code null}은 제한 없음. */
    public static BigDecimal clamp(BigDecimal value, BigDecimal min, BigDecimal max) {
        var result = max != null && value.compareTo(max) > 0 ? max : value;
        return min != null && result.compareTo(min) < 0 ? min : result;
    }
}
