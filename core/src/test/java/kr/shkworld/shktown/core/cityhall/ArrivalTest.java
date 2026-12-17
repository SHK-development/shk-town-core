package kr.shkworld.shktown.core.cityhall;

import kr.shkworld.shktown.core.cityhall.Arrival.Stage;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 전입 대기 규칙 (CITYHALL-AC-002~004). */
class ArrivalTest {
    private static final long MIN = 60_000;
    private static final long WAIT = 5 * MIN;
    private final UUID player = UUID.randomUUID();

    @Test
    void tutorialEndWaitsOnlyWhenStaffIsOnDuty() {
        assertEquals(Stage.WAITING, Arrival.start(player, 1, 0).stage());
        assertEquals(Stage.ADVANCED, Arrival.start(player, 0, 0).stage(), "AC-003: 공무원 0명이면 즉시 심화");
    }

    @Test
    void waitingAdvancesAfterFiveMinutesCountingOfflineTime() {
        var waiting = Arrival.start(player, 2, 0);
        assertFalse(waiting.shouldAdvance(2, WAIT - 1, WAIT));
        assertTrue(waiting.shouldAdvance(2, WAIT, WAIT));
        // AC-004: 대기 2분에 나가 4분 뒤 재접속 → 6분 경과, 즉시 심화
        assertTrue(waiting.shouldAdvance(2, 6 * MIN, WAIT));
        assertEquals(3 * MIN, waiting.remainingMillis(2 * MIN, WAIT));
    }

    @Test
    void waitingAdvancesAsSoonAsNoStaffIsLeft() {
        assertTrue(Arrival.start(player, 1, 0).shouldAdvance(0, 10_000, WAIT), "AC-003: 대기 중 공무원 0명");
    }

    @Test
    void finishedArrivalsNeverMove() {
        var guided = Arrival.start(player, 1, 0).to(Stage.GUIDED);
        assertFalse(guided.shouldAdvance(0, 10 * MIN, WAIT));
        assertEquals(0, guided.remainingMillis(0, WAIT));
        assertTrue(guided.stage().done());
    }
}
