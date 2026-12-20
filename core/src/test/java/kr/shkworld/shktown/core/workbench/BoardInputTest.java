package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static kr.shkworld.shktown.core.workbench.BoardInput.Verdict.ACCEPT;
import static kr.shkworld.shktown.core.workbench.BoardInput.Verdict.NOT_INGREDIENT;
import static kr.shkworld.shktown.core.workbench.BoardInput.Verdict.NO_COMBINATION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 도마·믹싱볼 우클릭 투입의 순수 규칙 (COOK-REQ-010): 투입 허용 판정, 투입 상태 판단, 클릭 조리 흐름. */
class BoardInputTest {
    private static Recipe recipe(String id, Map<String, Integer> inputs, boolean enabled) {
        return new Recipe(id, id, "cooking", 1, inputs, Map.of("out_" + id, 1), 7, 70, 2, 1, List.of(), 0,
                Optional.empty(), enabled);
    }

    private static final Recipe SLICED = recipe("sliced_carrot", Map.of("carrot", 1), true);
    private static final Recipe SALAD = recipe("salad", Map.of("carrot", 2, "potato", 1), true);
    private static final Recipe DOUGH = recipe("dough", Map.of("flour", 2, "water", 1), true);
    private static final Recipe OFF = recipe("off", Map.of("corn", 1), false);
    private static final List<Recipe> ALL = List.of(SLICED, SALAD, DOUGH, OFF);

    @Test
    void ingredientOfSomeRecipeIsAccepted() {
        assertEquals(ACCEPT, BoardInput.check(ALL, Set.of(), "carrot"));
        assertEquals(ACCEPT, BoardInput.check(ALL, Set.of("carrot"), "potato"), "함께 쓰는 레시피(샐러드)가 있다");
        assertEquals(ACCEPT, BoardInput.check(ALL, Set.of("carrot"), "carrot"), "같은 재료를 더 넣는 것은 항상 된다");
    }

    @Test
    void itemThatIsNoIngredientIsRejected() {
        assertEquals(NOT_INGREDIENT, BoardInput.check(ALL, Set.of(), "diamond"));
        assertEquals(NOT_INGREDIENT, BoardInput.check(ALL, Set.of(), ""), "CraftEngine 아이템이 아니면 재료가 아니다");
        assertEquals(NOT_INGREDIENT, BoardInput.check(ALL, Set.of(), null));
        assertEquals(NOT_INGREDIENT, BoardInput.check(ALL, Set.of(), "corn"), "꺼진 레시피의 재료는 재료가 아니다");
    }

    @Test
    void ingredientThatNoRecipeCombinesWithPlacedOnesIsRejected() {
        assertEquals(NO_COMBINATION, BoardInput.check(ALL, Set.of("carrot"), "flour"));
        assertEquals(NO_COMBINATION, BoardInput.check(ALL, Set.of("flour", "water"), "potato"));
    }

    @Test
    void assessFollowsInsertionStep() {
        assertInstanceOf(BoardInput.Assessment.Empty.class, BoardInput.assess(ALL, Map.of(), r -> true));
        assertInstanceOf(BoardInput.Assessment.Empty.class, BoardInput.assess(ALL, Map.of("carrot", 0), r -> true));

        // 당근 1개: 썬 당근을 만들 수 있다
        var one = BoardInput.assess(ALL, Map.of("carrot", 1), r -> true);
        assertEquals(SLICED, assertInstanceOf(BoardInput.Assessment.Ready.class, one).recipe());

        // 당근 2개와 감자 1개: 샐러드 (넘치는 수량이 아니라 종류가 같은 레시피)
        var salad = BoardInput.assess(ALL, Map.of("carrot", 2, "potato", 1), r -> true);
        assertEquals(SALAD, assertInstanceOf(BoardInput.Assessment.Ready.class, salad).recipe());
    }

