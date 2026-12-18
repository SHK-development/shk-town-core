package kr.shkworld.shktown.core.civil;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 활동 인원: AFK 제외, 접속 종료 유예 포함 (CIVIL-REQ-029, POL-097 D-022). */
class ActiveHeadcountTest {
    @Test
    void workingAndNotAfkCounts() {
        assertTrue(ActiveHeadcount.counts(true, false, false));
    }

    @Test
    void afkIsExcluded() {
        assertFalse(ActiveHeadcount.counts(true, true, false), "AFK 중인 출근 경찰은 세지 않는다");
    }

    @Test
    void notWorkingIsExcluded() {
        assertFalse(ActiveHeadcount.counts(false, false, false));
    }

    @Test
    void gracedCountsEvenIfAfkBeforeDisconnect() {
        assertTrue(ActiveHeadcount.counts(true, false, true), "퇴근 유예(접속 종료 유예) 중인 출근자는 센다");
        assertTrue(ActiveHeadcount.counts(true, true, true), "유예는 AFK와 무관하게 센다");
    }
}
