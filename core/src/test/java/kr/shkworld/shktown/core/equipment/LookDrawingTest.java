package kr.shkworld.shktown.core.equipment;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LookDrawingTest {
    @Test
    void layersKeepTheirPlaceWhenAPartIsEmpty() {
        assertEquals(Optional.of(List.of("", "glasses", "", "mask")),
                LookDrawing.FACE.layers(Map.of(EquipSlot.MOUTH, "mask", EquipSlot.EYES, "glasses")));
        var body = LookDrawing.BODY.layers(Map.of(EquipSlot.HANDS, "glove", EquipSlot.TOP, "shirt")).orElseThrow();
        assertEquals("shirt.-.-.glove.-.-", LookDrawing.fileName(body));
    }

    @Test
    void nothingToDraw() {
        assertEquals(Optional.empty(), LookDrawing.BODY.layers(Map.of(EquipSlot.HEAD, "hat")));
    }
}
