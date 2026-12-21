package kr.shkworld.shktown.core.pawn;

import kr.shkworld.shktown.core.pawn.PawnCounter.Status;
import kr.shkworld.shktown.core.pawn.PawnDesk.Result;
import kr.shkworld.shktown.core.pawn.PawnRules.CashKind;
import kr.shkworld.shktown.core.pawn.PawnRules.Weighted;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 전당포 창구 (상자 화면과 /전당포 명령이 같이 쓰는 한 길): 판매 1개·전부, 모자란 소지품, 서버 상태, 교환 때 다발 ID 확인
 * (없는 ID·남의 ID·원금표에 없는 다발·이미 교환), 연타(같은 ID 두 번)에서 돈이 한 번만 나가는지.
 * 목적: 화면이 보낸 ID·수량을 믿지 않고 Core가 다시 판정하는지, 어떤 거절에서도 돈과 아이템이 둘 다 움직이지 않는지.
 */
class PawnCounterTest {
    private static final String BATTERY = "shktown:recycling_battery";
    private static final String CASH = "shktown:theft_cash_small";
    private static final String ID = "11111111-1111-1111-1111-111111111111";

    private final PawnRules rules = new PawnRules(Map.of(BATTERY, 20_000L),
            Map.of(CASH, new CashKind(List.of(new Weighted<>(50_000L, 50), new Weighted<>(100_000L, 50)), 80)), Map.of());
    private final PawnDesk desk = new PawnDesk(rules);
    private Status status = Status.OPEN;
    private boolean exchangeReady = true;
    private final Set<String> missing = new HashSet<>();
    private final PawnCounter counter = new PawnCounter(desk, () -> status, () -> exchangeReady, item -> !missing.contains(item));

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

    private static final class Wallet implements PawnDesk.Payout {
        long balance;
        boolean fail;
        int payments;

        @Override
        public boolean pay(long amount) {
            if (fail) {
                return false;
            }
            balance += amount;
            payments++;
            return true;
        }

        @Override
        public void refund(long amount) {
            balance -= amount;
        }
    }

    /** 한 플레이어의 가방: ID로 찾은 다발. 회수하면 사라지는 진짜 다발과, 회수 뒤에도 남는 복제품을 모두 흉내 낸다. */
    private static final class Pocket implements PawnCounter.Bundles {
        final Map<String, PawnCounter.Found> bundles = new HashMap<>();
        final List<String> taken = new ArrayList<>();

        void add(String id, String kind, long principal, boolean duplicate) {
            bundles.put(id, new PawnCounter.Found(kind, principal, new PawnDesk.Bundle() {
                private boolean here = true;

                @Override
                public boolean present() {
                    return here;
                }

                @Override
                public boolean take() {
                    if (!here) {
                        return false;
                    }
                    taken.add(id);
                    here = duplicate; // 복제품이 있으면 회수해도 같은 ID가 남아 있다
                    if (!duplicate) {
                        bundles.remove(id);
                    }
                    return true;
                }
            }));
        }

        @Override
        public Optional<PawnCounter.Found> find(String bundleId) {
            return Optional.ofNullable(bundles.get(bundleId));
        }
    }

    // ---------------------------------------------------------------- 판매

    @Test
    void sellsOneThenAllOfWhatIsHeld() {
        var bag = new Bag();
        bag.items.put(BATTERY, 5);
        var wallet = new Wallet();

        var one = assertInstanceOf(Result.Sold.class, counter.sell(bag, wallet, BATTERY, 1));
        assertEquals(20_000, one.total());
        var all = assertInstanceOf(Result.Sold.class, counter.sell(bag, wallet, BATTERY, bag.count(BATTERY)));

        assertEquals(4, all.amount());
        assertEquals(80_000, all.total());
        assertEquals(100_000, wallet.balance);
        assertEquals(0, bag.count(BATTERY));
    }

    @Test
    void refusesWhenTheBagHasTooFewAndMovesNothing() {
        var bag = new Bag();
        bag.items.put(BATTERY, 1);
        var wallet = new Wallet();

        assertEquals(Result.Refused.NOT_ENOUGH, counter.sell(bag, wallet, BATTERY, 2));
        assertEquals(Result.Refused.NOT_ENOUGH, counter.sell(new Bag(), wallet, BATTERY, 1), "전부인데 하나도 없으면 1개로 판정");

        assertEquals(0, wallet.balance);
        assertEquals(1, bag.count(BATTERY));
    }

    @Test
    void refusesItemsThePawnshopDoesNotBuyOrCannotMake() {
        var bag = new Bag();
        bag.items.put("shktown:other", 3);
        bag.items.put(BATTERY, 3);
        var wallet = new Wallet();
        missing.add(BATTERY); // CraftEngine에 아이템 정의가 없다

        assertEquals(Result.Refused.NOT_BUYABLE, counter.sell(bag, wallet, "shktown:other", 1));
        assertEquals(Result.Refused.NOT_BUYABLE, counter.sell(bag, wallet, BATTERY, 1));
        assertEquals(0, wallet.balance);
    }

    @Test
    void payFailureKeepsTheItemsAndRollbackRestoresTheMoney() {
        var bag = new Bag();
        bag.items.put(BATTERY, 2);
        var wallet = new Wallet();
        wallet.fail = true;

        assertEquals(Result.Refused.PAY_FAILED, counter.sell(bag, wallet, BATTERY, 2));
        assertEquals(2, bag.count(BATTERY));

        // 입금 뒤 회수가 실패하면 입금을 되돌린다
        var broken = new Bag() {
            @Override
            public boolean take(String item, int amount) {
                return false;
            }
        };
        broken.items.put(BATTERY, 2);
        wallet.fail = false;
        assertEquals(Result.Refused.NOT_ENOUGH, counter.sell(broken, wallet, BATTERY, 2));
        assertEquals(0, wallet.balance);
    }

