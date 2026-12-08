package kr.shkworld.shktown.platform.lifecycle;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static kr.shkworld.shktown.platform.lifecycle.ServiceGate.State.DRAINING;
import static kr.shkworld.shktown.platform.lifecycle.ServiceGate.State.OPEN;
import static kr.shkworld.shktown.platform.lifecycle.ServiceGate.State.STOPPING;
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
        assertTrue(gate.cancel());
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
        assertFalse(gate.cancel(), "종료 중에는 취소 불가");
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
}
