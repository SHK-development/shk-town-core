package kr.shkworld.shktown.core.theft;

import kr.shkworld.shktown.core.license.ProfessionalGrade;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 절도 기획서(11-28, 12-03 수정)의 수치·적용 예시. */
class TheftCoreTest {
    private static final long S = 1000;
    private static final long M = 60 * S;
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @Test
    void oddsRiseThreePointsPerGrade() {
        var odds = new TheftOdds(70, 3);
        assertEquals(70, odds.percent(ProfessionalGrade.GRADE_3));
        assertEquals(73, odds.percent(ProfessionalGrade.PRE_GRADE_2));
        assertEquals(76, odds.percent(ProfessionalGrade.GRADE_2));
        assertEquals(82, odds.percent(ProfessionalGrade.GRADE_1));
        assertThrows(IllegalArgumentException.class, () -> new TheftOdds(90, 3), "1급이 100%를 넘으면 안 된다");
    }

    @Test
    void vendingMachineOpensFiveMinutesWithThreeSharedChancesThenRegeneratesThirty() {
        var machine = new Facility("v1", new Facility.Timing(5 * M, 30 * M, 3));
        assertTrue(machine.lockable(0));
        assertTrue(machine.open(a, 0));
        assertFalse(machine.open(b, 1 * S), "열린 자판기는 다시 락픽으로 열지 않는다");
        assertEquals(a, machine.opener(10 * S).orElseThrow());
        assertTrue(machine.useChance(10 * S));
        assertTrue(machine.useChance(20 * S));
        assertTrue(machine.useChance(30 * S));
        assertFalse(machine.useChance(40 * S), "기회 3회를 모두 쓰면 더 절도할 수 없다");
        assertEquals(Facility.State.OPEN, machine.state(4 * M), "기회를 다 써도 5분까지는 개방 상태(재생성은 폐쇄부터)");
        assertEquals(Facility.State.REGENERATING, machine.state(5 * M));
        assertFalse(machine.lockable(34 * M));
        assertEquals(Facility.State.READY, machine.state(35 * M), "최초 개방부터 총 35분");
        assertTrue(machine.open(b, 35 * M));
        assertEquals(3, machine.chancesLeft(35 * M), "재생성되면 기회가 초기화된다");
    }

    @Test
    void regenerationWaitIsReadAtOpenAndSurvivesAReloadMidCycle() {
        long[] regen = {30 * M};
        var machine = new Facility("v2", () -> new Facility.Timing(5 * M, 30 * M, 3), () -> regen[0]);
        assertTrue(machine.open(a, 0));
        regen[0] = 10 * M; // 운영자가 배율을 바꿔 reload했다: 이미 열린 회차는 그대로
        assertEquals(35 * M, machine.readyAt());
        assertEquals(Facility.State.REGENERATING, machine.state(34 * M));
        assertEquals(Facility.State.READY, machine.state(35 * M));
        // 다음 회차부터 새 값
        assertTrue(machine.open(b, 35 * M));
        assertEquals(50 * M, machine.readyAt());
        assertEquals(Facility.State.READY, machine.state(50 * M));
        assertEquals(Facility.State.REGENERATING, machine.state(49 * M));
    }

    @Test
    void omenRefreshesToTheLongerAndNeverAdds() {
        long vending = 15 * M;
        long house = 20 * M;
        var omen = new Omen();
        omen.apply(vending, 0);
        assertEquals(15 * M, omen.remaining(0));
        // 표의 예: 8분 남음 + 자판기 = 15분, 18분 + 자판기 = 18분, 12분 + 주택 = 20분, 17분 + 주택 = 20분
        assertEquals(15 * M, refreshed(8 * M, vending));
        assertEquals(18 * M, refreshed(18 * M, vending));
        assertEquals(20 * M, refreshed(12 * M, house));
        assertEquals(20 * M, refreshed(17 * M, house));
    }

    private static long refreshed(long left, long duration) {
        var omen = new Omen();
        omen.apply(left, 0);
        omen.apply(duration, 0);
        return omen.remaining(0);
    }

    @Test
    void omenStopsInsideTheHouse() {
        var omen = new Omen();
        omen.apply(20 * M, 0);
        omen.pause(5 * M);
        assertEquals(15 * M, omen.remaining(12 * M), "주택 안에서는 흐르지 않는다");
        omen.resume(12 * M);
        assertEquals(13 * M, omen.remaining(14 * M));
        assertFalse(omen.active(27 * M));
    }

    @Test
    void reportCountdownFollowsThePlanExample() {
        var report = new ReportCountdown(300 * S, 0);
        report.reduce(15 * S);
        assertEquals(255 * S, report.remaining(30 * S), "30초 경과 + 미니게임 실패 15초");
        report.reduce(25 * S);
        assertEquals(230 * S, report.remaining(30 * S));
        assertFalse(report.dueNow(30 * S));
        report.reduce(240 * S);
        assertTrue(report.dueNow(30 * S), "특수 상자 성공 240초 감소로 0 이하 → 즉시 신고");
        assertFalse(report.dueNow(31 * S), "신고는 한 번");
        assertTrue(new ReportCountdown(0, 0).dueNow(0), "타인이 연 시설은 즉시 신고");
    }

    @Test
    void pendingRewardsAreIndependentAndVoidedTogether() {
        var rewards = new PendingRewards();
        rewards.add(a, "bag", 1, 7 * M);       // 12:00 자판기
        rewards.add(a, "bag", 1, 9 * M);       // 12:02 자판기
        rewards.add(a, "goods", 1, 14 * M);    // 12:04 주택
        assertEquals(List.of(new PendingRewards.Reward("bag", 1, 7 * M)), rewards.due(a, 7 * M));
        assertEquals(2, rewards.voidAll(a), "12:08 체포 → 12:09, 12:14 보상 소멸");
        assertTrue(rewards.due(a, 20 * M).isEmpty());
    }

    @Test
    void openTimeAndChancesChangeFromTheNextCycle() {
        var timing = new Facility.Timing[]{new Facility.Timing(5 * M, 30 * M, 3)};
        var machine = new Facility("v3", () -> timing[0], () -> timing[0].regenMillis());
        assertTrue(machine.open(a, 0));
        timing[0] = new Facility.Timing(1 * M, 1 * M, 1);
        assertEquals(3, machine.chancesLeft(4 * M), "열린 회차는 이전 시간·기회로 끝난다");
        assertTrue(machine.open(b, 35 * M));
        assertEquals(1, machine.chancesLeft(35 * M));
        assertEquals(37 * M, machine.readyAt());
    }
}
