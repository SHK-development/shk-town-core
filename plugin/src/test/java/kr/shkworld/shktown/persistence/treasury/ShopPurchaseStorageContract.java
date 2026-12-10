package kr.shkworld.shktown.persistence.treasury;

import kr.shkworld.shktown.core.treasury.RevenueShare;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.ZonedDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 구매액 누적·정산의 약속: 끝난 주만, 한 번만, 구매액의 10%(내림)가 국고에 들어간다. */
abstract class ShopPurchaseStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private static final RevenueShare TEN = new RevenueShare(Map.of(ShopPurchaseStorage.SOURCE, BigDecimal.TEN));
    private final TreasuryStorage treasury = new TreasuryStorage();
    private final ShopPurchaseStorage purchases = new ShopPurchaseStorage();
    private DataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        treasury.initialize(db);
        purchases.initialize(db);
    }

    private static long kst(String local) {
        return ZonedDateTime.parse(local + "+09:00[Asia/Seoul]").toInstant().toEpochMilli();
    }

    private void buy(long amount, long at) throws Exception {
        JdbcTransaction.run(db, c -> purchases.add(c, amount, at));
    }

    private long settle(long now) throws Exception {
        return JdbcTransaction.run(db, c -> purchases.settle(c, treasury, TEN, now));
    }

    private long treasuryBalance() throws Exception {
        try (var c = db.getConnection()) {
            return treasury.find(c, "treasury").orElseThrow().balance();
        }
    }

    @Test
    void weekStartsMondayMidnightKst() {
        assertEquals("2026-12-07", ShopPurchaseStorage.weekStart(kst("2026-12-13T23:59:59")));
        assertEquals("2026-12-14", ShopPurchaseStorage.weekStart(kst("2026-12-14T00:00:00")));
    }

    @Test
    void settlesOnlyFinishedWeeksOnce() throws Exception {
        buy(500, kst("2026-12-08T10:00:00"));
        buy(509, kst("2026-12-09T10:00:00"));
        buy(300, kst("2026-12-15T10:00:00"));
        long now = kst("2026-12-16T00:00:00");

        assertEquals(100, settle(now)); // 1009의 10%는 내림 100, 이번 주 300은 남는다
        assertEquals(0, settle(now));
        assertEquals(100, treasuryBalance());
        try (var c = db.getConnection()) {
            assertEquals(java.util.List.of(new ShopPurchaseStorage.Week("2026-12-14", 300)), purchases.unsettled(c));
        }
    }

    @Test
    void lateRecordDoesNotChangeSettledWeek() throws Exception {
        long old = kst("2026-12-08T10:00:00");
        buy(1000, old);
        settle(kst("2026-12-16T00:00:00"));

        boolean added = JdbcTransaction.run(db, c -> purchases.add(c, 100, old));
        assertFalse(added);
        assertEquals(100, treasuryBalance());
    }
}
