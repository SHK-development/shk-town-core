package kr.shkworld.shktown.core.gm;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 확인 대기: 숫자 → 사유 → 실행 순서를 지키고, 한 번만 실행되며, 시간이 지나면 사라진다. */
class GmPendingActionsTest {
    private static final GmActionSpec GIVE = new GmActionSpec("money-give", "소지금 지급", "소지금 {input}원 지급",
            "shkbank reward {target} {input} admin {reason}", GmActionSpec.Audit.COMMAND, "bank", null,
            GmActionSpec.Input.NUMBER, "지급할 금액");
    private static final GmActionSpec TP = new GmActionSpec("tp", null, null, "tp {target}", GmActionSpec.Audit.GUI,
            "teleport", null, GmActionSpec.Input.NONE, null);

    private final GmPendingActions pending = new GmPendingActions(1_000);
    private final UUID gm = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    @Test
    void numberThenReasonThenTakeOnce() {
        assertEquals(GmPendingActions.Stage.INPUT, pending.start(gm, GIVE, target, "Steve", List.of(), 0).stage());
        assertTrue(pending.current(gm, 0).orElseThrow().awaitsChat());
        // 사유는 숫자보다 먼저 정할 수 없다
        assertEquals(GmPendingActions.Result.NONE, pending.reason(gm, "이벤트 보상", 0));
        assertEquals(GmPendingActions.Result.INVALID, pending.input(gm, "만원", 0));
        assertEquals(GmPendingActions.Result.OK, pending.input(gm, "10,000", 0));
        assertEquals(GmPendingActions.Stage.REASON, pending.current(gm, 0).orElseThrow().stage());
        assertFalse(pending.current(gm, 0).orElseThrow().awaitsChat());
        assertTrue(pending.take(gm, 0).isEmpty()); // 사유 없이 실행하지 않는다

        assertEquals(GmPendingActions.Result.OK, pending.typeReason(gm, 0));
        assertTrue(pending.current(gm, 0).orElseThrow().awaitsChat());
        assertEquals(GmPendingActions.Result.INVALID, pending.reason(gm, "   ", 0));
        assertEquals(GmPendingActions.Result.OK, pending.reason(gm, "  이벤트   보상 ", 0));

        var ready = pending.current(gm, 0).orElseThrow();
        assertEquals(GmPendingActions.Stage.READY, ready.stage());
        assertFalse(ready.awaitsChat());
        assertEquals("소지금 10,000원 지급", ready.content());
        assertEquals("shkbank reward Steve 10000 admin 이벤트 보상", ready.commandLine());
        assertTrue(pending.take(gm, 0).isPresent());
        assertTrue(pending.take(gm, 0).isEmpty()); // 두 번 눌러도 한 번만 실행된다
    }

    @Test
    void newActionReplacesOldAndExpiryDropsIt() {
        pending.start(gm, GIVE, target, "Steve", List.of(), 0);
        pending.start(gm, TP, target, "Steve", List.of(), 0);
        assertEquals(TP, pending.current(gm, 0).orElseThrow().action());
        assertEquals(GmPendingActions.Stage.REASON, pending.current(gm, 0).orElseThrow().stage());

        pending.reason(gm, "신고 확인", 500);
        assertTrue(pending.current(gm, 999).isPresent());
        assertTrue(pending.take(gm, 1_000).isEmpty());
        assertTrue(pending.current(gm, 0).isEmpty()); // 만료되면 지워진다
    }

    @Test
    void pendingIsPerGm() {
        var other = UUID.randomUUID();
        pending.start(gm, TP, target, "Steve", List.of(), 0);

        assertTrue(pending.current(other, 0).isEmpty());
        assertEquals(GmPendingActions.Result.NONE, pending.reason(other, "신고 확인", 0));
        pending.cancel(gm);
        assertTrue(pending.current(gm, 0).isEmpty());
    }

    @Test
    void parsesPositiveWholeNumbersOnly() {
        assertEquals("10000", GmPendingActions.parseNumber(" 10,000 "));
        assertEquals("1", GmPendingActions.parseNumber("1"));
        assertNull(GmPendingActions.parseNumber("0"));
        assertNull(GmPendingActions.parseNumber("-5"));
        assertNull(GmPendingActions.parseNumber("1.5"));
        assertNull(GmPendingActions.parseNumber("1000000000001"));
        assertNull(GmPendingActions.parseNumber(""));
        assertEquals("1,234,567", GmPendingActions.grouped("1234567"));
        assertEquals("abc", GmPendingActions.grouped("abc"));
    }
}
