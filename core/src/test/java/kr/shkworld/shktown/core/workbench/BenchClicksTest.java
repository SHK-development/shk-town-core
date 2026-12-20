package kr.shkworld.shktown.core.workbench;

import kr.shkworld.shktown.core.workbench.BenchClicks.Action;
import kr.shkworld.shktown.core.workbench.BenchClicks.Cell;
import kr.shkworld.shktown.core.workbench.BenchClicks.Location;
import kr.shkworld.shktown.core.workbench.BenchClicks.Move;
import kr.shkworld.shktown.core.workbench.BenchClicks.Verdict;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 조리대 화면의 칸 배치와 클릭·드래그 규칙 (COOK-REQ-011·012). */
class BenchClicksTest {
    private static final String COAL = "coal";
    private static final String BOWL = "bowl";
    private static final Set<String> IDS = Set.of("carrot", "tomato", COAL, BOWL);

    private static final BenchSlots FURNACE = BenchSlots.plan(BenchSlots.Kind.FURNACE, 4, true);
    private static final BenchSlots.Rules FURNACE_RULES = FURNACE.rules(IDS, COAL, BOWL);
    private static final BenchSlots STOVE = BenchSlots.plan(BenchSlots.Kind.ASSEMBLY, 3, false);
    private static final BenchSlots.Rules STOVE_RULES = STOVE.rules(Set.of("main", "side", BOWL), COAL, BOWL);

    private static int firstIngredient(BenchSlots slots) {
        return slots.ingredients().get(0);
    }

    // ---- 칸 배치 ----

    @Test
    void furnaceHasIngredientSlotsCoalSlotAndOneResultSlot() {
        assertEquals(List.of(10, 11, 12, 13), FURNACE.ingredients());
        assertEquals(BenchSlots.Role.COAL, FURNACE.role(BenchSlots.FUEL));
        assertEquals(List.of(BenchSlots.FIRST_RESULT), FURNACE.results());
        assertArrayEquals(new int[] {10, 11, 12, 13, 16}, FURNACE.inputSlots());
        assertEquals(BenchSlots.Role.RESULT, FURNACE.role(BenchSlots.FIRST_RESULT));
        assertEquals(BenchSlots.Role.NONE, FURNACE.role(BenchSlots.STATUS), "상태 표시 칸은 장식이다");
    }

    @Test
    void blenderHasNoCoalSlot() {
        var blender = BenchSlots.plan(BenchSlots.Kind.FURNACE, 3, false);
        assertFalse(blender.hasFuel());
        assertEquals(BenchSlots.Role.NONE, blender.role(BenchSlots.FUEL));
        assertArrayEquals(new int[] {10, 11, 12}, blender.inputSlots());
    }

    @Test
    void stoveHasBowlSlotNoCoalAndTwoResultSlotsForSetAndBowl() {
        assertEquals(BenchSlots.Role.BOWL, STOVE.role(BenchSlots.FUEL));
        assertEquals(List.of(34, 35), STOVE.results(), "완성 세트와 돌려받는 그릇을 따로 담는다 (COOK-REQ-012)");
        assertArrayEquals(new int[] {10, 11, 12, 16}, STOVE.inputSlots());
    }

    @Test
    void inputAndResultSlotsNeverOverlapAndStayInsideTheScreen() {
        for (var kind : BenchSlots.Kind.values()) {
            for (int count = 1; count <= BenchSlots.MAX_INGREDIENTS; count++) {
                var slots = BenchSlots.plan(kind, count, true);
                var all = new java.util.HashSet<Integer>();
                for (int slot : slots.inputSlots()) {
                    assertTrue(all.add(slot), "겹침 " + slot);
                    assertTrue(slot >= 0 && slot < BenchSlots.SIZE);
                }
                for (int slot : slots.resultSlots()) {
                    assertTrue(all.add(slot), "겹침 " + slot);
                    assertTrue(slot < BenchSlots.SIZE);
                }
                assertFalse(BenchSlots.PROGRESS.stream().anyMatch(all::contains), "진행 막대와 겹침");
                assertFalse(all.contains(BenchSlots.STATUS) || all.contains(BenchSlots.HELP)
                        || all.contains(BenchSlots.RESULT_LABEL));
            }
        }
    }

    @Test
    void ingredientCountMustFitTheRow() {
        assertThrows(IllegalArgumentException.class, () -> BenchSlots.plan(BenchSlots.Kind.FURNACE, 0, true));
        assertThrows(IllegalArgumentException.class,
                () -> BenchSlots.plan(BenchSlots.Kind.FURNACE, BenchSlots.MAX_INGREDIENTS + 1, true));
    }

    // ---- 칸별로 놓을 수 있는 아이템 ----

