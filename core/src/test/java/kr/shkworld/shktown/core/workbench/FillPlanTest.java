package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FillPlanTest {
    private static final Map<String, Integer> STEW = Map.of("carrot", 2, "coal", 1);

    @Test
    void putsOneSetAndAddsAnotherEachTime() {
        var bag = Map.of("carrot", 10, "coal", 3);
        assertEquals(Map.of("carrot", 2, "coal", 1), FillPlan.plan(STEW, Map.of(), bag, false));
        assertEquals(Map.of("carrot", 2, "coal", 1), FillPlan.plan(STEW, Map.of("carrot", 2, "coal", 1), bag, false));
    }

    @Test
    void completesWhatIsAlreadyPlaced() {
        assertEquals(Map.of("coal", 1), FillPlan.plan(STEW, Map.of("carrot", 3), Map.of("carrot", 5, "coal", 5), false));
    }

    @Test
    void allPutsEverythingThatCanBeUsed() {
        assertEquals(Map.of("carrot", 6, "coal", 3), FillPlan.plan(STEW, Map.of(), Map.of("carrot", 10, "coal", 3), true));
    }

    @Test
    void putsWhatThereIsOnlyWhileNoSetIsReady() {
        assertEquals(Map.of("carrot", 2), FillPlan.plan(STEW, Map.of(), Map.of("carrot", 9), false));
        assertEquals(Map.of("carrot", 1), FillPlan.plan(STEW, Map.of(), Map.of("carrot", 1), true));
        assertEquals(Map.of(), FillPlan.plan(STEW, Map.of("carrot", 2, "coal", 1), Map.of("carrot", 9), false));
        assertEquals(Map.of(), FillPlan.plan(STEW, Map.of(), Map.of("stick", 9), false));
    }
}
