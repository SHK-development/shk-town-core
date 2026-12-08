package kr.shkworld.shktown.core.market;

import kr.shkworld.shktown.core.market.TradeMonitor.Anomaly;
import kr.shkworld.shktown.core.market.TradeMonitor.Ok;
import kr.shkworld.shktown.core.market.TradeMonitor.Unchecked;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 잔액 방향 검사 (market.md MARKET-DEC-004). 탐지 수단일 뿐 결제 성공 보장이 아님을 테스트로도 고정한다. */
class TradeMonitorTest {
    private static final boolean BUY = true;
    private static final boolean SELL = false;
    private final TradeMonitor monitor = new TradeMonitor();
    private final UUID player = UUID.randomUUID();

    @Test
    void normalTradesAreNotAnomalies() {
        monitor.before(player, "fish/A", BUY, true, 100);
        assertInstanceOf(Ok.class, monitor.after(player, "fish/A", BUY, 90));
        monitor.before(player, "fish/A", SELL, true, 90);
        assertInstanceOf(Ok.class, monitor.after(player, "fish/A", SELL, 95));
    }

    /** 샌드박스 7.1 T3·T8: 구매가 완료됐는데 대금이 빠지지 않음. */
    @Test
    void buyWithoutDebitIsAnAnomaly() {
        monitor.before(player, "fish/A", BUY, true, 0);
        var verdict = assertInstanceOf(Anomaly.class, monitor.after(player, "fish/A", BUY, 0));
        assertTrue(verdict.detail().contains("구매") && verdict.detail().contains(player.toString()));
    }

    /** 샌드박스 7.1 T4: 판매가 완료됐는데 대금이 들어오지 않음. */
    @Test
    void sellWithoutCreditIsAnAnomaly() {
        monitor.before(player, "fish/A", SELL, true, 500);
        assertInstanceOf(Anomaly.class, monitor.after(player, "fish/A", SELL, 500));
    }

    @Test
    void movementSmallerThanEpsilonCountsAsNoMovement() {
        monitor.before(player, "k", BUY, true, 100);
        assertInstanceOf(Anomaly.class, monitor.after(player, "k", BUY, 99.996));
        monitor.before(player, "k", BUY, true, 100);
        assertInstanceOf(Ok.class, monitor.after(player, "k", BUY, 99.99));
    }

    @Test
    void tradesWithoutVaultMoneyAreNotChecked() {
        monitor.before(player, "k", BUY, false, 100);
        assertInstanceOf(Unchecked.class, monitor.after(player, "k", BUY, 100));
    }

    /** 사전 이벤트 뒤 재고 부족 등으로 완료 이벤트가 없던 거래가 다음 거래를 오탐하게 하지 않는다. */
    @Test
    void preEventWithoutFinishDoesNotPoisonTheNextTrade() {
        monitor.before(player, "k/A", SELL, true, 100);
        monitor.before(player, "k/B", BUY, true, 100);
        assertInstanceOf(Ok.class, monitor.after(player, "k/B", BUY, 80));
        assertInstanceOf(Unchecked.class, monitor.after(player, "k/A", SELL, 80), "짝 없는 완료는 판정하지 않음");
    }

    @Test
    void playersAreNotMixedUp() {
        var other = UUID.randomUUID();
        monitor.before(player, "k", SELL, true, 10);
        monitor.before(other, "k", SELL, true, 1000);
        assertInstanceOf(Ok.class, monitor.after(other, "k", SELL, 1005));
        assertInstanceOf(Ok.class, monitor.after(player, "k", SELL, 15));
    }

    /** 한계 고정 (R2): 거래 순간 다른 출금이 겹치면 정상 판매도 이상으로 본다(차단 쪽 실패). */
    @Test
    void overlappingOutsideDebitIsReportedAsAnomaly() {
        monitor.before(player, "k", SELL, true, 1000);
        assertInstanceOf(Anomaly.class, monitor.after(player, "k", SELL, 1000 + 5 - 100));
    }

    /** 한계 고정: 방향만 보므로 금액이 일부만 움직인 경우는 잡지 못한다. */
    @Test
    void partialAmountIsNotDetected() {
        monitor.before(player, "k", BUY, true, 100);
        assertInstanceOf(Ok.class, monitor.after(player, "k", BUY, 99)); // 기대 출금이 10이었더라도
    }
}
