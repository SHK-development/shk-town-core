package kr.shkworld.shktown.core.mapsetup;

import kr.shkworld.shktown.core.mapsetup.MapSnippets.Block;
import kr.shkworld.shktown.core.mapsetup.MapSnippets.Spot;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MapSnippetsTest {
    @Test
    void zoneNormalizesCornersSoMinIsNeverAboveMax() {
        var text = MapSnippets.zone("world", new Block(10, 70, -5), new Block(-3, 64, 20));

        assertEquals("zone:\n  world: 'world'\n  min: [-3, 64, -5]\n  max: [10, 70, 20]", text);
    }

    @Test
    void plotAndPenMatchTheConfigExamples() {
        assertEquals("- {id: A1, x: 100, y: 64, z: 200}", MapSnippets.plot("A1", new Block(100, 64, 200)));
        assertEquals("- {id: chicken-1, animal: chicken, world: world, spawn: [100, 64, 200], spread: 4, "
                        + "entry: [98, 64, 200, -90], exit: [80, 64, 200, 0]}",
                MapSnippets.pen("chicken-1", "chicken", "world", new Block(100, 64, 200), 4,
                        new Spot(98, 64, 200, -90), new Spot(80, 64, 200, 0)));
    }

    @Test
    void rejectsValuesThatCouldBreakTheYaml() {
        var b = new Block(0, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> MapSnippets.plot("A1}\nx", b));
        assertThrows(IllegalArgumentException.class, () -> MapSnippets.zone("w'orld", b, b));
        assertThrows(IllegalArgumentException.class, () -> MapSnippets.zone("a\nb", b, b));
        assertThrows(IllegalArgumentException.class,
                () -> MapSnippets.pen("p", "dragon", "world", b, 3, new Spot(0, 0, 0, 0), new Spot(0, 0, 0, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> MapSnippets.pen("p", "pig", "world", b, 17, new Spot(0, 0, 0, 0), new Spot(0, 0, 0, 0)));
    }
}
