package kr.shkworld.shktown.core.health;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 자연 회복 (VITAL-REQ-004, 데미지·회복·배고픔·갈증 기획서 12-17판): 배고픔·목마름 80 이상, 체력 30 미만, 10초마다 1. */
class NaturalRegenTest {
    private static final NaturalRegen REGEN = new NaturalRegen(List.of("hunger", "thirst"), 80, 30, 1, 10);

    private static NaturalRegen.Step seconds(NaturalRegen regen, double health, int waited, boolean ok, int count) {
        var step = new NaturalRegen.Step(health, waited);
        for (int i = 0; i < count; i++) {
            step = regen.step(step.health(), step.waited(), ok, 0);
        }
        return step;
    }

    /** L2: 체력 29, 배고픔 80, 목마름 80 -> 10초 뒤 30, 그 뒤로는 오르지 않는다. */
    @Test
    void recoversOneHealthEveryTenSecondsAndStopsAtThirty() {
        assertEquals(29, seconds(REGEN, 29, 0, true, 9).health(), "9초에는 아직");
        var tenth = seconds(REGEN, 29, 0, true, 10);
        assertEquals(30, tenth.health());
        assertEquals(0, tenth.waited());
        assertEquals(30, seconds(REGEN, 29, 0, true, 100).health(), "30에서 멈춘다");
        assertEquals(50, seconds(REGEN, 50, 0, true, 100).health(), "30보다 높으면 깎지도 올리지도 않는다");
        assertEquals(10, seconds(REGEN, 0, 0, true, 100).health(), "100초 = +10 (전투 중이라고 늦추지 않는다)");
    }

    /** L2: 목마름 79면 회복하지 않는다. 조건이 끊기면 기다린 시간을 다시 센다. */
    @Test
    void doesNotRecoverWhenAVitalIsBelowEightyAndRestartsTheWait() {
        assertEquals(10, seconds(REGEN, 10, 0, false, 100).health(), "목마름 79 (조건 불충족)");
        var waited = seconds(REGEN, 10, 0, true, 9);
        assertEquals(9, waited.waited());
        var cut = REGEN.step(waited.health(), waited.waited(), false, 0);
        assertEquals(0, cut.waited(), "끊기면 0부터");
        assertEquals(10, seconds(REGEN, cut.health(), cut.waited(), true, 9).health(), "다시 10초가 필요하다");
        assertEquals(11, seconds(REGEN, cut.health(), cut.waited(), true, 10).health());
    }

    @Test
    void zeroAmountTurnsItOffAndBadValuesAreRejected() {
        var off = new NaturalRegen(List.of("hunger"), 80, 30, 0, 10);
        assertFalse(off.enabled());
        assertEquals(10, seconds(off, 10, 0, true, 100).health());
        assertTrue(REGEN.enabled());
        assertThrows(IllegalArgumentException.class, () -> new NaturalRegen(List.of(), 80, 30, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new NaturalRegen(List.of(), -1, 30, 1, 10));
        assertThrows(IllegalArgumentException.class, () -> new NaturalRegen(List.of(), 80, 30, -1, 10));
    }

    @Test
    void buffAddsToAmountButNotToTheCeiling() {
        assertEquals(30, REGEN.step(28, 9, true, 3).health(), "버프 통합표 예시: 28 + (1 + 3) → 상한 30");
        assertEquals(24, REGEN.step(20, 9, true, 3).health());
        assertEquals(50, REGEN.step(50, 9, true, 3).health(), "30보다 높으면 버프가 있어도 오르지 않는다");
    }
}
