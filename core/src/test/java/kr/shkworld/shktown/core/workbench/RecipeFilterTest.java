package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeFilterTest {
    private static Recipe recipe(String id, int unlockRank, Map<String, Integer> inputs) {
        return new Recipe(id, id, "smelting", unlockRank, inputs, Map.of("out_" + id, 1), 5, 100, 0, 0, List.of(), 0,
                Optional.empty(), true);
    }

    private static final Recipe A = recipe("a", 5, Map.of("coal", 2, "ore", 1));
    private static final Recipe B = recipe("b", 5, Map.of("coal", 1));
    private static final Recipe C = recipe("c", 1, Map.of("coal", 1));
    private static final List<Recipe> ALL = List.of(A, B, C);

    private static List<String> ids(List<Recipe> recipes) {
        return recipes.stream().map(Recipe::id).toList();
    }

    @Test
    void allKeepsRegistrationOrder() {
        assertEquals(List.of("a", "b", "c"),
                ids(RecipeFilter.ALL.apply(ALL, List.of("c"), r -> false, id -> 0)));
    }

    @Test
    void favoritesFollowUserOrderAndSkipUnknownIds() {
        var result = RecipeFilter.FAVORITES.apply(ALL, List.of("c", "gone", "a"), r -> false, id -> 0);

        assertEquals(List.of("c", "a"), ids(result));
    }

    @Test
    void craftableNeedsBothQualificationAndMaterials() {
        // 자격은 등급 번호 5 이하(c 제외)이고, 재료는 coal 1개뿐이다 → a(ore 부족)·c(자격 없음)는 제외된다.
        var result = RecipeFilter.CRAFTABLE.apply(ALL, List.of(), r -> r.unlockRank() >= 5,
                id -> id.equals("coal") ? 1 : 0);

        assertEquals(List.of("b"), ids(result));
    }

    @Test
    void materialsAreCheckedPerInputAtExactBoundary() {
        assertTrue(RecipeFilter.hasMaterials(A, id -> id.equals("coal") ? 2 : 1));
        assertFalse(RecipeFilter.hasMaterials(A, id -> id.equals("coal") ? 1 : 1));
    }
}
