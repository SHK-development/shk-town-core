package kr.shkworld.shktown.core.license;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExperienceEditTest {
    private static int apply(String text, int current, int limit) {
        return ExperienceEdit.parse(text).orElseThrow().apply(current, limit);
    }

    @Test
    void plainNumberSetsAndSignedNumberAdds() {
        assertEquals(500, apply("500", 120, 2_500));
        assertEquals(620, apply("+500", 120, 2_500));
        assertEquals(20, apply("-100", 120, 2_500));
        assertEquals(0, apply("0", 120, 2_500));
    }

    @Test
    void resultStaysBetweenZeroAndTheGradeLimit() {
        assertEquals(2_500, apply("+9000", 120, 2_500));
        assertEquals(2_500, apply("9000", 120, 2_500));
        assertEquals(0, apply("-500", 120, 2_500));
        assertEquals(9_120, apply("+9000", 120, -1), "상한이 없는 등급");
        assertEquals(Integer.MAX_VALUE, apply("+999999999", Integer.MAX_VALUE - 1, -1), "넘쳐도 음수가 되지 않는다");
    }

    @Test
    void rejectsAnythingElse() {
        for (var text : new String[]{null, "", "+", "-", "+0", "-0", "1.5", "1,000", "abc", "1234567890", "++1", "１"}) {
            assertTrue(ExperienceEdit.parse(text).isEmpty(), String.valueOf(text));
        }
    }
}
