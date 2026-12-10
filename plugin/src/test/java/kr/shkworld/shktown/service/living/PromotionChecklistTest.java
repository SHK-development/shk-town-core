package kr.shkworld.shktown.service.living;

import java.util.Map;
import kr.shkworld.shktown.config.living.LivingJobOffers.Promotion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 승급 버튼의 ✔/✘가 승급 명령의 조건(경험치·돈·재료)과 같은 기준인지 확인한다. */
class PromotionChecklistTest {
    // 문구 대신 키와 값을 그대로 돌려준다.
    private final PromotionChecklist checklist = new PromotionChecklist((key, pairs) -> {
        var name = key.substring(key.lastIndexOf('.') + 1);
        return pairs.length == 0 ? name : name + java.util.Arrays.toString(pairs);
    });
    private final Promotion rule = new Promotion(2500, 50_000, Map.of("log_d", 16, "log_e", 50));

    @Test
    void exactAmountsAreEnough() {
        var held = Map.of("log_e", 50, "log_d", 16);

        var text = checklist.render(9, 2500, rule, 50_000.0, held::get, id -> id);

        var lines = text.split("\n");
        assertTrue(lines[2].startsWith("met[name, xp"));
        assertTrue(lines[3].startsWith("met[name, money"));
        assertTrue(lines[4].startsWith("met[name, log_e"), "많이 필요한 재료가 먼저");
        assertTrue(lines[5].startsWith("met[name, log_d"));
        assertEquals("ready", lines[7]);
    }

    @Test
    void oneShortConditionBlocks() {
        var held = Map.of("log_e", 50, "log_d", 15);

        var text = checklist.render(9, 2499, rule, 49_999.9, held::get, id -> id);

        var lines = text.split("\n");
        assertTrue(lines[2].startsWith("unmet[name, xp"));
        assertTrue(lines[3].startsWith("unmet[name, money"));
        assertTrue(lines[4].startsWith("met"));
        assertTrue(lines[5].startsWith("unmet[name, log_d"));
        assertEquals("blocked", lines[7]);
    }

    @Test
    void maxGradeHasNoConditions() {
        assertEquals("max", checklist.render(5, 99_999, null, 0.0, id -> 0, id -> id));
    }
}
