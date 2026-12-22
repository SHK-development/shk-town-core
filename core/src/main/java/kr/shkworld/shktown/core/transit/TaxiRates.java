package kr.shkworld.shktown.core.transit;

import java.math.BigDecimal;

/**
 * 택시 요금 (TRANSIT-REQ-064·091): 기본 요금 + 블록당 요금 x 거리. {@code interIslandDistance}(블록)와
 * {@code crossWorldSurchargePercent}(%, 50이면 1.5배)는 섬 간 택시를 켰을 때만 쓴다 ({@link TaxiFare}).
 */
public record TaxiRates(long baseFare, BigDecimal perBlock, long interIslandDistance, BigDecimal crossWorldSurchargePercent,
                        long minFare, long maxFare) {
    static final TaxiRates NORMAL = new TaxiRates(4500, BigDecimal.TEN, 500, BigDecimal.valueOf(50), 0, 100_000);
    static final long VIP_BASE_FARE = 6500;
}
