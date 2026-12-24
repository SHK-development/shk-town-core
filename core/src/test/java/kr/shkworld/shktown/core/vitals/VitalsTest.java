package kr.shkworld.shktown.core.vitals;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class VitalsTest {
    private static final long MIN = 60_000;

    private static VitalRules rule(String id, double speed, boolean sprint, boolean work) {
        return new VitalRules(id, id + "이름", 100, Map.of(DecayAction.MINING, new DecayStep(10, 1)), 20,
                new VitalRules.Empty(speed, sprint, work), Map.of("x:food", 10));
    }

    @Test
    void changeCanLowerAndStaysWithinZeroAndMax() {
        // COOK-REQ-030: 음식의 갈증 변화는 -5 이하(감소)일 수 있다. 0 하한·100 상한
        var level = new VitalLevel(50, 100);
        assertEquals(45, level.change(-5).shown());
        assertEquals(0, new VitalLevel(3, 100).change(-8).shown(), "0 아래로 내려가지 않는다");
        assertEquals(100, new VitalLevel(95, 100).change(45).shown(), "넘치는 양은 버린다");
        assertSame(level, level.change(0));
        assertEquals(50, level.restore(-5).shown(), "restore는 양수만 받는다 (음수는 change)");
        var rules = new VitalRules("thirst", "목마름", 100, Map.of(), 20,
                new VitalRules.Empty(0, false, false), Map.of("x:salty", -10));
        assertEquals(-10, rules.restore("x:salty"), "설정 회복량도 음수(감소)를 받는다");
    }

    @Test
    void levelStaysWithinZeroAndMaxAndShowsRoundedUp() {
        var level = VitalLevel.full(100);
        assertEquals(100, level.shown());
        assertEquals(100, level.restore(30).shown(), "가득 차도 먹을 수 있고 넘치는 양은 버린다 (요리 기획 3.바)");
        var almost = level.spend(99.9);
        assertEquals(1, almost.shown(), "0보다 크면 1 이상으로 보인다");
        assertFalse(almost.empty());
        var empty = almost.spend(5);
        assertEquals(0, empty.value());
        assertTrue(empty.empty());
        assertEquals(VitalLevel.State.EMPTY, empty.state(20));
        assertEquals(VitalLevel.State.LOW, new VitalLevel(20, 100).state(20));
        assertEquals(VitalLevel.State.NORMAL, new VitalLevel(20.5, 100).state(20), "보이는 값(21)으로 구간을 나눈다");
        assertEquals(12, empty.restore(12).shown());
    }

    @Test
    void emptyVitalsCombineIntoOneSlownessAndFirstBlockingName() {
        var hunger = rule("hunger", -0.3, true, true);
        var thirst = rule("thirst", -0.5, false, true);
        var rules = List.of(hunger, thirst);
        var full = VitalLevel.full(100);
        var zero = new VitalLevel(0, 100);
        assertEquals(VitalEffects.NONE, VitalEffects.of(rules, Map.of("hunger", full, "thirst", full)));
        assertFalse(VitalEffects.of(rules, Map.of()).any(), "읽기 전에는 효과가 없다");
        var thirsty = VitalEffects.of(rules, Map.of("hunger", full, "thirst", zero));
        assertEquals(-0.5, thirsty.speed());
        assertTrue(thirsty.sprintBlock().isEmpty(), "목마름 설정이 달리기를 막지 않으면 달릴 수 있다");
        assertEquals("thirst", thirsty.workBlock().orElseThrow().id());
        var both = VitalEffects.of(rules, Map.of("hunger", zero, "thirst", zero));
        assertEquals(-0.5, both.speed(), "두 능력치가 0이어도 가장 큰 감속 하나만 (두 배로 느려지지 않는다)");
        assertEquals("hunger", both.workBlock().orElseThrow().id(), "설정 순서가 앞선 능력치 이름으로 안내한다");
        assertEquals("hunger", both.sprintBlock().orElseThrow().id());
    }

    /** VITAL-REQ-012 L2: 배고픔 0·목마름 100이면 달릴 수 없다. 걷기 속도 감소와 작업 불가는 설정으로 각각 끌 수 있다. */
    @Test
    void zeroEffectsKeepSprintBlockAndCanSwitchSlownessAndWorkBlockOffOneByOne() {
        var full = VitalLevel.full(100);
        var zero = new VitalLevel(0, 100);
        var levels = Map.of("hunger", zero, "thirst", full);
        var defaults = VitalEffects.of(List.of(rule("hunger", -0.3, true, true), rule("thirst", -0.3, true, true)), levels);
        assertEquals(-0.3, defaults.speed());
        assertTrue(defaults.sprintBlock().isPresent() && defaults.workBlock().isPresent(), "기본은 모두 켠다 [임시]");

        var slowOff = VitalEffects.of(List.of(rule("hunger", 0, true, true), rule("thirst", 0, true, true)), levels);
        assertEquals(0, slowOff.speed(), "speed 0이면 걷기 속도를 그대로 둔다");
        assertEquals("hunger", slowOff.sprintBlock().orElseThrow().id(), "달리기 불가는 남는다");
        assertTrue(slowOff.workBlock().isPresent());

        var workOff = VitalEffects.of(List.of(rule("hunger", -0.3, true, false), rule("thirst", -0.3, true, false)), levels);
        assertTrue(workOff.workBlock().isEmpty(), "block-work false면 0이어도 작업이 된다");
        assertEquals(-0.3, workOff.speed());

        // 둘 다 1 이상이면 달릴 수 있다. 체력에 영향을 주는 효과는 VitalEffects에 없다 (HP 감소·기절·사망 없음)
        var one = Map.of("hunger", new VitalLevel(1, 100), "thirst", new VitalLevel(1, 100));
        assertEquals(VitalEffects.NONE, VitalEffects.of(List.of(rule("hunger", -0.3, true, true), rule("thirst", -0.3, true, true)), one));
    }

    @Test
    void sameBuffAddsTimeAndUsesLikeThePlanningExample() {
        // 요리 기획 3.바 f: 농사 버프가 4분·3칸 남았을 때 잉어 콩조림(10분·24칸)을 먹으면 14분·27칸
        var buffs = new BuffTimers();
        long now = 0;
        buffs.add("farm", 10 * MIN, 24, now);
        now += 6 * MIN;
        for (int i = 0; i < 21; i++) {
            buffs.use("farm", now);
        }
        buffs.add("farm", 10 * MIN, 24, now);
        var active = buffs.active(now);
        assertEquals(1, active.size());
        assertEquals(14 * 60, active.getFirst().secondsLeft(now));
        assertEquals(27, active.getFirst().uses());
    }

    @Test
    void differentBuffsStayInOrderAndExpire() {
        var buffs = new BuffTimers();
        buffs.add("speed_1", 5 * MIN, null, 0);
        buffs.add("speed_3", 5 * MIN, null, MIN);
        buffs.add("speed_1", 5 * MIN, null, 2 * MIN);
        assertEquals(List.of("speed_1", "speed_3"), buffs.active(2 * MIN).stream().map(BuffTimers.Active::id).toList(),
                "서로 다른 버프는 함께 유지되고, 처음 받은 순서를 지킨다");
        assertEquals(List.of("speed_1"), buffs.active(6 * MIN + 1).stream().map(BuffTimers.Active::id).toList());
        assertEquals(List.of(), buffs.active(10 * MIN));
    }

    @Test
    void usesRunOutEndsTheBuff() {
        var buffs = new BuffTimers();
        buffs.add("farm", 10 * MIN, 2, 0);
        buffs.use("farm", 1);
        assertEquals(1, buffs.active(1).getFirst().uses());
        buffs.use("farm", 2);
        assertTrue(buffs.active(2).isEmpty(), "한도가 0이면 효과가 끝난다 (요리 기획 3.라 e)");
    }

    @Test
    void clockShowsMinutesOrHours() {
        assertEquals("0:00", BuffTimers.clock(0));
        assertEquals("4:59", BuffTimers.clock(299));
        assertEquals("1:00:00", BuffTimers.clock(3600));
        assertEquals("1:40:00", BuffTimers.clock(6000));
        assertEquals("1시간", BuffTimers.brief(6000));
        assertEquals("59분", BuffTimers.brief(3599));
        assertEquals("1분", BuffTimers.brief(60));
        assertEquals("59초", BuffTimers.brief(59));
    }

    @Test
    void rulesRejectBadValues() {
        var empty = new VitalRules.Empty(-0.3, true, true);
        assertThrows(IllegalArgumentException.class, () -> new DecayStep(0, 1), "단위가 0이면 나눌 수 없다");
        assertThrows(IllegalArgumentException.class, () -> new DecayStep(10, 0), "감소량은 1 이상 정수");
        assertThrows(IllegalArgumentException.class, () -> new VitalRules.Empty(-1, true, true), "속도 0 이하로 멈추게 하지 않는다");
        assertThrows(IllegalArgumentException.class,
                () -> new VitalRules("hunger", "배고픔", 100, Map.of(), 20, empty, Map.of("x", 101)));
        assertThrows(IllegalArgumentException.class,
                () -> new VitalRules("health", "체력", 100, Map.of(), 20, empty, Map.of()), "체력은 VirtualHealth");
        assertThrows(IllegalArgumentException.class,
                () -> new VitalRules("Bad-Id", "x", 100, Map.of(), 20, empty, Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new VitalRules("hunger_x", "x", 100, Map.of(), 20, empty, Map.of()),
                "밑줄은 플레이스홀더 구분자 (hunger_current와 겹친다)");
        var rules = rule("hunger", -0.3, true, true);
        assertEquals(new DecayStep(10, 1), rules.step(DecayAction.MINING).orElseThrow());
        assertTrue(rules.step(DecayAction.JUMP).isEmpty(), "적지 않은 행동은 줄지 않는다");
        assertEquals(10, rules.restore("x:food"));
        assertEquals(0, rules.restore("x:stone"));
    }

    @Test
    void buffTotalsSumOverlappingValuesAndSpendLimitedUses() {
        var kinds = java.util.Map.of(
                "farm_35", new BuffKind("farm_35", "a", "farm", BuffEffect.EXTRA_FARM, 3.5),
                "farm_60", new BuffKind("farm_60", "b", "farm", BuffEffect.EXTRA_FARM, 6),
                "wood_35", new BuffKind("wood_35", "c", "wood", BuffEffect.EXTRA_WOOD, 3.5),
                "repair", new BuffKind("repair", "d", "repair"));
        var buffs = new BuffTimers();
        buffs.add("farm_35", 600_000, 2, 0);
        buffs.add("farm_60", 600_000, 1, 0);
        buffs.add("wood_35", 60_000, null, 0);
        buffs.add("repair", 60_000, null, 0);
        assertEquals(9.5, buffs.total(kinds::get, BuffEffect.EXTRA_FARM, 0), 1e-9, "같은 효과·다른 수치는 겹치는 동안 더한다");
        assertEquals(3.5, buffs.total(kinds::get, BuffEffect.EXTRA_WOOD, 0), 1e-9);
        assertEquals(0, buffs.total(kinds::get, BuffEffect.SPEED, 0), "없는 효과는 0, 표시 전용 버프는 세지 않는다");

        buffs.spendUses(kinds::get, BuffEffect.EXTRA_FARM, 0);
        assertEquals(3.5, buffs.total(kinds::get, BuffEffect.EXTRA_FARM, 0), 1e-9, "한도 1칸짜리는 끝나고 2칸짜리는 남는다");
        assertEquals(3.5, buffs.total(kinds::get, BuffEffect.EXTRA_WOOD, 0), 1e-9, "다른 효과의 버프는 차감하지 않는다");
        buffs.spendUses(kinds::get, BuffEffect.EXTRA_FARM, 0);
        assertEquals(0, buffs.total(kinds::get, BuffEffect.EXTRA_FARM, 0));
        assertEquals(0, buffs.total(kinds::get, BuffEffect.EXTRA_WOOD, 60_000), "시간이 끝나면 빠진다");
    }

    @Test
    void effectBuffNeedsPositiveValue() {
        assertThrows(IllegalArgumentException.class, () -> new BuffKind("x", "x", "x", BuffEffect.SPEED, 0));
    }
}
