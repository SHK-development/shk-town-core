package kr.shkworld.shktown.core.medical;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 119 신고 상태 (의료대원 기획서 사, medical.md MEDICAL-REQ-001~008). */
class EmergencyCallsTest {
    private final EmergencyCalls calls = new EmergencyCalls(30_000);
    private final UUID target = UUID.randomUUID();
    private final UUID friend = UUID.randomUUID();
    private final UUID medicB = UUID.randomUUID();
    private final UUID medicC = UUID.randomUUID();

    @Test
    void oneCallPerTargetAndOneMedicPerCall() {
        assertEquals(EmergencyCalls.Opened.OPENED, calls.open(target, target, target, 30_000, 0));
        assertEquals(EmergencyCalls.Opened.ALREADY_OPEN, calls.open(target, friend, friend, 30_000, 1));
        assertEquals(EmergencyCalls.Accepted.ACCEPTED, calls.accept(target, medicB));
        assertEquals(EmergencyCalls.Accepted.TAKEN, calls.accept(target, medicC), "담당은 한 명");
        assertEquals(medicB, calls.call(target).orElseThrow().assignee());
    }

    @Test
    void rejectRefundsInFullAndBlocksReportFor30Seconds() {
        calls.open(target, friend, friend, 30_000, 0);
        var closed = calls.reject(target, 1_000).orElseThrow();
        assertTrue(closed.refund());
        assertEquals(friend, closed.call().payer(), "환불은 실제로 낸 사람(대리 신고자)에게");
        assertEquals(EmergencyCalls.Opened.COOLDOWN, calls.canOpen(target, 30_999));
        assertEquals(EmergencyCalls.Opened.OPENED, calls.canOpen(target, 31_000));
    }

    @Test
    void releasedCallIsResentWithoutNewFeeOrCooldown() {
        calls.open(target, target, target, 30_000, 0);
        calls.accept(target, medicB);
        var released = calls.release(medicB);
        assertEquals(1, released.size());
        assertFalse(calls.call(target).orElseThrow().assigned(), "담당만 풀리고 신고는 남는다");
        assertEquals(30_000, calls.call(target).orElseThrow().fee(), "추가 비용 없음");
        assertEquals(1, calls.unassigned().size());
        assertEquals(EmergencyCalls.Accepted.ACCEPTED, calls.accept(target, medicC), "대기 없이 다른 대원이 수락");
    }

    @Test
    void onlyRescueSettlesEverythingElseRefunds() {
        calls.open(target, target, target, 30_000, 0);
        assertFalse(calls.close(target, EmergencyCalls.End.RESCUED).orElseThrow().refund());
        for (var reason : new EmergencyCalls.End[]{EmergencyCalls.End.TARGET_DIED, EmergencyCalls.End.NO_ACTIVE_MEDIC,
                EmergencyCalls.End.RESCUED_BY_OTHER, EmergencyCalls.End.TARGET_LEFT}) {
            calls.open(target, target, target, 30_000, 0);
            assertTrue(calls.close(target, reason).orElseThrow().refund(), reason.name());
        }
        assertTrue(calls.close(target, EmergencyCalls.End.RESCUED).isEmpty(), "이미 끝난 신고는 다시 끝나지 않는다");
    }

    @Test
    void noActiveMedicClosesAllCallsWithRefund() {
        var other = UUID.randomUUID();
        calls.open(target, target, target, 30_000, 0);
        calls.open(other, friend, friend, 30_000, 0);
        var closed = calls.closeAll(EmergencyCalls.End.NO_ACTIVE_MEDIC);
        assertEquals(2, closed.size());
        assertTrue(closed.stream().allMatch(EmergencyCalls.Closed::refund));
        assertEquals(0, calls.size());
        assertEquals(EmergencyCalls.Opened.OPENED, calls.canOpen(target, 1), "거절이 아니면 재신고 대기 없음");
    }

    @Test
    void boardListsOldestFirstWithStateSeenByTheViewer() {
        calls.open(friend, friend, friend, 30_000, 2_000);
        calls.open(target, target, target, 30_000, 1_000);
        UUID third = UUID.randomUUID();
        calls.open(third, third, third, 30_000, 3_000);
        calls.accept(target, medicB);
        calls.accept(third, medicC);

        var board = calls.board();
        assertEquals(java.util.List.of(target, friend, third), board.stream().map(EmergencyCalls.Call::target).toList(),
                "접수 순서(오래된 순), 담당 여부와 상관없이");
        assertEquals(EmergencyCalls.BoardState.MINE, EmergencyCalls.boardState(board.get(0), medicB));
        assertEquals(EmergencyCalls.BoardState.TAKEN, EmergencyCalls.boardState(board.get(0), medicC));
        assertEquals(EmergencyCalls.BoardState.OPEN, EmergencyCalls.boardState(board.get(1), medicB));
        assertEquals(EmergencyCalls.BoardState.TAKEN, EmergencyCalls.boardState(board.get(2), medicB));
    }

    @Test
    void aNewRejectCooldownLeavesRunningOnesAlone() {
        calls.open(target, friend, friend, 30_000, 0);
        calls.reject(target, 1_000);
        calls.rejectCooldown(5_000);
        assertEquals(EmergencyCalls.Opened.COOLDOWN, calls.canOpen(target, 30_999));
        calls.open(target, friend, friend, 30_000, 31_000);
        calls.reject(target, 32_000);
        assertEquals(EmergencyCalls.Opened.OPENED, calls.canOpen(target, 37_000));
    }
}
