package kr.shkworld.shktown.service.living;

import java.util.Map;
import kr.shkworld.shktown.service.living.LivingStatus.Rule;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 승급 버튼의 ✔/✘와 라이센스 수첩 값이 승급 명령의 조건(경험치·돈·재료)과 같은 기준인지 확인한다. */
class PromotionChecklistTest {
    // 문구 대신 키와 값을 그대로 돌려준다.
    private final PromotionChecklist checklist = new PromotionChecklist((key, pairs) -> {
        var name = key.substring(key.lastIndexOf('.') + 1);
        return pairs.length == 0 ? name : name + java.util.Arrays.toString(pairs);
    });
    private final Rule rule = new Rule(2500, 50_000, Map.of("log_d", 16, "log_e", 50));

    private static PromotionChecklist.Evaluation evaluate(int xp, Rule rule, Double balance, Map<String, Integer> held) {
        return PromotionChecklist.evaluate(xp, rule, balance, id -> held.getOrDefault(id, 0), id -> id);
    }

    @Test
    void miniMessageVariantHasNoLegacyCodes() {
        // Glyphwork 툴팁(%shktown_status_<id>_promo_mini%)은 § 코드가 섞이면 렌더링을 거부한다 (QA S3B 2026-12-21).
        var mini = net.kyori.adventure.text.minimessage.MiniMessage.miniMessage();
        var styled = new PromotionChecklist((key, pairs) ->
                mini.serialize(mini.deserialize("<green>✔ <gray>" + key.substring(key.lastIndexOf('.') + 1))));

        var text = styled.render("9급", "8급", evaluate(10, rule, 0.0, Map.of()));

        assertTrue(text.indexOf('§') < 0, text);
        assertTrue(text.contains("<green>"), "색은 MiniMessage 태그로 남는다");
        mini.deserialize(text); // 다시 읽을 수 있다
    }

    @Test
    void aLockedPromotionShowsOnlyPreparingAndNoConditions() {
        // 목적: 입수 경로가 없는 재료(절도 일반 락픽 50, THEFT-OPEN-001)를 플레이어가 찾아다니지 않게, 닫힌 승급은 조건을
        // 모두 갖춰도 "준비 중"만 보이고 조건 줄은 빈 값이다 (UI/UX 2026-12-21).
        var locked = new Rule(1000, 7_500_000, Map.of("lockpick", 50), false);
        var evaluation = evaluate(1000, locked, 9_000_000.0, Map.of("lockpick", 50));

        assertEquals("locked", checklist.notebook("promote_state", evaluation), "조건을 다 갖춰도 승급 가능이 아니다");
        assertEquals("locked", checklist.notebook("promote", evaluation));
        for (var field : java.util.List.of("promote_xp", "promote_money", "promote_materials", "promote_xp_state",
                "promote_materials_state", "promote_material_1", "promote_material_1_state")) {
            assertEquals("", checklist.notebook(field, evaluation), field);
        }
        var lines = checklist.render("3급", "준2급", evaluation).split("\n");
        assertEquals(java.util.List.of("step[from, 3급, to, 준2급]", "", "locked"), java.util.List.of(lines));
        assertEquals("ready", checklist.notebook("promote_state", evaluate(1000, new Rule(1000, 7_500_000,
                Map.of("lockpick", 50)), 9_000_000.0, Map.of("lockpick", 50))), "기본은 열린 승급");
    }

    @Test
    void exactAmountsAreEnough() {
        var text = checklist.render("9급", "8급", evaluate(2500, rule, 50_000.0, Map.of("log_e", 50, "log_d", 16)));

        var lines = text.split("\n");
        assertEquals("step[from, 9급, to, 8급]", lines[0], "등급 이름을 그대로 쓴다 (전문 직업은 준2급 등)");
        assertTrue(lines[2].startsWith("met[name, xp"));
        assertTrue(lines[3].startsWith("met[name, money"));
        assertTrue(lines[4].startsWith("met[name, log_e"), "많이 필요한 재료가 먼저");
        assertTrue(lines[5].startsWith("met[name, log_d"));
        assertEquals("ready", lines[7]);
    }