    @Test
    void coalGoesOnlyInTheCoalSlot() {
        assertTrue(FURNACE_RULES.accepts(BenchSlots.FUEL, COAL));
        assertFalse(FURNACE_RULES.accepts(BenchSlots.FUEL, "carrot"), "석탄 칸에 재료는 놓을 수 없다");
        assertFalse(FURNACE_RULES.accepts(firstIngredient(FURNACE), COAL), "재료 칸에 석탄은 놓을 수 없다");
    }

    @Test
    void ingredientSlotsTakeOnlyThisStationsIngredients() {
        assertTrue(FURNACE_RULES.accepts(10, "carrot"));
        assertFalse(FURNACE_RULES.accepts(10, "diamond"), "이 조리대에서 쓰지 않는 아이템");
        assertFalse(FURNACE_RULES.accepts(10, ""));
        assertFalse(FURNACE_RULES.accepts(10, null));
    }

    @Test
    void bowlIsAnOrdinaryIngredientOnFurnaceStationsButHasItsOwnSlotOnTheStove() {
        assertTrue(FURNACE_RULES.accepts(10, BOWL), "냄비·프라이팬 레시피는 그릇을 재료로 쓴다");
        assertTrue(STOVE_RULES.accepts(BenchSlots.FUEL, BOWL));
        assertFalse(STOVE_RULES.accepts(10, BOWL), "스토브의 그릇은 그릇 칸에만");
        assertFalse(STOVE_RULES.accepts(BenchSlots.FUEL, "main"));
        assertTrue(STOVE_RULES.accepts(10, "main"));
    }

    @Test
    void nothingCanBePlacedInResultOrDecorSlots() {
        for (var item : List.of("carrot", COAL, BOWL)) {
            assertFalse(FURNACE_RULES.accepts(BenchSlots.FIRST_RESULT, item));
            assertFalse(FURNACE_RULES.accepts(BenchSlots.STATUS, item));
            assertFalse(STOVE_RULES.accepts(35, item));
        }
    }

    @Test
    void slotsAcceptingListsTargetsInScreenOrder() {
        assertEquals(List.of(10, 11, 12, 13), FURNACE_RULES.slotsAccepting("carrot"));
        assertEquals(List.of(BenchSlots.FUEL), FURNACE_RULES.slotsAccepting(COAL));
        assertEquals(List.of(), FURNACE_RULES.slotsAccepting("diamond"));
    }

    // ---- 클릭 ----

    private static Verdict top(BenchSlots.Rules rules, int slot, Action action, String cursor) {
        return BenchClicks.click(rules, Location.TOP, slot, action, cursor);
    }

    @Test
    void placingOnInputSlotsIsAllowedOnlyForAcceptedItems() {
        assertEquals(Verdict.ALLOW, top(FURNACE_RULES, 10, Action.PLACE, "carrot"));
        assertEquals(Verdict.ALLOW, top(FURNACE_RULES, 10, Action.SWAP, "tomato"));
        assertEquals(Verdict.DENY, top(FURNACE_RULES, 10, Action.PLACE, "diamond"));
        assertEquals(Verdict.DENY, top(FURNACE_RULES, 10, Action.SWAP, COAL));
        assertEquals(Verdict.ALLOW, top(FURNACE_RULES, BenchSlots.FUEL, Action.PLACE, COAL));
        assertEquals(Verdict.DENY, top(FURNACE_RULES, BenchSlots.FUEL, Action.PLACE, "carrot"));
    }

    @Test
    void takingFromInputAndResultSlotsIsAllowed() {
        assertEquals(Verdict.ALLOW, top(FURNACE_RULES, 10, Action.PICKUP, ""));
        assertEquals(Verdict.ALLOW, top(FURNACE_RULES, BenchSlots.FIRST_RESULT, Action.PICKUP, ""));
        assertEquals(Verdict.ALLOW, top(FURNACE_RULES, BenchSlots.FIRST_RESULT, Action.SHIFT, ""),
                "결과를 Shift 클릭으로 인벤토리에 옮긴다");
        assertEquals(Verdict.ALLOW, top(STOVE_RULES, 35, Action.PICKUP, ""));
    }

    @Test
    void resultSlotsRejectEverythingExceptTakingTheResult() {
        for (var action : List.of(Action.PLACE, Action.SWAP, Action.COLLECT, Action.OTHER)) {
            assertEquals(Verdict.DENY, top(FURNACE_RULES, BenchSlots.FIRST_RESULT, action, "carrot"), action.name());
            assertEquals(Verdict.DENY, top(STOVE_RULES, 35, action, BOWL), action.name());
        }
    }

