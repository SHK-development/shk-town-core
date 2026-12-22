package kr.shkworld.shktown.core.pawn;

import kr.shkworld.shktown.core.pawn.PawnDesk.Result;
import kr.shkworld.shktown.core.pawn.PawnRules.CashKind;
import kr.shkworld.shktown.core.pawn.PawnRules.Weighted;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 전당포 거래 순서 (경제 안전성, PM 12-16 (d), D-005 F 입금→회수): 지급 실패 시 아무것도 회수하지 않음, 지급 뒤 회수 실패 시
 * 지급 되돌림, 같은 현금다발은 한 번만 교환, 기록된 원금이 표에 없으면 미지급.
 */
class PawnDeskTest {
    private static final String CAMERA = "shktown:recycling_camera";
    private static final String CASH = "shktown:theft_cash_medium";

    private final PawnRules rules = new PawnRules(Map.of(CAMERA, 80_000L),
            Map.of(CASH, new CashKind(List.of(new Weighted<>(100_000L, 50), new Weighted<>(250_000L, 50)), 80)),
            Map.of());

    /** 소지품 가짜: 아이템별 개수. */
    private static class Bag implements PawnDesk.Holdings {
        final Map<String, Integer> items = new HashMap<>();

        @Override
        public int count(String item) {
            return items.getOrDefault(item, 0);
        }

        @Override
        public boolean take(String item, int amount) {
            if (count(item) < amount) {
                return false;
            }
            items.merge(item, -amount, Integer::sum);
            return true;
        }

    }

    /** 현금다발 한 장 가짜: 있으면 회수 가능. */
    private static final class Note implements PawnDesk.Bundle {
        boolean held = true;

        boolean vanishOnTake;

        @Override
        public boolean present() {
            return held;
        }

        @Override
        public boolean take() {
            if (!held || vanishOnTake) {
                return false;
            }
            held = false;
            return true;
        }
    }

    private static final class Wallet implements PawnDesk.Payout {
        long balance;
        boolean fail;

        @Override
        public boolean pay(long amount) {
            if (fail) {
                return false;
            }
            balance += amount;
            return true;
        }

        @Override
        public void refund(long amount) {
            balance -= amount;
        }
    }

    @Test
    void sellTakesThenPaysTheFixedPrice() {
        var desk = new PawnDesk(rules);
        var bag = new Bag();
        bag.items.put(CAMERA, 2);
        var wallet = new Wallet();
        var result = desk.sell(bag, wallet, CAMERA, 2);
        assertEquals(new Result.Sold(CAMERA, 2, 160_000), result);
        assertEquals(0, bag.count(CAMERA));
        assertEquals(160_000, wallet.balance);
        // 같은 요청을 다시 보내도 남은 게 없으니 지급 없음 (중복 클릭)
        assertEquals(Result.Refused.NOT_ENOUGH, desk.sell(bag, wallet, CAMERA, 2));
        assertEquals(160_000, wallet.balance);
    }

    @Test
    void sellRefusesUnlistedItemsAndShortCounts() {
        var desk = new PawnDesk(rules);
        var bag = new Bag();
        bag.items.put(CAMERA, 1);
        bag.items.put("shktown:recycling_broken_camera", 5);
        var wallet = new Wallet();
        assertEquals(Result.Refused.NOT_BUYABLE, desk.sell(bag, wallet, "shktown:recycling_broken_camera", 1), "고장품은 매입하지 않는다");
        assertEquals(Result.Refused.NOT_ENOUGH, desk.sell(bag, wallet, CAMERA, 2));
        assertEquals(Result.Refused.NOT_BUYABLE, desk.sell(bag, wallet, CAMERA, 0));
        assertEquals(1, bag.count(CAMERA), "거절되면 아무것도 회수하지 않는다");
        assertEquals(0, wallet.balance);
    }