    @Test
    void oneShortConditionBlocks() {
        var text = checklist.render("9급", "8급", evaluate(2499, rule, 49_999.9, Map.of("log_e", 50, "log_d", 15)));

        var lines = text.split("\n");
        assertTrue(lines[2].startsWith("unmet[name, xp"));
        assertTrue(lines[3].startsWith("unmet[name, money"));
        assertTrue(lines[4].startsWith("met"));
        assertTrue(lines[5].startsWith("unmet[name, log_d"));
        assertEquals("blocked", lines[7]);
    }

    @Test
    void maxGradeHasNoConditions() {
        assertEquals("max", checklist.render("1급", "", evaluate(99_999, null, 0.0, Map.of())));
    }

    /** LICENSE-REQ-032: 상태 문구·상태 코드·조건 줄·조건 상태를 따로 준다. */
    @Test
    void notebookSplitsStateAndEachCondition() {
        var ready = evaluate(2500, rule, 50_000.0, Map.of("log_e", 50, "log_d", 16));
        assertEquals("ready", checklist.notebook("promote", ready));
        assertEquals("ready", checklist.notebook("promote_state", ready));
        assertEquals("xp-line[have, 2,500, need, 2,500]", checklist.notebook("promote_xp", ready));
        assertEquals("met", checklist.notebook("promote_xp_state", ready));
        assertEquals("money-line[have, won[amount, 50,000], need, won[amount, 50,000]]", checklist.notebook("promote_money", ready));
        assertEquals("met", checklist.notebook("promote_money_state", ready));
        assertEquals("materials-line[materials, material[name, log_e, have, 50, need, 50], "
                + "material[name, log_d, have, 16, need, 16]]", checklist.notebook("promote_materials", ready));
        assertEquals("met", checklist.notebook("promote_materials_state", ready));
        // 재료 칸별 (많이 필요한 순)
        assertEquals("material[name, log_e, have, 50, need, 50]", checklist.notebook("promote_material_1", ready));
        assertEquals("material[name, log_d, have, 16, need, 16]", checklist.notebook("promote_material_2", ready));
        assertEquals("met", checklist.notebook("promote_material_2_state", ready));
        assertEquals("", checklist.notebook("promote_material_3", ready), "없는 칸은 빈 값");
        assertEquals("", checklist.notebook("promote_material_3_state", ready));

        var short_ = evaluate(2499, rule, null, Map.of("log_e", 50));
        assertEquals("short", checklist.notebook("promote", short_));
        assertEquals("short", checklist.notebook("promote_state", short_));
        assertEquals("short", checklist.notebook("promote_xp_state", short_));
        assertEquals("short", checklist.notebook("promote_money_state", short_), "잔액을 모르면 충족으로 보지 않는다");
        assertTrue(checklist.notebook("promote_money", short_).contains("have, ?"));
        assertEquals("short", checklist.notebook("promote_materials_state", short_));
        assertEquals("short", checklist.notebook("promote_material_2_state", short_), "log_d 0/16");
        assertEquals("", checklist.notebook("promote_material_1", null), "미보유");
    }

    @Test
    void notebookMaxNoLicenseAndNoMaterials() {
        var max = evaluate(10, null, 0.0, Map.of());
        assertEquals("max", checklist.notebook("promote_state", max));
        assertEquals("max", checklist.notebook("promote", max));
        assertEquals("", checklist.notebook("promote_xp", max), "최고 등급이면 조건 줄이 없다");
        assertEquals("", checklist.notebook("promote_xp_state", max));

        assertEquals("none", checklist.notebook("promote_state", null));
        assertEquals("none", checklist.notebook("promote", null));
        assertEquals("", checklist.notebook("promote_money", null));

        var noMaterials = evaluate(10, new Rule(5, 0, Map.of()), 0.0, Map.of());
        assertEquals("", checklist.notebook("promote_materials", noMaterials), "재료가 없는 승급");
        assertEquals("", checklist.notebook("promote_materials_state", noMaterials));
        assertEquals("ready", checklist.notebook("promote_state", noMaterials));

        assertNull(checklist.notebook("promote_bogus", noMaterials));
    }
}
