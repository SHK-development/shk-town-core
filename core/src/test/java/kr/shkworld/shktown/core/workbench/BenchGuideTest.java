package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 요리 조리대의 안내 줄: 필요한 재료를 어느 칸 위에 보이고 어느 칸을 모자란 칸으로 알리는가. */
class BenchGuideTest {
    private static final Recipe TOAST = toast();
    private static final BenchSlots.Rules RULES = BenchSlots.forRecipes(BenchSlots.Kind.FURNACE, List.of(TOAST), "coal", "bowl");

    private static Recipe toast() {
        var inputs = new LinkedHashMap<String, Integer>();
        inputs.put("bread", 1);
        inputs.put("egg", 2);
        inputs.put("coal", 1);
        return new Recipe("toast", "토스트", "cooking", 3, inputs, Map.of("toast", 1), 7, 70, 2, 1, List.of(), 0,
                Optional.empty(), true);
    }

    @Test
    void emptyBenchShowsNeedsInRecipeOrder() {
        assertEquals(Map.of(10, new BenchGuide.Need("bread", 1, true), 11, new BenchGuide.Need("egg", 2, true),
                BenchSlots.FUEL, new BenchGuide.Need("coal", 1, true)), BenchGuide.needs(RULES, TOAST, Map.of()));
    }

    @Test
    void needFollowsTheSlotThePlayerUsed() {
        var needs = BenchGuide.needs(RULES, TOAST, Map.of(10, new BenchGuide.Held("egg", 2)));

        assertEquals(new BenchGuide.Need("egg", 2, false), needs.get(10));
        assertEquals(new BenchGuide.Need("bread", 1, true), needs.get(11));
    }

    @Test
    void partlyPlacedIngredientIsLackingAndSplitStacksAreAddedUp() {
        assertEquals(true, BenchGuide.needs(RULES, TOAST, Map.of(10, new BenchGuide.Held("egg", 1))).get(10).lacking());

        var split = BenchGuide.needs(RULES, TOAST, Map.of(10, new BenchGuide.Held("egg", 1), 11, new BenchGuide.Held("egg", 1)));
        assertEquals(new BenchGuide.Need("egg", 2, false), split.get(10));
        assertEquals(null, split.get(11), "나눠 올린 둘째 칸에는 안내를 되풀이하지 않는다");
    }
}
