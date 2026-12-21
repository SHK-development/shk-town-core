package kr.shkworld.shktown.core.pawn;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 전당포 화면 설정: 기본은 상자 화면, 잘못된 값은 기본값으로 바꾸고 경고만 한다 (전당포를 막지 않는다). */
class PawnScreenSettingsTest {
    @Test
    void defaultsToTheChestScreen() {
        var warnings = new ArrayList<String>();
        var settings = PawnScreenSettings.parse("chest", "shk-pawnshop", 600, 8, warnings::add);
        assertFalse(settings.glyphwork());
        assertEquals(PawnScreenSettings.DEFAULTS, settings);
        assertTrue(warnings.isEmpty());
    }

    @Test
    void glyphworkIsCaseInsensitiveAndKeepsTheLimits() {
        var settings = PawnScreenSettings.parse("Glyphwork", " my-menu ", 120, 5.5, message -> { });
        assertTrue(settings.glyphwork());
        assertEquals("my-menu", settings.menu());
        assertEquals(120, settings.sessionSeconds());
        assertEquals(5.5, settings.radius());
    }

    @Test
    void invalidValuesFallBackWithWarnings() {
        var warnings = new ArrayList<String>();
        var settings = PawnScreenSettings.parse("hologram", "", 1, 0, warnings::add);
        assertEquals(PawnScreenSettings.DEFAULTS, settings);
        assertEquals(4, warnings.size());
    }
}
