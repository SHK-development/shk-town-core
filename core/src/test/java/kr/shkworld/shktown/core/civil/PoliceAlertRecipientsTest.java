package kr.shkworld.shktown.core.civil;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 경찰 신고 알림 대상 (theft.md T-3): 근무 중인 경찰 + 권한 보유자, 중복 없이, 접속 중인 사람만. */
class PoliceAlertRecipientsTest {
    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();
    private static final UUID C = UUID.randomUUID();
    private static final UUID OFFLINE = UUID.randomUUID();

    @Test
    void onDutyOfficerReceivesWithoutPermission() {
        assertEquals(Set.of(A), PoliceAlertRecipients.of(List.of(A, B), List.of(A), id -> false));
    }

    @Test
    void permissionHolderStillReceives() {
        assertEquals(Set.of(B), PoliceAlertRecipients.of(List.of(A, B), List.of(), id -> id.equals(B)));
    }

    @Test
    void personWithBothIsCountedOnce() {
        var result = PoliceAlertRecipients.of(List.of(A, B, C), List.of(A, B), id -> id.equals(A) || id.equals(C));
        assertEquals(List.of(A, B, C), List.copyOf(result));
    }

    @Test
    void offlineOfficerIsNotARecipient() {
        assertEquals(Set.of(A), PoliceAlertRecipients.of(List.of(A), List.of(A, OFFLINE), id -> false));
    }

    @Test
    void nobodyMatchesGivesEmpty() {
        assertTrue(PoliceAlertRecipients.of(List.of(A, B), List.of(), id -> false).isEmpty());
        assertTrue(PoliceAlertRecipients.of(List.of(), List.of(A), id -> true).isEmpty());
    }
}
