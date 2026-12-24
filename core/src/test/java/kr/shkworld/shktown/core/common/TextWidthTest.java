package kr.shkworld.shktown.core.common;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TextWidthTest {
    @Test
    void 기본_글꼴의_글자_폭을_더한다() {
        assertEquals(48, TextWidth.of("빈 통조림 캔"));
        assertEquals(34, TextWidth.of("D급 망치"));
        assertEquals(0, TextWidth.of(""));
    }

    @Test
    void 가지_모양과_한글_이름의_폭을_더한다() {
        assertEquals(61, TextWidth.of("├ 빈 통조림 캔"));
        assertEquals(47, TextWidth.of("└ D급 망치"));
        assertEquals(29, TextWidth.of("├ 고철"));
    }

    @Test
    void 빈칸으로_정확히_채운다() {
        assertEquals(new TextWidth.Gap(4, 2), TextWidth.gap(73 - 47));
        for (int width = 12; width < 200; width++) {
            var gap = TextWidth.gap(width);
            assertEquals(width, gap.plain() * 4 + gap.bold() * 5);
        }
        assertThrows(IllegalArgumentException.class, () -> TextWidth.gap(11));
    }

    @Test
    void 모든_줄을_맞출_수_있는_가장_가까운_위치를_고른다() {
        // 제작 시간 49, 이용료·성공률 37: 4px과 16px은 바로 된다
        assertEquals(53, TextWidth.column(List.of(49, 37, 37), 4));
        // 4px 뒤(53)는 47에서 6px이라 채울 수 없고, 54·55는 각각 5·7px, 6·8px이라 57(8·10px)이 처음이다
        assertEquals(57, TextWidth.column(List.of(49, 47), 4));
        assertEquals(4, TextWidth.column(List.of(), 4));
    }
}
