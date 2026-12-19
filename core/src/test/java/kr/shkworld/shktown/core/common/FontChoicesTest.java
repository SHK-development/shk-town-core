package kr.shkworld.shktown.core.common;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FontChoicesTest {
    private final FontChoices choices = new FontChoices(List.of("vanilla", "galmuri"), "vanilla");

    @Test
    void 저장값이_없거나_모르는_값이면_기본_글꼴() {
        assertEquals("vanilla", choices.resolve(null));
        assertEquals("vanilla", choices.resolve("comic"));
        assertEquals("galmuri", choices.resolve("galmuri"));
    }

    @Test
    void 기본_글꼴을_목록_첫_항목과_다르게_지정할_수_있다() {
        var galmuriDefault = new FontChoices(List.of("vanilla", "galmuri"), "galmuri");
        assertEquals("galmuri", galmuriDefault.resolve(null));
        assertEquals("vanilla", galmuriDefault.resolve("vanilla"));
    }

    @Test
    void 메뉴_이름은_첫_글꼴만_접미사가_없다() {
        assertEquals("shk-fishing-shop", choices.menuName("shk-fishing-shop", "vanilla"));
        assertEquals("shk-fishing-shop-galmuri", choices.menuName("shk-fishing-shop", "galmuri"));
    }

    @Test
    void 메뉴_이름_목록은_글꼴마다_하나씩() {
        assertEquals(List.of("shk-phone-notebook", "shk-phone-notebook-galmuri"), choices.menuNames("shk-phone-notebook"));
        assertEquals(List.of(), choices.menuNames("Shop"));
        assertEquals(List.of(), choices.menuNames(null));
    }

    @Test
    void 잘못된_메뉴_이름이나_글꼴은_거부() {
        assertNull(choices.menuName("shop; op me", "vanilla"));
        assertNull(choices.menuName("Shop", "vanilla"));
        assertNull(choices.menuName("shop", "comic"));
        assertNull(choices.menuName(null, "vanilla"));
        assertFalse(choices.valid(null));
        assertTrue(choices.valid("galmuri"));
    }

    @Test
    void 잘못된_설정은_거부() {
        assertThrows(IllegalArgumentException.class, () -> new FontChoices(List.of(), "vanilla"));
        assertThrows(IllegalArgumentException.class, () -> new FontChoices(List.of("a", "a"), "a"));
        assertThrows(IllegalArgumentException.class, () -> new FontChoices(List.of("Vanilla"), "Vanilla"));
        assertThrows(IllegalArgumentException.class, () -> new FontChoices(List.of("vanilla"), "galmuri"));
    }
}
