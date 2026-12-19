package kr.shkworld.shktown.core.civil;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 공무직 근무 시간 누적 조건 (POL-108: 흉조 중 정지). */
class WorkClockTest {
    @Test
    void onlyActiveWorkWithoutOmenAccrues() {
        assertTrue(WorkClock.accrues(true, false, false));
        assertFalse(WorkClock.accrues(true, true, false), "AFK");
        assertFalse(WorkClock.accrues(true, false, true), "흉조");
        assertFalse(WorkClock.accrues(true, true, true));
        assertFalse(WorkClock.accrues(false, false, false), "퇴근");
    }
}
