package kr.shkworld.shktown.core.pawn;

import kr.shkworld.shktown.core.pawn.PawnBoard.Cash;
import kr.shkworld.shktown.core.pawn.PawnBoard.Snapshot;
import kr.shkworld.shktown.core.pawn.PawnRules.CashKind;
import kr.shkworld.shktown.core.pawn.PawnRules.Weighted;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 전당포 화면 값 (%shktown_pawn_*%): 쉼표 서식과 "원" 없음, 네임스페이스 없는 상품 이름, 없는 값은 빈 문자열,
 * 닫힘 상태, 그리고 다른 스레드에서 요청해도 가방을 직접 읽지 않고 메인 스레드 갱신을 맡기는 것.
 */
class PawnBoardTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final String PHONE = "shktown:recycling_phone";
    private static final String CASH_SMALL = "shktown:theft_cash_small";
    private static final String CASH_MEDIUM = "shktown:theft_cash_medium";

    private final CashKind small = new CashKind(List.of(new Weighted<>(120_000L, 100)), 80);
    private final CashKind medium = new CashKind(List.of(new Weighted<>(1_250_000L, 100)), 80);
    private final PawnRules rules = new PawnRules(Map.of(PHONE, 80_000L, "shktown:recycling_battery", 20_000L),
            Map.of(CASH_SMALL, small, CASH_MEDIUM, medium), Map.of());

    private final AtomicLong now = new AtomicLong(1_000);
    private final AtomicInteger reads = new AtomicInteger();
    private final List<Runnable> mainQueue = new ArrayList<>();
    private boolean onMain = true;
    private Snapshot current = new Snapshot(true, Map.of("recycling_phone", 3, "theft_vinyl_bag", 2), List.of(
            PawnBoard.row(small, CASH_SMALL, "id-1", 120_000), PawnBoard.row(medium, CASH_MEDIUM, "id-2", 1_250_000)));

    private PawnBoard board() {
        return new PawnBoard(rules, id -> {
            reads.incrementAndGet();
            return current;
        }, () -> onMain, mainQueue::add, now::get, 500);
    }

    private static String get(PawnBoard board, String key) {
        return board.value(PLAYER, "pawn_" + key);
    }

    @Test
    void formatsMoneyWithCommasAndNoWonSuffix() {
        var board = board();
        assertEquals("80,000", get(board, "price_recycling_phone"));
        assertEquals("20,000", get(board, "price_recycling_battery"));
        assertEquals("120,000", get(board, "cash_1_principal"));
        assertEquals("24,000", get(board, "cash_1_fee"));
        assertEquals("96,000", get(board, "cash_1_payout"));
        assertEquals("1,250,000", get(board, "cash_2_principal"));
        assertEquals("250,000", get(board, "cash_2_fee"));
        assertEquals("1,000,000", get(board, "cash_2_payout"));
    }

    @Test
    void itemsAreNamedWithoutNamespaceAndCashKindsWithoutThePrefix() {
        var board = board();
        assertEquals("small", get(board, "cash_1_kind"));
        assertEquals("medium", get(board, "cash_2_kind"));
        assertEquals("id-1", get(board, "cash_1_id"));
        assertEquals("2", get(board, "cash_count"));
        assertEquals("3", get(board, "held_recycling_phone"));
        assertEquals("2", get(board, "held_theft_vinyl_bag"), "개봉 대상도 같은 값 이름");
        assertEquals("0", get(board, "held_unknown_item"));
    }

    @Test
    void unknownValuesAreEmptyNotErrors() {
        var board = board();
        assertEquals("", get(board, "price_theft_vinyl_bag"), "매입 품목이 아니면 단가 없음");
        assertEquals("", get(board, "cash_3_kind"), "목록 밖의 n");
        assertEquals("", get(board, "cash_0_kind"));
        assertEquals("", get(board, "cash_x_kind"));
        assertEquals("", get(board, "cash_1_color"));
        assertEquals("", get(board, "cash_1"));
        assertEquals("", get(board, "nothing"));
        assertEquals("", board.value(PLAYER, "other_value"), "이 기능의 값이 아님");
    }

    @Test
    void stateIsOpenOnlyWhenTheCounterIsOpen() {
        var board = board();
        assertEquals("open", get(board, "state"));

        current = new Snapshot(false, Map.of("recycling_phone", 3), List.of());
        now.addAndGet(600);
        assertEquals("closed", get(board, "state"));
        assertEquals("0", get(board, "cash_count"));
    }

    @Test
    void mainThreadReadsAreCachedForTheTtlThenRefreshed() {
        var board = board();
        get(board, "held_recycling_phone");
        get(board, "cash_count");
        get(board, "state");
        assertEquals(1, reads.get(), "TTL 안에서는 가방을 다시 읽지 않는다");

        now.addAndGet(500);
        current = new Snapshot(true, Map.of("recycling_phone", 0), List.of());
        assertEquals("0", get(board, "held_recycling_phone"));
        assertEquals(2, reads.get());
    }

    @Test
    void offMainThreadNeverReadsTheBagAndAsksTheMainThreadToRefresh() {
        var board = board();
        onMain = false;

        assertEquals("closed", get(board, "state"), "아직 읽은 적이 없으면 닫힘으로 보인다");
        assertEquals("0", get(board, "cash_count"));
        assertEquals(0, reads.get(), "다른 스레드는 가방을 읽지 않는다");
        assertEquals(1, mainQueue.size(), "갱신 요청은 한 번만 쌓인다");

        mainQueue.forEach(Runnable::run); // 메인 스레드가 갱신
        assertEquals(1, reads.get());
        assertEquals("open", get(board, "state"));
        assertEquals("2", get(board, "cash_count"));
        assertEquals(1, reads.get());
    }

    @Test
    void staleValueIsServedOffMainWhileRefreshIsQueued() {
        var board = board();
        get(board, "state"); // 메인에서 한 번 읽음
        onMain = false;
        now.addAndGet(5_000);
        current = new Snapshot(true, Map.of("recycling_phone", 9), List.of());

        assertEquals("3", get(board, "held_recycling_phone"), "다른 스레드에는 마지막 값");
        assertEquals(1, mainQueue.size());
        mainQueue.forEach(Runnable::run);
        assertEquals("9", get(board, "held_recycling_phone"));
    }

    @Test
    void readerFailureKeepsTheLastValueAndNeverThrows() {
        var failing = new AtomicInteger(0);
        var board = new PawnBoard(rules, id -> {
            if (failing.get() > 0) {
                throw new IllegalStateException("읽기 실패");
            }
            return current;
        }, () -> onMain, mainQueue::add, now::get, 500);
        assertEquals("open", get(board, "state"));

        failing.set(1);
        now.addAndGet(1_000);
        assertEquals("open", get(board, "state"));
    }

    @Test
    void kindNameStripsNamespaceAndPrefix() {
        assertEquals("small", PawnBoard.kindName("shktown:theft_cash_small"));
        assertEquals("other_thing", PawnBoard.kindName("shktown:other_thing"));
        assertTrue(new Cash("small", 1, 0, 1, "x").principal() == 1);
    }
}
