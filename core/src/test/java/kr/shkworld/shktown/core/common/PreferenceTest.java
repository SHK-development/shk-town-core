package kr.shkworld.shktown.core.common;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreferenceTest {
    @Test
    void 저장값이_없거나_모르는_값이면_기본값() {
        for (var preference : Preference.values()) {
            assertEquals(preference.defaultOn(), preference.parse(null));
            assertEquals(preference.defaultOn(), preference.parse(""));
            assertEquals(preference.defaultOn(), preference.parse("maybe"));
        }
    }

    @Test
    void true와_false만_저장값으로_읽는다() {
        for (var preference : Preference.values()) {
            assertTrue(preference.parse("true"));
            assertFalse(preference.parse("false"));
        }
    }

    @Test
    void 모든_항목은_기본이_켜짐이고_키와_이름이_겹치지_않는다() {
        var all = Preference.values();
        assertTrue(Arrays.stream(all).allMatch(Preference::defaultOn));
        assertEquals(all.length, Arrays.stream(all).map(Preference::key).distinct().count());
        assertEquals(all.length, Arrays.stream(all).map(Preference::placeholder).distinct().count());
    }

    @Test
    void 기존_설정_키와_충돌하지_않는다() {
        var reserved = java.util.Set.of("ui.font", "farming.protect-unripe");
        for (var preference : Preference.values()) {
            assertFalse(reserved.contains(preference.key()));
        }
    }

    @Test
    void 이름으로_찾는다() {
        assertEquals(Preference.SFX, Preference.byPlaceholder("sfx").orElseThrow());
        assertTrue(Preference.byPlaceholder("nope").isEmpty());
    }

    @Test
    void 기본_구현은_기본값을_돌려준다() {
        assertTrue(Preferences.DEFAULTS.enabled(UUID.randomUUID(), Preference.HUD));
    }
}
