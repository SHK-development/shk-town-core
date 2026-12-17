package kr.shkworld.shktown.core.vitals;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 횟수·거리 누적식 정수 감소 (VITAL-REQ-008·009): 단위가 찰 때만 빼고, 남은 수량은 이어서 센다. */
class DecayCountersTest {
    @Test
    void deductsOnlyWhenTheUnitFillsAndKeepsTheRemainder() {
        var counters = new DecayCounters();
        var meleeStep = new DecayStep(10, 1);
        int total = 0;
        for (int i = 1; i <= 9; i++) {
            assertEquals(0, counters.add(DecayAction.MELEE, meleeStep, 1), i + "번째는 아직");
        }
        assertEquals(1, counters.add(DecayAction.MELEE, meleeStep, 1), "10번째에 -1");
        assertEquals(0, counters.pending(DecayAction.MELEE));
        for (int i = 0; i < 25; i++) {
            total += counters.add(DecayAction.MELEE, meleeStep, 1);
        }
        assertEquals(2, total, "25번 더 치면 -2, 5번은 이어서 센다");
        assertEquals(5, counters.pending(DecayAction.MELEE), 1e-9);
    }

    @Test
    void distanceAddsUpAcrossManySmallMoves() {
        // 달리기 100블록마다 -1 (목마름은 -2): 한 걸음씩 쌓아도 같은 결과
        var hunger = new DecayCounters();
        var thirst = new DecayCounters();
        int hungerLost = 0;
        int thirstLost = 0;
        for (int i = 0; i < 250; i++) {
            hungerLost += hunger.add(DecayAction.SPRINT, new DecayStep(100, 1), 1.0);
            thirstLost += thirst.add(DecayAction.SPRINT, new DecayStep(100, 2), 1.0);
        }
        assertEquals(2, hungerLost, "250블록 = -2");
        assertEquals(4, thirstLost, "250블록 = -4");
        // 소수 거리(0.2806블록씩)도 오차 없이 모인다
        var small = new DecayCounters();
        int lost = 0;
        for (int i = 0; i < 1000; i++) {
            lost += small.add(DecayAction.SWIM, new DecayStep(50, 1), 0.05);
        }
        assertEquals(1, lost, "0.05블록 x 1000 = 50블록");
    }

    @Test
    void timeIsCountedInSecondsAndActionsAreIndependent() {
        var counters = new DecayCounters();
        int hunger = 0;
        for (int i = 0; i < 120; i++) {
            hunger += counters.add(DecayAction.TIME, new DecayStep(60, 1), 1);
        }
        assertEquals(2, hunger, "60초마다 -1");
        counters.add(DecayAction.JUMP, new DecayStep(30, 1), 29);
        assertEquals(0, counters.add(DecayAction.FARMING, new DecayStep(10, 1), 9), "행동끼리 섞이지 않는다");
        assertEquals(1, counters.add(DecayAction.JUMP, new DecayStep(30, 1), 1), "점프 30번째에 -1");
    }

    @Test
    void ignoresNonPositiveQuantityAndBigJumpsCountEveryUnit() {
        var counters = new DecayCounters();
        assertEquals(0, counters.add(DecayAction.TIME, new DecayStep(60, 1), 0));
        assertEquals(0, counters.add(DecayAction.TIME, new DecayStep(60, 1), -5));
        assertEquals(0, counters.add(DecayAction.TIME, new DecayStep(60, 1), Double.NaN));
        assertEquals(6, counters.add(DecayAction.TIME, new DecayStep(60, 2), 190), "190초 = 3단위 x 2");
    }

    @Test
    void workActionsMapToCountersWithoutDoubleCountingSlaughter() {
        // 벌목·채광·낚시는 기획서 표대로 각각 센다: 벌목 9번과 채광 1번은 10번이 아니다
        assertEquals(DecayAction.WOODCUTTING, DecayAction.of(Work.WOODCUTTING).orElseThrow());
        assertEquals(DecayAction.MINING, DecayAction.of(Work.MINING).orElseThrow());
        assertEquals(DecayAction.FISHING, DecayAction.of(Work.FISHING).orElseThrow());
        assertEquals(DecayAction.FARMING, DecayAction.of(Work.FARMING).orElseThrow());
        assertEquals(java.util.Optional.empty(), DecayAction.of(Work.SLAUGHTER), "도축은 근접 공격으로 이미 센다");
    }

    @Test
    void woodcuttingAndMiningCountSeparately() {
        var counters = new DecayCounters();
        var step = new DecayStep(10, 1);
        assertEquals(0, counters.add(DecayAction.WOODCUTTING, step, 9));
        assertEquals(0, counters.add(DecayAction.MINING, step, 1), "벌목 9번 + 채광 1번은 10번이 아니다");
        assertEquals(1, counters.add(DecayAction.WOODCUTTING, step, 1), "벌목 10번째에 -1");
        assertEquals(1.0, counters.pending(DecayAction.MINING));
    }
}
