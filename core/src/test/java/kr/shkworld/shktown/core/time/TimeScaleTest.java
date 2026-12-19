package kr.shkworld.shktown.core.time;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimeScaleTest {
    private static TimeScale alpha() {
        var raw = new java.util.HashMap<String, Object>();
        TimeScale.ACTIVITIES.forEach(activity -> raw.put(activity, 1.0));
        raw.put("woodcutting", 0.1);
        raw.put("mining", 0.1);
        return TimeScale.parse(raw).scale();
    }

    @Test
    void alphaScaleShortensWorkTimeOfTheScaledActivityOnly() {
        // Arrange: 알파 값 (벌목·채광 0.1, 나머지 1.0)
        var scale = alpha();

        // Act / Assert: 벌목 400틱은 40틱, 1200초 재생성은 120초, 농사는 그대로
        assertEquals(40, scale.ticks("woodcutting", 400));
        assertEquals(120_000L, scale.millis("mining", 1_200_000L));
        assertEquals(120L, scale.seconds("mining", 1_200L));
        assertEquals(1_800L, scale.seconds("farming", 1_800L));
    }

    @Test
    void identityScaleKeepsEveryValue() {
        assertEquals(400, TimeScale.NONE.ticks("woodcutting", 400));
        assertEquals(7L, TimeScale.NONE.seconds("cooking", 7));
        assertEquals(1.0, TimeScale.NONE.factor("unknown"));
    }

    @Test
    void roundsToNearestAndNeverDropsANonZeroValueToZero() {
        var scale = alpha();

        // 15 x 0.1 = 1.5 -> 2 (반올림), 3 x 0.1 = 0.3 -> 최소 1 (0이면 즉시 끝나 버린다)
        assertEquals(2, scale.ticks("woodcutting", 15));
        assertEquals(1, scale.ticks("woodcutting", 3));
        assertEquals(1L, scale.millis("woodcutting", 1));
        // 0과 음수는 그대로: 원래 시간이 없던 값은 배율과 무관하다
        assertEquals(0, scale.ticks("woodcutting", 0));
        assertEquals(-5, scale.ticks("woodcutting", -5));
    }

    @Test
    void largerThanOneScaleLengthensAndHugeValuesDoNotOverflowTicks() {
        var scale = TimeScale.parse(Map.of("woodcutting", 3)).scale();

        assertEquals(1_200, scale.ticks("woodcutting", 400));
        assertEquals(Integer.MAX_VALUE, scale.ticks("woodcutting", Integer.MAX_VALUE));
    }

    @Test
    void scaleAboveTheCapWarnsAndUsesOneAndHugeResultsSaturateInsteadOfOverflowing() {
        var raw = new java.util.HashMap<String, Object>();
        TimeScale.ACTIVITIES.forEach(activity -> raw.put(activity, 1.0));
        raw.put("woodcutting", 100.0000001);
        raw.put("mining", 1e300);
        raw.put("fishing", 100);

        var parsed = TimeScale.parse(raw);

        assertEquals(1.0, parsed.scale().factor("woodcutting"));
        assertEquals(1.0, parsed.scale().factor("mining"));
        assertEquals(100.0, parsed.scale().factor("fishing"), "상한 자체는 받는다");
        assertEquals(2, parsed.warnings().size());
        // 상한 배율에 아주 큰 값을 곱해도 음수로 넘치지 않고, 시각에 더해도 넘치지 않는다
        long saturated = parsed.scale().millis("fishing", Long.MAX_VALUE);
        assertTrue(saturated > 0 && saturated + System.currentTimeMillis() > 0);
        assertEquals(Integer.MAX_VALUE, parsed.scale().ticks("fishing", Integer.MAX_VALUE));
    }

    @Test
    void waitTimeKeysScaleIndependently() {
        var raw = new java.util.HashMap<String, Object>();
        TimeScale.ACTIVITIES.forEach(activity -> raw.put(activity, 1.0));
        raw.put("vending-regen", 1.0 / 3);
        raw.put("theft-reward", 0.15);
        raw.put("store-refill", 0.1);
        raw.put("cityhall-arrival", 0.1);

        var scale = TimeScale.parse(raw).scale();

        assertEquals(10 * 60_000L, scale.millis("vending-regen", 30 * 60_000L));
        assertEquals(63_000L, scale.millis("theft-reward", 7 * 60_000L));
        assertEquals(2 * 60L, scale.seconds("store-refill", 20 * 60L));
        assertEquals(30L, scale.seconds("cityhall-arrival", 300L));
        assertEquals(30 * 60_000L, scale.millis("mining", 30 * 60_000L));
    }

    @Test
    void missingSectionAndMissingKeysFallBackToOneWithASingleWarningEach() {
        var noSection = TimeScale.parse(null);
        assertEquals(1.0, noSection.scale().factor("woodcutting"));
        assertEquals(1, noSection.warnings().size());

        var partial = TimeScale.parse(Map.of("woodcutting", 0.1));
        assertEquals(0.1, partial.scale().factor("woodcutting"));
        assertEquals(1.0, partial.scale().factor("mining"));
        // 빠진 활동은 한 줄로 모아 한 번만 경고한다
        assertEquals(1, partial.warnings().size());
        assertTrue(partial.warnings().get(0).contains("mining") && partial.warnings().get(0).contains("farming"));
    }

    @Test
    void zeroNegativeAndNonNumbersWarnAndUseOne() {
        var raw = new java.util.HashMap<String, Object>();
        TimeScale.ACTIVITIES.forEach(activity -> raw.put(activity, 1.0));
        raw.put("woodcutting", 0);
        raw.put("mining", -0.5);
        raw.put("fishing", "abc");
        raw.put("farming", Double.NaN);
        raw.put("cooking", "0.5");

        var parsed = TimeScale.parse(raw);

        assertEquals(1.0, parsed.scale().factor("woodcutting"));
        assertEquals(1.0, parsed.scale().factor("mining"));
        assertEquals(1.0, parsed.scale().factor("fishing"));
        assertEquals(1.0, parsed.scale().factor("farming"));
        assertEquals(0.5, parsed.scale().factor("cooking"), "숫자로 읽히는 문자열은 받는다");
        assertEquals(4, parsed.warnings().size());
    }

    @Test
    void unknownKeyIsReportedButDoesNotBreakTheRest() {
        var parsed = TimeScale.parse(Map.of("woodcuting", 0.1, "mining", 0.2));

        assertEquals(0.2, parsed.scale().factor("mining"));
        assertEquals(1.0, parsed.scale().factor("woodcutting"));
        assertTrue(parsed.warnings().stream().anyMatch(w -> w.contains("woodcuting")));
    }
}
