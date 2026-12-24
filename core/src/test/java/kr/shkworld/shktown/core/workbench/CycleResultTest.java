package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CycleResultTest {
    @Test
    void failureSplitsLostAndKept() {
        var result = CycleResult.failed(Map.of("ore", 3, "coal", 1), Map.of("ore", 2));
        assertEquals(Map.of("ore", 2), result.lost());
        assertEquals(Map.of("ore", 1, "coal", 1), result.kept());
        assertEquals(Map.of("ore", 2, "hammer", 1), result.alsoLost("hammer", 1).lost());
        assertEquals(java.util.List.of("blueprint", "ore", "hammer"),
                java.util.List.copyOf(result.alsoLost("hammer", 1).blueprintLost("blueprint").lost().keySet()));
    }
}
