package kr.shkworld.shktown.core.cityhall;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 시청 택시권 사용 규칙 (CITYHALL-REQ-016): 근무·대기구역 조건, 연타(진행 중)·쿨다운, 이동 도중 접속 종료. */
class TaxiTicketsTest {
    private static final long COOLDOWN = 5_000;
    private final UUID staff = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final TaxiTickets tickets = new TaxiTickets(COOLDOWN);

    private static TaxiTickets.Started started(TaxiTickets.Decision decision) {
        return assertInstanceOf(TaxiTickets.Started.class, decision);
    }

    private static TaxiTickets.Refused refused(TaxiTickets.Decision decision, TaxiTickets.Reason reason) {
        var refused = assertInstanceOf(TaxiTickets.Refused.class, decision);
        assertEquals(reason, refused.reason());
        return refused;
    }

    @Test
    void onDutyStaffWithDestinationMayStart() {
        started(tickets.begin(staff, 1_000, true, true));
        assertEquals(1, tickets.pendingCount());
    }

    @Test
    void offDutyOrOtherAgencyIsRefusedAndNothingIsRecorded() {
        refused(tickets.begin(staff, 1_000, false, true), TaxiTickets.Reason.NOT_ON_DUTY);
        assertEquals(0, tickets.pendingCount(), "거절된 시도는 진행 중으로 남지 않는다");
        started(tickets.begin(staff, 1_001, true, true), "거절이 쿨다운을 걸지 않는다");
    }

    @Test
    void missingDestinationIsRefusedWithoutCooldown() {
        refused(tickets.begin(staff, 1_000, true, false), TaxiTickets.Reason.NO_DESTINATION);
        started(tickets.begin(staff, 1_001, true, true));
    }

    @Test
    void offDutyIsReportedBeforeMissingDestination() {
        refused(tickets.begin(staff, 1_000, false, false), TaxiTickets.Reason.NOT_ON_DUTY);
    }

    @Test
    void secondRequestWhileMovingIsBusy() {
        started(tickets.begin(staff, 1_000, true, true));
        refused(tickets.begin(staff, 1_000, true, true), TaxiTickets.Reason.BUSY);
        started(tickets.begin(other, 1_000, true, true)); // 다른 사람은 막지 않는다
    }

    @Test
    void cooldownRunsFromTheStartAndReportsTheRemainingTime() {
        var first = started(tickets.begin(staff, 1_000, true, true));
        assertTrue(tickets.finish(staff, first.token()));
        var again = refused(tickets.begin(staff, 3_000, true, true), TaxiTickets.Reason.COOLDOWN);
        assertEquals(3_000, again.cooldownLeftMillis());
        started(tickets.begin(staff, 1_000 + COOLDOWN, true, true));
    }

    @Test
    void failedMoveDoesNotResetTheCooldown() {
        // 실패해도(안전한 자리 없음 등) 연타로 청크를 계속 불러오지 않는다. 취소나 되돌림으로 풀리는 것은 없다.
        var first = started(tickets.begin(staff, 1_000, true, true));
        tickets.finish(staff, first.token());
        refused(tickets.begin(staff, 1_001, true, true), TaxiTickets.Reason.COOLDOWN);
    }

    @Test
    void zeroCooldownAllowsBackToBackUseAfterTheMoveEnds() {
        var instant = new TaxiTickets(0);
        var first = started(instant.begin(staff, 1_000, true, true));
        refused(instant.begin(staff, 1_000, true, true), TaxiTickets.Reason.BUSY);
        assertTrue(instant.finish(staff, first.token()));
        started(instant.begin(staff, 1_000, true, true));
        assertThrows(IllegalArgumentException.class, () -> new TaxiTickets(-1));
    }

    @Test
    void finishWithAWrongTokenChangesNothing() {
        var first = started(tickets.begin(staff, 1_000, true, true));
        assertFalse(tickets.finish(staff, first.token() + 1));
        assertFalse(tickets.finish(other, first.token()));
        assertEquals(1, tickets.pendingCount());
        assertTrue(tickets.finish(staff, first.token()));
        assertFalse(tickets.finish(staff, first.token()), "같은 이동의 결과는 한 번만 처리된다");
    }

    @Test
    void quitWhileMovingTellsTheCallerToRefundExactlyOnce() {
        var first = started(tickets.begin(staff, 1_000, true, true));
        assertTrue(tickets.quit(staff), "이동이 끝나기 전에 나가면 택시권을 돌려줄 차례");
        assertFalse(tickets.finish(staff, first.token()), "이어 오는 이동 결과는 다시 환불하지 않는다");
        assertFalse(tickets.quit(staff));
    }

    @Test
    void quitWithoutPendingMoveRefundsNothing() {
        var first = started(tickets.begin(staff, 1_000, true, true));
        tickets.finish(staff, first.token());
        assertFalse(tickets.quit(staff));
        assertEquals(0, tickets.pendingCount());
    }

    @Test
    void staleResultAfterRejoinDoesNotClearTheNewMove() {
        var old = started(tickets.begin(staff, 1_000, true, true));
        tickets.quit(staff);
        var fresh = started(tickets.begin(staff, 1_100, true, true));
        assertFalse(tickets.finish(staff, old.token()), "나가기 전 이동의 늦은 결과");
        assertEquals(1, tickets.pendingCount());
        assertTrue(tickets.finish(staff, fresh.token()));
    }

    private static void started(TaxiTickets.Decision decision, String message) {
        assertInstanceOf(TaxiTickets.Started.class, decision, message);
    }
}
