package kr.shkworld.shktown.core.common;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static kr.shkworld.shktown.core.common.ServiceGate.State.DRAINING;
import static kr.shkworld.shktown.core.common.ServiceGate.State.OPEN;
import static kr.shkworld.shktown.core.common.ServiceGate.State.STOPPING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 안전 종료 상태 전이 (S9 H1). 신규 요청은 OPEN에서만 받고, STOPPING은 되돌릴 수 없다. */
class ServiceGateTest {
    static final Instant T0 = Instant.parse("2026-12-08T00:00:00Z");
    static final Duration TIMEOUT = Duration.ofSeconds(30);

    ServiceGate gate = new ServiceGate();

    @Test
    void drainingRefusesNewRequestsAndCanBeCancelled() {
        assertTrue(gate.accepting());

        assertTrue(gate.beginDrain("점검", T0, TIMEOUT));

        assertEquals(DRAINING, gate.state());
        assertFalse(gate.accepting());
        assertEquals(T0.plus(TIMEOUT), gate.drain().orElseThrow().deadline());
        assertFalse(gate.beginDrain("두 번째", T0, TIMEOUT), "이미 준비 중이면 다시 시작하지 않음");
        assertTrue(gate.cancel(ServiceGate.Owner.SHUTDOWN));
        assertEquals(OPEN, gate.state());
        assertTrue(gate.accepting());
        assertTrue(gate.drain().isEmpty());
    }

    @Test
    void stoppingIsFinal() {
        assertFalse(gate.beginStopping(), "OPEN에서 바로 종료하지 않음");
        gate.beginDrain("점검", T0, TIMEOUT);

        assertTrue(gate.beginStopping());

        assertEquals(STOPPING, gate.state());
        assertFalse(gate.accepting());
        assertFalse(gate.cancel(ServiceGate.Owner.SHUTDOWN), "종료 중에는 취소 불가");
        assertFalse(gate.beginDrain("다시", T0, TIMEOUT));
        assertFalse(gate.beginStopping(), "종료 처리는 한 번만");
    }

    @Test
    void expiresOnlyWhileDrainingAtOrAfterDeadline() {
        assertFalse(gate.expired(T0.plus(Duration.ofDays(1))), "OPEN은 마감이 없음");
        gate.beginDrain("점검", T0, TIMEOUT);

        assertFalse(gate.expired(T0.plus(TIMEOUT).minusMillis(1)));
        assertTrue(gate.expired(T0.plus(TIMEOUT)));
        gate.beginStopping();
        assertFalse(gate.expired(T0.plus(TIMEOUT)), "종료 중에는 다시 마감 처리하지 않음");
    }

    @Test
    void rejectsBlankReasonAndNonPositiveTimeout() {
        assertThrows(IllegalArgumentException.class, () -> gate.beginDrain(" ", T0, TIMEOUT));
        assertThrows(IllegalArgumentException.class, () -> gate.beginDrain("점검", T0, Duration.ZERO));
        assertEquals(OPEN, gate.state());
    }

    /** QA 039 F1: 점검 직전 차단은 /shkstop cancel이 풀지 않고, 안전 종료로 넘어가지도 않는다. */
    @Test
    void onlyTheOwnerCancelsADrain() {
        assertTrue(gate.beginDrain(ServiceGate.Owner.MAINTENANCE, "점검: DB", T0, TIMEOUT, "점검 문구"));
        assertTrue(gate.drainingBy(ServiceGate.Owner.MAINTENANCE));
        assertFalse(gate.drainingBy(ServiceGate.Owner.SHUTDOWN));

        assertFalse(gate.cancel(ServiceGate.Owner.SHUTDOWN), "안전 종료 취소가 점검 차단을 풀지 않는다");
        assertFalse(gate.beginStopping(), "점검 차단은 종료 단계로 넘어가지 않는다");
        assertFalse(gate.beginDrain("안전 종료", T0, TIMEOUT));
        assertEquals(ServiceGate.State.DRAINING, gate.state());
        assertEquals("점검 문구", gate.refusal());

        assertTrue(gate.cancel(ServiceGate.Owner.MAINTENANCE));
        assertTrue(gate.accepting());
        assertFalse(gate.drainingBy(ServiceGate.Owner.MAINTENANCE));

        assertTrue(gate.beginDrain("안전 종료", T0, TIMEOUT));
        assertFalse(gate.cancel(ServiceGate.Owner.MAINTENANCE), "점검 절차가 안전 종료를 풀지 않는다");
        assertTrue(gate.drainingBy(ServiceGate.Owner.SHUTDOWN));
    }
}
