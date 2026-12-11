package kr.shkworld.shktown.core.market;

import kr.shkworld.shktown.core.market.PriceSeries.Field;
import kr.shkworld.shktown.core.market.PriceSeries.Sample;
import kr.shkworld.shktown.core.market.PriceSeries.Window;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PriceSeriesTest {
    private static final Duration INTERVAL = Duration.ofMinutes(10);
    private static final long NOW = Duration.ofDays(100).toMillis();

    private static Sample sample(Duration ago, Long buy, long stock) {
        var price = buy == null ? null : BigDecimal.valueOf(buy);
        return new Sample(NOW - ago.toMillis(), price, price, stock);
    }

    @Test
    void changeComparesWithTheSampleNearestToOneDayAgo() {
        var series = new PriceSeries();
        series.add(sample(Duration.ofHours(24).plusMinutes(8), 100L, 10));
        series.add(sample(Duration.ofHours(24).minusMinutes(2), 200L, 20));
        series.add(sample(Duration.ZERO, 250L, 5));

        var view = series.view(NOW, INTERVAL);

        assertEquals("+50원", PriceSeries.text(view, "change-buy"));
        assertEquals("up", PriceSeries.text(view, "trend-sell"));
        assertEquals("-15", PriceSeries.text(view, "change-stock"));
        assertEquals("down", PriceSeries.text(view, "trend-stock"));
    }

    @Test
    void changeIsPendingWithoutOldOrRecentSampleOrPrice() {
        var tooNew = new PriceSeries();
        tooNew.add(sample(Duration.ofHours(23), 100L, 1));
        tooNew.add(sample(Duration.ZERO, 100L, 1));
        var stale = new PriceSeries();
        stale.add(sample(Duration.ofHours(24), 100L, 1));
        stale.add(sample(Duration.ofHours(1), 100L, 1));
        var unpriced = new PriceSeries();
        unpriced.add(sample(Duration.ofHours(24), null, 1));
        unpriced.add(sample(Duration.ZERO, null, 1));

        assertEquals("집계 중", PriceSeries.text(tooNew.view(NOW, INTERVAL), "change-buy"));
        assertEquals("pending", PriceSeries.text(stale.view(NOW, INTERVAL), "trend-stock"));
        assertEquals("집계 중", PriceSeries.text(unpriced.view(NOW, INTERVAL), "change-buy"));
        assertEquals("0", PriceSeries.text(unpriced.view(NOW, INTERVAL), "change-stock"));
        assertEquals("집계 중", PriceSeries.text(null, "change-sell"));
    }

    @Test
    void historyKeepsTheLastValueOfEachBucket() {
        var series = new PriceSeries();
        series.add(sample(Duration.ofHours(24), 1L, 1));
        series.add(sample(Duration.ofMinutes(50), 2L, 2));
        series.add(sample(Duration.ofMinutes(10), 3L, 3));
        series.add(sample(Duration.ZERO, 4L, 4));

        var view = series.view(NOW, INTERVAL);

        assertEquals(BigDecimal.valueOf(4), view.point(Field.BUY, Window.DAY, 23));
        assertNull(view.point(Field.BUY, Window.DAY, 0), "창의 시작 시각은 첫 구간에 넣지 않는다");
        assertEquals("4", PriceSeries.text(view, "hist-buy-24h-23"));
        assertEquals("", PriceSeries.text(view, "hist-buy-24h-1"));
        assertEquals("4", PriceSeries.text(view, "hist-stock-30d-23"));
        assertNull(PriceSeries.text(view, "hist-buy-24h-24"));
        assertNull(PriceSeries.text(view, "hist-buy-1y-0"));
        assertNull(PriceSeries.text(view, "stock"));
    }

    @Test
    void prunedSamplesLeaveTheHistory() {
        var series = new PriceSeries();
        series.add(sample(Duration.ofDays(31), 1L, 1));
        series.add(sample(Duration.ofDays(20), 2L, 2));

        series.prune(NOW - Duration.ofDays(30).toMillis());
        var view = series.view(NOW, INTERVAL);

        assertEquals(BigDecimal.valueOf(2), view.point(Field.STOCK, Window.MONTH, 7));
    }

    @Test
    void commonPriceOnlyUsesServerTradeCounts() {
        assertEquals("(7-3-1)", CommonPriceFormula.substitute("({sell-times-server}-{buy-times-server}-1)", 3, 7)
                .orElseThrow());
        assertTrue(CommonPriceFormula.substitute("100-{buy-times-player}", 0, 0).isEmpty());
        assertTrue(CommonPriceFormula.substitute("%vault_eco_balance%", 0, 0).isEmpty());
        assertTrue(CommonPriceFormula.supported(Set.of("economy-plugin", "amount", "min-amount")));
        assertFalse(CommonPriceFormula.supported(Set.of("amount", "conditions")));
        assertEquals(BigDecimal.valueOf(500), CommonPriceFormula.clamp(BigDecimal.valueOf(900),
                BigDecimal.valueOf(5), BigDecimal.valueOf(500)));
        assertEquals(BigDecimal.valueOf(5), CommonPriceFormula.clamp(BigDecimal.ONE, BigDecimal.valueOf(5), null));
    }
}
