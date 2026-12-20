package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 조리대의 레시피에서 재료 칸 수·석탄 칸·놓을 수 있는 재료를 정한다 (COOK-REQ-011·012). */
class BenchSlotsForRecipesTest {
    private static final String COAL = "coal";
    private static final String BOWL = "bowl";

    private static Recipe recipe(String id, Object... inputs) {
        var map = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < inputs.length; i += 2) {
            map.put((String) inputs[i], (Integer) inputs[i + 1]);
        }
        return new Recipe(id, id, "cooking", 3, map, Map.of("out_" + id, 1), 7, 70, 2, 1, List.of(), 0, Optional.empty(), true);
    }

    @Test
    void furnaceNeedsAsManyIngredientSlotsAsTheLargestRecipeAndACoalSlot() {
        var rules = BenchSlots.forRecipes(BenchSlots.Kind.FURNACE,
                List.of(recipe("a", "corn", 1, COAL, 1), recipe("b", "tomato", 2, "water", 1, "salt", 1, COAL, 1)), COAL, BOWL);
        assertEquals(3, rules.slots().ingredients().size(), "석탄은 재료 칸 수에 세지 않는다");
        assertTrue(rules.slots().hasFuel());
        assertEquals(BenchSlots.Role.COAL, rules.slots().role(BenchSlots.FUEL));
        assertTrue(rules.accepts(BenchSlots.FIRST_INGREDIENT, "corn"));
        assertFalse(rules.accepts(BenchSlots.FIRST_INGREDIENT, COAL), "석탄은 재료 칸에 놓을 수 없다");
        assertTrue(rules.accepts(BenchSlots.FUEL, COAL));
        assertFalse(rules.accepts(BenchSlots.FUEL, "corn"), "석탄 칸에는 석탄만");
        assertFalse(rules.accepts(BenchSlots.FIRST_INGREDIENT, "rock"), "레시피에 없는 재료는 놓을 수 없다");
        assertEquals(List.of(BenchSlots.FUEL), rules.slotsAccepting(COAL));
    }

    @Test
    void furnaceWithoutCoalRecipesHasNoCoalSlot() {
        var rules = BenchSlots.forRecipes(BenchSlots.Kind.FURNACE, List.of(recipe("juice", "apple", 2)), COAL, BOWL);
        assertFalse(rules.slots().hasFuel());
        assertEquals(BenchSlots.Role.NONE, rules.slots().role(BenchSlots.FUEL));
        assertFalse(rules.accepts(BenchSlots.FUEL, COAL));
        assertEquals(1, rules.slots().results().size());
    }

    @Test
    void assemblyHasABowlSlotAndTwoResultSlots() {
        var rules = BenchSlots.forRecipes(BenchSlots.Kind.ASSEMBLY,
                List.of(recipe("set", "rice", 1, "soup", 1, "side", 1, BOWL, 1)), COAL, BOWL);
        assertEquals(3, rules.slots().ingredients().size(), "그릇은 재료 칸 수에 세지 않는다");
        assertEquals(BenchSlots.Role.BOWL, rules.slots().role(BenchSlots.FUEL));
        assertTrue(rules.accepts(BenchSlots.FUEL, BOWL));
        assertFalse(rules.accepts(BenchSlots.FIRST_INGREDIENT, BOWL), "그릇은 그릇 칸에만");
        assertFalse(rules.accepts(BenchSlots.FUEL, "rice"));
        assertEquals(2, rules.slots().results().size());
        assertEquals(List.of(BenchSlots.FUEL), rules.slotsAccepting(BOWL));
    }

    @Test
    void inputSlotsAreIngredientsThenFuelAndNeverResults() {
        var slots = BenchSlots.forRecipes(BenchSlots.Kind.FURNACE, List.of(recipe("a", "x", 1, "y", 1, COAL, 1)), COAL, BOWL)
                .slots();
        assertEquals(List.of(10, 11, 16), java.util.Arrays.stream(slots.inputSlots()).boxed().toList());
        for (int result : slots.resultSlots()) {
            assertEquals(BenchSlots.Role.RESULT, slots.role(result));
            assertFalse(java.util.Arrays.stream(slots.inputSlots()).anyMatch(slot -> slot == result));
        }
    }

    @Test
    void rejectsNoRecipesAndTooManyKinds() {
        assertThrows(IllegalArgumentException.class, () -> BenchSlots.forRecipes(BenchSlots.Kind.FURNACE, List.of(), COAL, BOWL));
        assertThrows(IllegalArgumentException.class, () -> BenchSlots.forRecipes(BenchSlots.Kind.FURNACE,
                List.of(recipe("big", "a", 1, "b", 1, "c", 1, "d", 1, "e", 1, "f", 1)), COAL, BOWL));
    }
}
