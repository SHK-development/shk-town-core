package kr.shkworld.shktown.core.common;

import kr.shkworld.shktown.core.common.StackFit.Request;
import kr.shkworld.shktown.core.common.StackFit.Slot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StackFitTest {
    private static final Slot EMPTY = new Slot(StackFit.EMPTY, 0, 64);

    private static List<Slot> full(int slots, int kind, int max) {
        var list = new ArrayList<Slot>();
        for (int i = 0; i < slots; i++) {
            list.add(new Slot(kind, max, max));
        }
        return list;
    }

    @Test
    void fullInventoryOfOtherItemsHasNoRoom() {
        // Arrange: 36칸이 전부 다른 아이템(종류 1)으로 가득 찬 인벤토리
        var slots = full(36, 1, 64);

        // Act & Assert: 종류 2를 1개도 넣을 수 없다 (인벤토리 가득 → 행동 차단의 근거)
        assertEquals(1, StackFit.overflow(slots, List.of(new Request(2, 1, 64))));
        assertFalse(StackFit.fits(slots, List.of(new Request(2, 1, 64))));
    }

    @Test
    void partialStackOfSameKindAcceptsUpToMax() {
        // Arrange: 같은 종류 60/64 한 칸뿐, 나머지는 다른 아이템으로 가득
        var slots = full(35, 1, 64);
        slots.add(new Slot(2, 60, 64));

        // Act & Assert: 4개까지는 들어가고 5개째부터 넘친다
        assertTrue(StackFit.fits(slots, List.of(new Request(2, 4, 64))));
        assertEquals(1, StackFit.overflow(slots, List.of(new Request(2, 5, 64))));
    }

    @Test
    void stackSizeOfOneNeedsOneEmptySlotPerItem() {
        // Arrange: 빈 칸 2개, 최대 스택 1인 아이템(도구)
        var slots = full(34, 1, 64);
        slots.add(EMPTY);
        slots.add(EMPTY);

        // Act & Assert: 2개는 들어가고 3개는 1개 넘친다
        assertTrue(StackFit.fits(slots, List.of(new Request(5, 2, 1))));
        assertEquals(1, StackFit.overflow(slots, List.of(new Request(5, 3, 1))));
    }

    @Test
    void multipleRequestsShareTheSameEmptySlots() {
        // Arrange: 빈 칸 1개에 서로 다른 두 아이템을 요청 (각각 따로 검사하면 둘 다 통과하는 함정)
        var slots = full(35, 1, 64);
        slots.add(EMPTY);

        // Act
        int overflow = StackFit.overflow(slots, List.of(new Request(2, 1, 64), new Request(3, 1, 64)));

        // Assert: 한 칸을 두 번 쓸 수 없으므로 1개가 넘친다
        assertEquals(1, overflow);
    }

    @Test
    void requestSpillsAcrossPartialStacksThenEmptySlots() {
        // Arrange: 같은 종류 반쯤 찬 칸(32/64)과 빈 칸 하나
        var slots = new ArrayList<Slot>(full(34, 1, 64));
        slots.add(new Slot(2, 32, 64));
        slots.add(EMPTY);

        // Act & Assert: 32 + 64 = 96개까지 들어간다
        assertTrue(StackFit.fits(slots, List.of(new Request(2, 96, 64))));
        assertEquals(1, StackFit.overflow(slots, List.of(new Request(2, 97, 64))));
    }

    @Test
    void doesNotMutateInputAndZeroAmountSlotCountsAsEmpty() {
        // Arrange: 수량 0인 슬롯은 빈 칸으로 취급한다
        var slots = List.of(new Slot(1, 0, 64));

        // Act
        boolean fits = StackFit.fits(slots, List.of(new Request(2, 64, 64)));

        // Assert
        assertTrue(fits);
        assertEquals(0, slots.get(0).amount());
    }

    @Test
    void differentKindPartialStackDoesNotAbsorbRequest() {
        // Arrange: 종류 1이 부분 스택으로 남은 칸 하나뿐인 인벤토리 (나머지는 가득)
        var slots = new ArrayList<>(full(35, 1, 64));
        slots.add(new Slot(1, 10, 64));

        // Act: 종류 2는 다른 종류 스택에 합쳐질 수 없다
        int overflow = StackFit.overflow(slots, List.of(new Request(2, 5, 64)));

        // Assert: 잡는 버그 = kind 비교 없이 "여유 있는 칸"에 넣는 오판
        assertEquals(5, overflow);
    }

    @Test
    void smallerMaxStackSizeIsRespectedForPartialStacks() {
        // Arrange: 최대 16개 아이템이 14개 든 칸 하나 + 나머지 가득
        var slots = new ArrayList<>(full(35, 1, 64));
        slots.add(new Slot(2, 14, 16));

        // Act & Assert: 2개는 들어가고 3개째부터 넘친다
        assertEquals(0, StackFit.overflow(slots, List.of(new Request(2, 2, 16))));
        assertEquals(1, StackFit.overflow(slots, List.of(new Request(2, 3, 16))));
    }

    @Test
    void maxTwentyPartialStackAndSingleEmptySlot() {
        // Arrange: 15/20 한 칸 + 빈 칸 하나 + 나머지 가득 (POLICIES-POL-057)
        var slots = new ArrayList<>(full(34, 1, 20));
        slots.add(new Slot(2, 15, 20));
        slots.add(EMPTY);

        // Act & Assert: 5 + 20 = 25개까지 들어가고, 30개면 정확히 5개가 남는다
        assertEquals(0, StackFit.overflow(slots, List.of(new Request(2, 25, 20))));
        assertEquals(5, StackFit.overflow(slots, List.of(new Request(2, 30, 20))));
    }

    @Test
    void overflowIsExactAmountThatDoesNotFit() {
        // Arrange: 빈 칸 2개 (용량 128) — 초과분 드롭 개수의 정확성이 핵심
        var slots = new ArrayList<>(full(34, 1, 64));
        slots.add(EMPTY);
        slots.add(EMPTY);

        // Act & Assert
        assertEquals(0, StackFit.overflow(slots, List.of(new Request(2, 128, 64))));
        assertEquals(72, StackFit.overflow(slots, List.of(new Request(2, 200, 64))));
    }

    @Test
    void zeroOrEmptyRequestAlwaysFitsEvenInFullInventory() {
        // Arrange
        var slots = full(36, 1, 64);

        // Act & Assert: 수량 0 요청이나 요청 없음은 항상 통과 (불필요한 차단 방지)
        assertTrue(StackFit.fits(slots, List.of(new Request(2, 0, 64))));
        assertTrue(StackFit.fits(slots, List.of()));
    }
}
