package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeMatchTest {
    private static Recipe recipe(String id, Map<String, Integer> inputs, boolean enabled) {
        return new Recipe(id, id, "cooking", 1, inputs, Map.of("out_" + id, 1), 7, 70, 2, 1, List.of(), 0,
                Optional.empty(), enabled);
    }

    private static final Recipe GRILLED_CARROT = recipe("grilled_carrot", Map.of("carrot", 1, "coal", 1), true);
    private static final Recipe SOUP_SMALL = recipe("soup_small", Map.of("tomato", 2, "water", 1), true);
    private static final Recipe SOUP_BIG = recipe("soup_big", Map.of("tomato", 4, "water", 2), true);
    private static final Recipe OFF = recipe("off", Map.of("corn", 1), false);
    private static final List<Recipe> ALL = List.of(GRILLED_CARROT, SOUP_SMALL, SOUP_BIG, OFF);

    private static String match(Map<String, Integer> provided) {
        return RecipeMatch.match(ALL, provided, r -> true).map(Recipe::id).orElse("-");
    }

    @Test
    void sameKindsAndEnoughAmountMatches() {
        assertEquals("grilled_carrot", match(Map.of("carrot", 1, "coal", 1)));
        assertEquals("grilled_carrot", match(Map.of("carrot", 5, "coal", 3))); // 남는 수량은 다음 회차
    }

    @Test
    void extraOrMissingKindDoesNotMatch() {
        assertEquals("-", match(Map.of("carrot", 1)));
        assertEquals("-", match(Map.of("carrot", 1, "coal", 1, "tomato", 1)));
        assertEquals("-", match(Map.of()));
        assertEquals("grilled_carrot", match(Map.of("carrot", 1, "coal", 1, "x", 0))); // 0개는 없는 것으로 본다
    }

    @Test
    void notEnoughAmountDoesNotMatch() {
        assertEquals("-", match(Map.of("tomato", 1, "water", 1)));
    }

    @Test
    void largerRoundWinsWhenBothFit() {
        assertEquals("soup_small", match(Map.of("tomato", 3, "water", 1)));
        assertEquals("soup_big", match(Map.of("tomato", 4, "water", 2)));
    }

    @Test
    void unlockedRecipeIsPreferredOverLockedOne() {
        var picked = RecipeMatch.match(ALL, Map.of("tomato", 4, "water", 2), r -> r != SOUP_BIG);
        assertEquals("soup_small", picked.orElseThrow().id());
        var onlyLocked = RecipeMatch.match(List.of(SOUP_BIG), Map.of("tomato", 4, "water", 2), r -> false);
        assertTrue(onlyLocked.isPresent(), "잠긴 레시피도 돌려줘 호출자가 잠김을 안내한다");
    }

    @Test
    void disabledRecipeNeverMatches() {
        assertEquals("-", match(Map.of("corn", 1)));
    }
}