    @Test
    void decorSlotsRejectEveryAction() {
        for (var action : Action.values()) {
            assertEquals(Verdict.DENY, top(FURNACE_RULES, BenchSlots.STATUS, action, "carrot"), action.name());
            assertEquals(Verdict.DENY, top(FURNACE_RULES, BenchSlots.HELP, action, ""), action.name());
            assertEquals(Verdict.DENY, top(FURNACE_RULES, BenchSlots.PROGRESS.get(0), action, ""), action.name());
        }
    }

    @Test
    void numberKeysAndDoubleClickAndOtherGesturesAreBlockedOnEveryTopSlot() {
        for (int slot = 0; slot < BenchSlots.SIZE; slot++) {
            assertEquals(Verdict.DENY, top(FURNACE_RULES, slot, Action.OTHER, "carrot"), "OTHER " + slot);
            assertEquals(Verdict.DENY, top(FURNACE_RULES, slot, Action.COLLECT, "carrot"), "COLLECT " + slot);
        }
    }

    @Test
    void shiftClickFromMyInventoryIsRoutedByHandNeverByVanilla() {
        assertEquals(Verdict.SHIFT_IN, BenchClicks.click(FURNACE_RULES, Location.BOTTOM, 0, Action.SHIFT, ""));
    }

    @Test
    void doubleClickInMyInventoryIsBlockedBecauseItWouldPullFromTheBench() {
        assertEquals(Verdict.DENY, BenchClicks.click(FURNACE_RULES, Location.BOTTOM, 0, Action.COLLECT, "carrot"));
        assertEquals(Verdict.ALLOW, BenchClicks.click(FURNACE_RULES, Location.BOTTOM, 0, Action.PLACE, "carrot"));
        assertEquals(Verdict.ALLOW, BenchClicks.click(FURNACE_RULES, Location.BOTTOM, 0, Action.OTHER, ""));
    }

    @Test
    void clickingOutsideTheWindowJustDropsTheCursor() {
        assertEquals(Verdict.ALLOW, BenchClicks.click(FURNACE_RULES, Location.OUTSIDE, -1, Action.OTHER, "carrot"));
    }

    // ---- 드래그 ----

    @Test
    void dragMustCoverOnlySlotsThatAcceptTheItem() {
        assertTrue(BenchClicks.drag(FURNACE_RULES, List.of(10, 11), "carrot"));
        assertTrue(BenchClicks.drag(FURNACE_RULES, List.of(), "carrot"), "내 인벤토리 칸만 드래그");
        assertFalse(BenchClicks.drag(FURNACE_RULES, List.of(10, BenchSlots.FIRST_RESULT), "carrot"), "결과 칸에 걸침");
        assertFalse(BenchClicks.drag(FURNACE_RULES, List.of(10, BenchSlots.FUEL), "carrot"), "석탄 칸에 재료");
        assertFalse(BenchClicks.drag(FURNACE_RULES, List.of(BenchSlots.STATUS), "carrot"), "장식 칸에 걸침");
        assertFalse(BenchClicks.drag(FURNACE_RULES, List.of(10), "diamond"));
    }

    // ---- Shift 클릭으로 재료 칸에 넣기 ----

    @Test
    void shiftMergesIntoMatchingStacksBeforeUsingEmptySlots() {
        var cells = List.of(new Cell(10, true, false, 0), new Cell(11, false, true, 60), new Cell(12, false, false, 5));
        // 11번 칸은 같은 아이템 60개(최대 64): 먼저 4개를 채우고 나머지는 빈 10번 칸에
        assertEquals(List.of(new Move(11, 4), new Move(10, 6)), BenchClicks.shift(cells, 10, 64));
    }

    @Test
    void shiftNeverTouchesStacksOfADifferentItem() {
        var cells = List.of(new Cell(10, false, false, 5), new Cell(11, true, false, 0));
        assertEquals(List.of(new Move(11, 3)), BenchClicks.shift(cells, 3, 64));
    }

    @Test
    void shiftMovesOnlyWhatFits() {
        var cells = List.of(new Cell(10, false, true, 64), new Cell(11, false, true, 62));
        assertEquals(List.of(new Move(11, 2)), BenchClicks.shift(cells, 10, 64), "나머지 8개는 내 인벤토리에 남는다");
        assertEquals(List.of(), BenchClicks.shift(List.of(new Cell(10, false, true, 64)), 5, 64));
        assertEquals(List.of(), BenchClicks.shift(List.of(), 5, 64));
    }

    @Test
    void shiftSplitsAcrossEmptySlotsWhenTheStackExceedsMax() {
        var cells = List.of(new Cell(10, true, false, 0), new Cell(11, true, false, 0));
        assertEquals(List.of(new Move(10, 16), new Move(11, 4)), BenchClicks.shift(cells, 20, 16));
    }

    private static void assertArrayEquals(int[] expected, int[] actual) {
        org.junit.jupiter.api.Assertions.assertArrayEquals(expected, actual);
    }
}