    @Test
    void closedServerRefusesBothTradesBeforeTouchingAnything() {
        var bag = new Bag();
        bag.items.put(BATTERY, 1);
        var wallet = new Wallet();
        var pocket = new Pocket();
        pocket.add(ID, CASH, 50_000, false);

        for (var closed : List.of(Status.DISABLED, Status.DRAINING)) {
            status = closed;
            var expected = closed == Status.DISABLED ? Result.Refused.DISABLED : Result.Refused.DRAINING;
            assertEquals(expected, counter.sell(bag, wallet, BATTERY, 1));
            assertEquals(expected, counter.exchange(pocket, wallet, ID));
        }
        assertEquals(0, wallet.balance);
        assertEquals(1, bag.count(BATTERY));
        assertTrue(pocket.taken.isEmpty());
        assertFalse(counter.open());
    }

    // ---------------------------------------------------------------- 교환

    @Test
    void exchangesABundleByItsIdAndPaysTheRecordedPrincipalMinusFee() {
        var pocket = new Pocket();
        pocket.add(ID, CASH, 50_000, false);
        var wallet = new Wallet();

        var done = assertInstanceOf(Result.Exchanged.class, counter.exchange(pocket, wallet, ID));

        assertEquals(50_000, done.principal());
        assertEquals(10_000, done.fee());
        assertEquals(40_000, done.paid());
        assertEquals(40_000, wallet.balance);
        assertEquals(List.of(ID), pocket.taken);
    }

    @Test
    void unknownOrForeignIdPaysNothingAndTouchesNoBundle() {
        var pocket = new Pocket();
        pocket.add(ID, CASH, 50_000, false);
        var wallet = new Wallet();

        // 내 가방에 없는 ID: 없는 ID, 다른 사람의 다발 ID, 화면 자리표시가 치환되지 않은 문자열이 모두 같다
        assertEquals(Result.Refused.GONE, counter.exchange(pocket, wallet, "22222222-2222-2222-2222-222222222222"));
        assertEquals(Result.Refused.GONE, counter.exchange(pocket, wallet, "%shktown_pawn_cash_1_id%"));
        assertEquals(Result.Refused.GONE, counter.exchange(new Pocket(), wallet, ID));

        assertEquals(0, wallet.balance);
        assertTrue(pocket.taken.isEmpty());
        assertTrue(pocket.bundles.containsKey(ID));
    }

    @Test
    void principalNotInTheTableIsNotPaid() {
        var pocket = new Pocket();
        pocket.add(ID, CASH, 77_777, false); // 원금표에 없는 값 (수정된 아이템)
        var wallet = new Wallet();

        assertEquals(Result.Refused.UNKNOWN_PRINCIPAL, counter.exchange(pocket, wallet, ID));
        assertEquals(0, wallet.balance);
        assertTrue(pocket.taken.isEmpty());
    }

    @Test
    void doubleClickPaysOnceBecauseTheBundleIsGoneTheSecondTime() {
        var pocket = new Pocket();
        pocket.add(ID, CASH, 100_000, false);
        var wallet = new Wallet();

        assertInstanceOf(Result.Exchanged.class, counter.exchange(pocket, wallet, ID));
        assertEquals(Result.Refused.GONE, counter.exchange(pocket, wallet, ID));

        assertEquals(80_000, wallet.balance);
        assertEquals(1, wallet.payments);
    }

    @Test
    void duplicatedBundleWithTheSameIdIsRefusedAfterTheFirstExchange() {
        // 복제로 같은 ID의 다발이 남아 있어도 한 번만 지급한다 (회수 뒤에도 가방에 같은 ID가 있다)
        var pocket = new Pocket();
        pocket.add(ID, CASH, 100_000, true);
        var wallet = new Wallet();

        assertInstanceOf(Result.Exchanged.class, counter.exchange(pocket, wallet, ID));
        assertEquals(Result.Refused.ALREADY_EXCHANGED, counter.exchange(pocket, wallet, ID));

        assertEquals(80_000, wallet.balance);
        assertEquals(1, wallet.payments);
    }

    @Test
    void exchangeRecordNotReadyBlocksOnlyTheExchange() {
        exchangeReady = false;
        var pocket = new Pocket();
        pocket.add(ID, CASH, 50_000, false);
        var wallet = new Wallet();
        var bag = new Bag();
        bag.items.put(BATTERY, 1);

        assertEquals(Result.Refused.UNAVAILABLE, counter.exchange(pocket, wallet, ID));
        assertInstanceOf(Result.Sold.class, counter.sell(bag, wallet, BATTERY, 1));

        assertTrue(pocket.taken.isEmpty());
        assertEquals(20_000, wallet.balance);
    }

    @Test
    void payFailureLeavesTheBundleAndAllowsRetry() {
        var pocket = new Pocket();
        pocket.add(ID, CASH, 50_000, false);
        var wallet = new Wallet();
        wallet.fail = true;

        assertEquals(Result.Refused.PAY_FAILED, counter.exchange(pocket, wallet, ID));
        assertTrue(pocket.bundles.containsKey(ID));

        wallet.fail = false;
        assertInstanceOf(Result.Exchanged.class, counter.exchange(pocket, wallet, ID));
        assertEquals(40_000, wallet.balance);
    }
}
