package kr.shkworld.shktown.core.civil;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 자판기 털기 인원 조건 (CIVIL-REQ-029, POL-097 D-022, POL-099 D-030): 경찰 출근 인원을 {@link ActiveHeadcount}로 세고
 * {@link PoliceRules#canStartSystemCrime}으로 판정한다. 경찰 서비스가 하는 계산을 순수 값으로 재현한다.
 */
class SystemCrimeGateTest {
    /** 경찰 한 명의 상태. */
    private record Officer(boolean working, boolean afk, boolean graced) {}

    private static boolean canStart(PoliceRules rules, List<Officer> officers) {
        int count = (int) officers.stream().filter(o -> ActiveHeadcount.counts(o.working(), o.afk(), o.graced())).count();
        return rules.canStartSystemCrime(count);
    }

    private static final Officer ACTIVE = new Officer(true, false, false);
    private static final Officer AFK = new Officer(true, true, false);
    private static final Officer GRACED = new Officer(true, false, true);

    @Test
    void twoActiveIsNotEnoughThreeIs() {
        var rules = PoliceRules.defaults();
        assertFalse(canStart(rules, List.of(ACTIVE, ACTIVE)));
        assertTrue(canStart(rules, List.of(ACTIVE, ACTIVE, ACTIVE)));
    }

    @Test
    void afkOfficerDoesNotCount() {
        assertFalse(canStart(PoliceRules.defaults(), List.of(ACTIVE, ACTIVE, AFK)), "AFK 경찰은 빼서 2명");
    }

    @Test
    void gracedOfficerCounts() {
        assertTrue(canStart(PoliceRules.defaults(), List.of(ACTIVE, ACTIVE, GRACED)), "접속 종료 유예 중인 경찰은 넣어 3명");
    }

    @Test
    void zeroMinimumOpensWithoutPoliceForTesting() {
        var defaults = PoliceRules.defaults();
        var open = new PoliceRules(defaults.agency(), defaults.sprint(), defaults.equipment(), defaults.emergencyArmory(),
                new PoliceRules.SystemCrime(0), true);
        assertTrue(canStart(open, List.of()), "min-on-duty 0이면 경찰 없이도 시작 (개발 서버 시험용)");
    }

    @Test
    void closedGateBlocksWhenPoliceIsNotConnected() {
        assertFalse(SystemCrimeGate.CLOSED.canStart());
    }
}
