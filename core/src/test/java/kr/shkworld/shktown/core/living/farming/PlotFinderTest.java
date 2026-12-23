package kr.shkworld.shktown.core.living.farming;

import kr.shkworld.shktown.core.living.farming.FarmingRules.Plot;
import kr.shkworld.shktown.core.living.farming.PlotFinder.At;
import kr.shkworld.shktown.core.living.farming.PlotFinder.Cell;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 맵에 지어진 밭만 찾고, 추측이 필요한 곳은 넣지 않으며, 이미 있는 밭의 ID가 바뀌지 않는지. */
class PlotFinderTest {
    private static final FarmingRules.Zone ZONE = new FarmingRules.Zone("w", 0, 60, 0, 100, 70, 100);
    private final Map<At, Cell> cells = new HashMap<>();

    private void soil(int x, int z, int width, int depth) {
        for (int dx = 0; dx < width; dx++) {
            for (int dz = 0; dz < depth; dz++) {
                cells.put(new At(x + dx, 64, z + dz), Cell.SOIL);
            }
        }
    }

    private void plot(int x, int z) {
        soil(x, z, 5, 5);
        cells.put(new At(x + 2, 64, z + 2), Cell.WATER);
    }

    private PlotFinder.Result find(Plot... existing) {
        return PlotFinder.find(cells, ZONE, List.of(existing), List.of());
    }

    @Test
    void findsPlotsInRowOrderAndSkipsUsedIds() {
        plot(10, 10);
        plot(16, 10);
        plot(10, 20);
        var result = find(new Plot("F1", "w", 10, 64, 20));
        assertEquals(List.of(new Plot("F2", "w", 10, 64, 10), new Plot("F3", "w", 16, 64, 10)), result.added());
        assertEquals(1, result.matched());
        assertTrue(result.near().isEmpty() && result.ambiguous().isEmpty());
    }

    @Test
    void runningAgainAddsNothing() {
        plot(10, 10);
        plot(16, 10);
        var again = find(find().added().toArray(Plot[]::new));
        assertTrue(again.added().isEmpty() && again.near().isEmpty());
        assertEquals(2, again.matched());
    }

    @Test
    void touchingPlotsAreSeparatedByTheirWater() {
        plot(10, 10);
        plot(15, 10);
        assertEquals(List.of(10, 15), find().added().stream().map(Plot::x).toList());
    }

    @Test
    void aPlotWithoutWaterCountsButAWideFieldIsNotGuessed() {
        soil(10, 10, 5, 5);
        soil(30, 30, 10, 5);
        var result = find();
        assertEquals(List.of(new Plot("F1", "w", 10, 64, 10)), result.added());
        assertEquals(List.of(new At(30, 64, 30)), result.ambiguous());
        assertTrue(result.near().isEmpty());
    }

    @Test
    void aWoodenCornerIsReportedOnceAsNear() {
        plot(10, 10);
        cells.remove(new At(14, 64, 14));
        plot(16, 10);
        var result = find();
        assertEquals(List.of(16), result.added().stream().map(Plot::x).toList());
        assertEquals(List.of(new At(10, 64, 10)), result.near());
    }

    @Test
    void waterOutsideTheCentreIsNotSoil() {
        plot(10, 10);
        cells.put(new At(10, 64, 10), Cell.WATER);
        assertTrue(find().added().isEmpty());
        assertEquals(List.of(new At(10, 64, 10)), find().near());
    }

    @Test
    void smallPatchesAndPlotsAcrossTheZoneEdgeAreIgnored() {
        soil(10, 10, 3, 5);
        plot(98, 40);
        var result = find();
        assertTrue(result.added().isEmpty() && result.near().isEmpty() && result.ambiguous().isEmpty());
    }

    @Test
    void appendsAfterTheListAndKeepsEverythingElse() {
        var plots = List.of(new Plot("F1", "w", 1, 64, 2));
        assertEquals("a: 1 # x\r\nplots:\r\n  - {id: F1, x: 1, y: 64, z: 2}\r\n\r\n# 다음\r\nb: 2\r\n",
                append("a: 1 # x\r\nplots: []\r\n\r\n# 다음\r\nb: 2\r\n", plots));
        assertEquals("plots: # 밭\n# 첫 줄\n- {id: A1, x: 9, y: 64, z: 9} # 주인 있음\n- {id: F1, x: 1, y: 64, z: 2}\n\n# 다음\nb: 2",
                append("plots: # 밭\n# 첫 줄\n- {id: A1, x: 9, y: 64, z: 9} # 주인 있음\n\n# 다음\nb: 2", plots));
        assertEquals("plots:\n  - id: A1\n    x: 9\n  - {id: F1, x: 1, y: 64, z: 2}",
                append("plots:\n  - id: A1\n    x: 9", plots));
        assertThrows(IllegalArgumentException.class, () -> append("plots: [{id: A1}]", plots));
        assertThrows(IllegalArgumentException.class, () -> append("b: 2", plots));
    }

    /** 구역 밖에 남은 밭을 뺀다. 다른 밭의 줄과 주석은 그대로다. */
    @Test
    void dropsOnlyTheNamedPlots() {
        var text = "zone: {ref: z}\nplots: # 밭\n  # 옛 밭\n  - {id: A1, x: 1, y: 64, z: 2} # A2 옆\n  - x: 9\n    id: 'A2'\n"
                + "  - {x: 3, id: A12, y: 64, z: 9}\nb: 2";
        assertEquals("zone: {ref: z}\nplots: # 밭\n  # 옛 밭\n  - {x: 3, id: A12, y: 64, z: 9}\n  - {id: F1, x: 1, y: 64, z: 2}\nb: 2",
                PlotFileEdit.change(text, List.of("A1", "A2"), List.of(new Plot("F1", "w", 1, 64, 2))));
        assertEquals("zone: {ref: z}\nplots: [] # 밭\n  # 옛 밭\nb: 2", PlotFileEdit.change(text, List.of("A1", "A2", "A12"), List.of()));
    }

    /** 주인 기록이 남은 ID를 새 밭에 붙이면 그 밭이 옛 주인 것이 된다. */
    @Test
    void skipsReservedIds() {
        plot(10, 10);
        var added = PlotFinder.find(cells, ZONE, List.of(), List.of("f1", "F2")).added();
        assertEquals(List.of("F3"), added.stream().map(Plot::id).toList());
    }

    private static String append(String text, List<Plot> plots) {
        return PlotFileEdit.change(text, List.of(), plots);
    }
}
