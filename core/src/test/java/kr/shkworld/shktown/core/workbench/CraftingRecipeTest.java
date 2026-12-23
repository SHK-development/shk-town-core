package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

/** 제작 레시피 옵션: 망치(CRAFT-REQ-010), 실패 시 재료 개당 30% 파괴(CRAFT-REQ-009), 도면 필드 검증. */
class CraftingRecipeTest {
    private static Recipe axe(Optional<Recipe.Hammer> hammer, Optional<String> blueprint, double unitDestroy) {
        // 재료 순서가 난수 배정 순서다. Map.of는 실행마다 순서가 달라 LinkedHashMap으로 고정한다 (QA C-6).
        var inputs = new LinkedHashMap<String, Integer>();
        inputs.put("lumber", 4);
        inputs.put("iron", 3);
        return new Recipe("axe_e", "E급 도끼", "crafting", 5, inputs, Map.of("axe", 1), 7.5, 80,
                3, 0, List.of(), 0, Optional.empty(), true, List.of(), unitDestroy, hammer, blueprint);
    }

    private static RandomGenerator fixed(double... values) {
        var queue = new ArrayList<Double>();
        Arrays.stream(values).forEach(queue::add);
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }

            @Override
            public double nextDouble() {
                return queue.removeFirst();
            }
        };
    }

    @Test
    void recipeWithoutHammerNeverConsumesOne() {
        var plain = axe(Optional.empty(), Optional.empty(), 30);
        assertFalse(CraftRoll.hammerConsumed(plain, true, 0, fixed()));
        assertFalse(CraftRoll.hammerConsumed(plain, false, 0, fixed(0.0)));
    }

    @Test
    void hammerIsAlwaysConsumedOnSuccessWithoutRolling() {
        var recipe = axe(Optional.of(new Recipe.Hammer("hammer_e", 30)), Optional.empty(), 30);
        assertTrue(CraftRoll.hammerConsumed(recipe, true, 0, fixed()), "성공에는 난수를 쓰지 않는다");
    }

    @Test
    void hammerOnFailureIsConsumedOnlyInsideTheChance() {
        var recipe = axe(Optional.of(new Recipe.Hammer("hammer_e", 30)), Optional.empty(), 30);
        assertTrue(CraftRoll.hammerConsumed(recipe, false, 0, fixed(0.29)));
        assertFalse(CraftRoll.hammerConsumed(recipe, false, 0, fixed(0.30)), "30% 경계 밖은 보존");
        assertFalse(CraftRoll.hammerConsumed(recipe, false, 0, fixed(0.99)));
        assertFalse(CraftRoll.hammerConsumed(recipe, false, 5, fixed(0.25)), "망치 파괴 감소 5%p: 30% → 25%");
        assertTrue(CraftRoll.hammerConsumed(recipe, true, 100, fixed()), "성공하면 버프와 관계없이 쓴다");
    }

    @Test
    void averageHammerLossOnFailureIsThirtyPercent() {
        var recipe = axe(Optional.of(new Recipe.Hammer("hammer_e", 30)), Optional.empty(), 30);
        var random = new SplittableRandom(5);
        int lost = 0;
        for (int i = 0; i < 20_000; i++) {
            if (CraftRoll.hammerConsumed(recipe, false, 0, random)) {
                lost++;
            }
        }
        assertEquals(0.30, lost / 20_000.0, 0.015);
    }

    @Test
    void failureDestroysEachInputUnitAtThirtyPercent() {
        var recipe = axe(Optional.empty(), Optional.empty(), 30);
        // 실패 판정(0.95 > 80%), 이어서 재료 7개(목재 4, 철 3)를 순서대로: 0.1 0.5 0.29 0.9 | 0.3 0.05 0.31
        var outcome = CraftRoll.roll(recipe, 80, fixed(0.95, 0.1, 0.5, 0.29, 0.9, 0.3, 0.05, 0.31));
        var failure = assertInstanceOf(CraftRoll.Outcome.Failure.class, outcome);
        assertEquals(Map.of("lumber", 2, "iron", 1), failure.destroy());
    }

    @Test
    void hammerAndBlueprintCoexistWithUnitDestroy() {
        var recipe = axe(Optional.of(new Recipe.Hammer("hammer_e", 30)), Optional.of("blueprint_axe_e"), 30);
        assertEquals("blueprint_axe_e", recipe.blueprint().orElseThrow());
        assertEquals("hammer_e", recipe.hammer().orElseThrow().item());
    }

    @Test
    void olderOverloadsKeepNoHammerNoBlueprint() {
        var recipe = new Recipe("a", "a", "woodworking", 5, Map.of("x", 1), Map.of("y", 1), 5, 70, 2, 0, List.of(), 0,
                Optional.empty(), true);
        assertTrue(recipe.hammer().isEmpty());
        assertTrue(recipe.blueprint().isEmpty());
    }

    @Test
    void invalidCombinationsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Recipe.Hammer("h", 101));
        assertThrows(IllegalArgumentException.class, () -> new Recipe.Hammer(" ", 30));
        assertThrows(IllegalArgumentException.class, () -> axe(Optional.empty(), Optional.of(" "), 30));
        assertThrows(IllegalArgumentException.class, () -> new Recipe("a", "a", "crafting", 5, Map.of("x", 1),
                Map.of("y", 1), 5, 70, 2, 0, List.of(), 0, Optional.of(new Recipe.ToolUse("t", 1)), true, List.of(), 0,
                Optional.of(new Recipe.Hammer("h", 30)), Optional.empty()), "망치와 도구 내구도는 함께 못 쓴다");
        assertThrows(IllegalArgumentException.class, () -> new Recipe("a", "a", "recycling", 5, Map.of("x", 1),
                Map.of(), 5, 70, 2, 0, List.of(), 0, Optional.empty(), true, List.of(new Recipe.Reward("z", 50, 1)), 0,
                Optional.empty(), Optional.of("bp")), "보상표에는 도면을 쓰지 않는다");
    }

    @Test
    void keepingMaterialsIsRolledPerUnit() {
        var inputs = Map.of("a", 4, "b", 1);
        assertEquals(inputs, CraftRoll.consumed(inputs, 0, fixed()), "버프가 없으면 난수를 쓰지 않고 모두 쓴다");
        assertEquals(Map.of(), CraftRoll.consumed(inputs, 100, new java.util.Random(1)), "100%면 모두 남는다");
        var used = CraftRoll.consumed(Map.of("a", 10_000), 25, new java.util.Random(1)).get("a");
        assertEquals(7_500, used, 200, "낱개마다 25%씩 남는다");
    }
}