    @Test
    void failedPaymentTakesNothing() {
        var desk = new PawnDesk(rules);
        var bag = new Bag();
        bag.items.put(CAMERA, 3);
        var wallet = new Wallet();
        wallet.fail = true;
        assertEquals(Result.Refused.PAY_FAILED, desk.sell(bag, wallet, CAMERA, 3));
        assertEquals(3, bag.count(CAMERA), "입금이 안 되면 회수하지 않는다");
    }

    @Test
    void failedTakeAfterPaymentRefunds() {
        var desk = new PawnDesk(rules);
        var bag = new Bag() {
            @Override
            public boolean take(String item, int amount) {
                return false; // 지급 뒤 회수 실패
            }
        };
        bag.items.put(CAMERA, 1);
        var wallet = new Wallet();
        assertEquals(Result.Refused.NOT_ENOUGH, desk.sell(bag, wallet, CAMERA, 1));
        assertEquals(0, wallet.balance, "지급을 되돌린다");
        var note = new Note();
        note.vanishOnTake = true;
        assertEquals(Result.Refused.GONE, desk.exchange(CASH, "b9", 100_000, note, wallet));
        assertEquals(0, wallet.balance);
        assertFalse(desk.exchanged("b9"), "교환 기록도 되돌린다");
    }

    @Test
    void bundleIsExchangedOnceAtEightyPercent() {
        var desk = new PawnDesk(rules);
        var note = new Note();
        var wallet = new Wallet();
        assertEquals(new Result.Exchanged(250_000, 50_000, 200_000), desk.exchange(CASH, "b1", 250_000, note, wallet));
        assertFalse(note.held);
        // 복제된 같은 ID의 현금다발: 거절하고 그 아이템은 건드리지 않는다
        var copy = new Note();
        assertEquals(Result.Refused.ALREADY_EXCHANGED, desk.exchange(CASH, "b1", 250_000, copy, wallet));
        assertTrue(copy.held);
        assertEquals(200_000, wallet.balance);
    }

    @Test
    void failedExchangeKeepsTheBundleAndAllowsARetry() {
        var desk = new PawnDesk(rules);
        var note = new Note();
        var wallet = new Wallet();
        wallet.fail = true;
        assertEquals(Result.Refused.PAY_FAILED, desk.exchange(CASH, "b2", 100_000, note, wallet));
        assertTrue(note.held, "지급 실패 시 현금다발은 그대로");
        assertFalse(desk.exchanged("b2"), "교환 기록도 되돌린다");
        wallet.fail = false;
        assertInstanceOf(Result.Exchanged.class, desk.exchange(CASH, "b2", 100_000, note, wallet));
        assertEquals(80_000, wallet.balance);
    }

    @Test
    void goneOrForgedBundlesAreNotPaid() {
        var desk = new PawnDesk(rules);
        var wallet = new Wallet();
        var gone = new Note();
        gone.held = false;
        assertEquals(Result.Refused.GONE, desk.exchange(CASH, "b3", 100_000, gone, wallet), "그 사이 버리거나 옮겼다");
        assertFalse(desk.exchanged("b3"));
        assertEquals(Result.Refused.UNKNOWN_PRINCIPAL, desk.exchange(CASH, "b4", 9_999_999, new Note(), wallet),
                "원금표에 없는 원금은 지급하지 않는다");
        assertEquals(Result.Refused.NOT_BUYABLE, desk.exchange("shktown:other", "b5", 100_000, new Note(), wallet));
        assertEquals(0, wallet.balance);
    }

    @Test
    void newPricesKeepTheRecordOfExchangedBundles() {
        var desk = new PawnDesk(rules);
        desk.markExchanged(List.of("note-1"));
        var next = new PawnRules(Map.of(CAMERA, 90_000L), rules.cash(), Map.of());
        desk.rules(next);
        assertEquals(90_000L, desk.rules().prices().get(CAMERA));
        assertTrue(desk.exchanged("note-1"), "가격을 다시 읽어도 같은 현금다발을 두 번 바꿔 주지 않는다");
    }
}