    @Test
    void assessAsksForMoreWhenAmountOrKindIsShort() {
        // 감자만: 샐러드에 당근이 더 필요하다
        var potato = assertInstanceOf(BoardInput.Assessment.NeedsMore.class,
                BoardInput.assess(ALL, Map.of("potato", 1), r -> true));
        assertEquals(List.of(SALAD), potato.candidates());
        // 당근 1개 + 감자 1개: 종류는 샐러드와 같지만 당근 수량이 모자란다
        var short1 = assertInstanceOf(BoardInput.Assessment.NeedsMore.class,
                BoardInput.assess(ALL, Map.of("carrot", 1, "potato", 1), r -> true));
        assertEquals(List.of(SALAD), short1.candidates());
    }

    @Test
    void assessReportsNoRecipeAndLocked() {
        assertInstanceOf(BoardInput.Assessment.NoRecipe.class,
                BoardInput.assess(ALL, Map.of("carrot", 1, "flour", 2), r -> true));
        var locked = assertInstanceOf(BoardInput.Assessment.Locked.class,
                BoardInput.assess(ALL, Map.of("flour", 2, "water", 1), r -> r != DOUGH));
        assertEquals(DOUGH, locked.recipe());
    }

    @Test
    void unlockedCandidatesComeFirst() {
        var more = assertInstanceOf(BoardInput.Assessment.NeedsMore.class,
                BoardInput.assess(List.of(SALAD, recipe("stew", Map.of("carrot", 3, "potato", 1), true)),
                        Map.of("potato", 1), r -> r.id().equals("stew")));
        assertEquals("stew", more.candidates().get(0).id());
        assertEquals("salad", more.candidates().get(1).id());
    }

    @Test
    void missingListsOnlyWhatIsShort() {
        assertEquals(Map.of("carrot", 1, "potato", 1), BoardInput.missing(SALAD, Map.of("carrot", 1)));
        assertEquals(Map.of("potato", 1), BoardInput.missing(SALAD, Map.of("carrot", 5)));
        assertTrue(BoardInput.missing(SALAD, Map.of("carrot", 2, "potato", 1)).isEmpty());
    }

    /**
     * 투입 → 레시피 확정 → 좌클릭 5번 → 판정 한 번 → 횟수 0 → 재료 부족이면 횟수 불변. 엔진이 쓰는 순서를 순수 규칙으로 따라간다
     * (재료 차감은 판정 순간 한 번이라 {@code provided}를 줄이는 것으로 표현).
     */
    @Test
    void roundCompletesOnFifthClickAndShortageKeepsCount() {
        var provided = new java.util.HashMap<>(Map.of("carrot", 2, "potato", 1));
        var counter = new ClickCounter(5, 0);
        long tick = 0;
        for (int i = 1; i <= 4; i++) {
            assertEquals(ClickCounter.Result.COUNTED, counter.click(++tick, ready(provided)));
        }
        // 재료가 모자라진 클릭 (예: 투입물 회수): 세지 않고 횟수도 그대로
        provided.put("potato", 0);
        assertEquals(ClickCounter.Result.BLOCKED, counter.click(++tick, ready(provided)));
        assertEquals(4, counter.count());
        provided.put("potato", 1);
        assertEquals(ClickCounter.Result.COMPLETE, counter.click(++tick, ready(provided)));
        assertEquals(0, counter.count());
        // 판정 순간에 한 번 차감
        provided.put("carrot", provided.get("carrot") - 2);
        provided.put("potato", provided.get("potato") - 1);
        assertTrue(provided.values().stream().allMatch(v -> v == 0));
        assertEquals(ClickCounter.Result.BLOCKED, counter.click(++tick, ready(provided)), "재료가 없으면 새 회차가 시작되지 않는다");
        assertEquals(1, counter.completed());
    }

    private static boolean ready(Map<String, Integer> provided) {
        // 엔진은 확정한 레시피(샐러드)의 재료가 갖춰졌는지로 클릭을 센다
        return SALAD.inputs().entrySet().stream().allMatch(e -> provided.getOrDefault(e.getKey(), 0) >= e.getValue());
    }
}
