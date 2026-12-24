package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 요리 조리대 창의 배경 그림: 기구에 맞는 바탕을 고르고, 겹치는 그림마다 창 폭만큼 되돌아간다. */
class BenchArtTest {
    @Test
    void picksTheBaseForTheBench() {
        assertTrue(BenchArt.title(BenchSlots.plan(BenchSlots.Kind.FURNACE, 3, true), List.of(), 0, List.of()).contains("cooking_base_coal>"));
        assertTrue(BenchArt.title(BenchSlots.plan(BenchSlots.Kind.FURNACE, 3, false), List.of(), 0, List.of()).contains("cooking_base_blender>"));
        assertTrue(BenchArt.title(BenchSlots.plan(BenchSlots.Kind.ASSEMBLY, 2, false), List.of(), 0, List.of()).contains("cooking_base_stove>"));
    }

    @Test
    void overlaysEveryLayerAndEndsAtTheTitleText() {
        assertEquals("<shift:-8><image:shktown:gui/cooking_base_coal><shift:-177><image:shktown:gui/cooking_cell_10>"
                        + "<shift:-177><image:shktown:gui/cooking_short_16><shift:-177><image:shktown:gui/cooking_bar_7>"
                        + "<shift:-177><image:shktown:gui/cooking_done_34><shift:-169>",
                BenchArt.title(BenchSlots.plan(BenchSlots.Kind.FURNACE, 1, true), List.of(BenchSlots.FUEL), 7, List.of(34)));
    }

    @Test
    void idleBenchHasNoBar() {
        assertFalse(BenchArt.title(BenchSlots.plan(BenchSlots.Kind.FURNACE, 1, true), List.of(), 0, List.of()).contains("cooking_bar"));
    }
}
