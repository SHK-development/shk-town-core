package kr.shkworld.shktown.core.common;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static kr.shkworld.shktown.core.common.MaintenanceFlow.Event;
import static kr.shkworld.shktown.core.common.MaintenanceFlow.Phase;
import static kr.shkworld.shktown.core.common.MaintenanceFlow.Start;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 점검 시작 절차 (operations.md 8.1): 켜지기 직전 드레인, 켜진 뒤 게이트 재개방, 외부 취소·미작동 처리. */
class MaintenanceFlowTest {
    static final Instant T0 = Instant.parse("2026-12-19T09:00:00Z");
    static final Duration LEAD = Duration.ofSeconds(30);
    static final String REFUSAL = "곧 점검을 시작해 새 요청을 받지 않습니다";

    /** Maintenance 플러그인 대역: 예약 시각이 지나면 켜진다고 시험에서 직접 바꾼다. */
    static class FakeSwitch implements MaintenanceSwitch {
        boolean timer;
        boolean active;
        int minutes;

        @Override public void startTimer(int minutes) { this.minutes = minutes; timer = true; }
        @Override public void abortTimer() { timer = false; }
        @Override public boolean timerRunning() { return timer; }
        @Override public boolean active() { return active; }
        @Override public void deactivate() { active = false; }

        void fire() { timer = false; active = true; }
    }

    ServiceGate gate = new ServiceGate();
    FakeSwitch maintenance = new FakeSwitch();
    MaintenanceFlow flow = new MaintenanceFlow(gate, maintenance, LEAD, REFUSAL);

    @Test
    void drainsJustBeforeActivationAndReopensGateAfter() {
        assertEquals(Start.STARTED, flow.start("DB 점검", 5, T0));
        assertEquals(5, maintenance.minutes);
        assertEquals(Phase.COUNTDOWN, flow.phase());

        assertEquals(Event.NONE, flow.tick(T0.plusSeconds(269)), "켜지기 30초 전까지는 거래를 막지 않는다");
        assertTrue(gate.accepting());

        assertEquals(Event.DRAIN_STARTED, flow.tick(T0.plusSeconds(270)));
        assertFalse(gate.accepting());
        assertEquals(REFUSAL, gate.refusal(), "점검용 거절 문구");

        maintenance.fire();
        assertEquals(Event.ACTIVATED, flow.tick(T0.plusSeconds(300)));
        assertEquals(Phase.ACTIVE, flow.phase());
        assertTrue(gate.accepting(), "점검 중 접속한 운영진이 작업할 수 있게 연다");
        assertEquals(ServiceGate.DEFAULT_REFUSAL, gate.refusal());

        assertTrue(flow.end());
        assertFalse(maintenance.active);
        assertEquals(Phase.IDLE, flow.phase());
    }

    @Test
    void shortCountdownDrainsImmediately() {
        flow = new MaintenanceFlow(gate, maintenance, Duration.ofSeconds(120), REFUSAL);
        flow.start("긴급", 1, T0);

        assertEquals(Event.DRAIN_STARTED, flow.tick(T0));
    }

    @Test
    void externalAbortReleasesDrain() {
        flow.start(" 서버 이전 ", 1, T0);
        assertEquals("서버 이전", flow.reason().orElseThrow());
        flow.tick(T0.plusSeconds(30));
        assertFalse(gate.accepting());

        maintenance.abortTimer(); // 운영진이 /maintenance aborttimer
        assertEquals(Event.ABORTED_EXTERNALLY, flow.tick(T0.plusSeconds(31)));
        assertTrue(gate.accepting());
        assertEquals(Phase.IDLE, flow.phase());
    }

    @Test
    void cancelAbortsTimerAndReleasesDrain() {
        flow.start("점검", 1, T0);
        flow.tick(T0.plusSeconds(40));

        assertTrue(flow.cancel());
        assertFalse(maintenance.timer);
        assertTrue(gate.accepting());
        assertFalse(flow.cancel(), "예약이 없으면 취소할 것이 없다");
    }

    @Test
    void releasesDrainWhenMaintenanceNeverActivates() {
        flow.start("점검", 1, T0);
        flow.tick(T0.plusSeconds(30));
        // 플러그인 타이머가 끝났다고 말하지 않고 켜지지도 않는 고장

        assertEquals(Event.NONE, flow.tick(T0.plusSeconds(60 + 59)));
        assertEquals(Event.NOT_ACTIVATED, flow.tick(T0.plusSeconds(60 + 60)));
        assertTrue(gate.accepting());
    }

    @Test
    void doesNotTouchShutdownDrain() {
        flow.start("점검", 1, T0);
        gate.beginDrain("안전 종료", T0, Duration.ofSeconds(30)); // /shkstop이 먼저 닫음

        assertEquals(Event.DRAIN_SKIPPED, flow.tick(T0.plusSeconds(30)));
        maintenance.fire();
        flow.tick(T0.plusSeconds(60));

        assertFalse(gate.accepting(), "안전 종료 드레인은 이 절차가 풀지 않는다");
        assertEquals(ServiceGate.DEFAULT_REFUSAL, gate.refusal());
    }

    @Test
    void refusesInvalidOrOverlappingStart() {
        assertEquals(Start.MISSING_REASON, flow.start(" ", 5, T0), "관리 권한 사용은 사유 필수 (POL-101)");
        assertEquals(Start.MISSING_REASON, flow.start(null, 5, T0));
        assertFalse(maintenance.timer);
        assertEquals(Start.INVALID_MINUTES, flow.start("점검", 0, T0));
        assertEquals(Start.INVALID_MINUTES, flow.start("점검", MaintenanceFlow.MAX_MINUTES + 1, T0));

        maintenance.active = true;
        assertEquals(Start.ALREADY_ACTIVE, flow.start("점검", 5, T0));
        maintenance.active = false;

        maintenance.timer = true; // 플러그인 명령으로 이미 예약됨
        assertEquals(Start.ALREADY_SCHEDULED, flow.start("점검", 5, T0));
        maintenance.timer = false;

        gate.beginDrain("안전 종료", T0, Duration.ofSeconds(30));
        assertEquals(Start.GATE_BUSY, flow.start("점검", 5, T0));
    }

    /** QA 039 F1: 점검 직전 차단 중 /shkstop cancel이 와도 차단은 유지되고, 점검이 켜질 때 이 절차가 푼다. */
    @Test
    void shutdownCancelDoesNotReleaseMaintenanceDrain() {
        flow.start("점검", 1, T0);
        assertEquals(Event.DRAIN_STARTED, flow.tick(T0.plusSeconds(30)));

        assertFalse(gate.cancel(ServiceGate.Owner.SHUTDOWN));
        assertFalse(gate.accepting());

        maintenance.fire();
        assertEquals(Event.ACTIVATED, flow.tick(T0.plusSeconds(60)));
        assertTrue(gate.accepting());
    }

    /** QA 039 F3: Maintenance 플러그인 호출이 실패해도 이 절차가 연 차단은 남지 않는다. */
    @Test
    void pluginFailureStillReleasesTheDrain() {
        var broken = new FakeSwitch() {
            boolean failAbort;
            @Override public void abortTimer() {
                if (failAbort) {
                    throw new IllegalStateException("Maintenance 오류");
                }
                super.abortTimer();
            }
        };
        var brokenFlow = new MaintenanceFlow(gate, broken, LEAD, REFUSAL);
        brokenFlow.start("점검", 1, T0);
        brokenFlow.tick(T0.plusSeconds(30));
        assertFalse(gate.accepting());

        broken.failAbort = true;
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, brokenFlow::cancel);
        assertTrue(gate.accepting(), "취소가 실패해도 차단은 풀린다");
        assertEquals(Phase.IDLE, brokenFlow.phase());

        broken.failAbort = false;
        brokenFlow.start("점검", 1, T0);
        brokenFlow.tick(T0.plusSeconds(30));
        brokenFlow.abandon(); // tick이 예외를 낸 경우 명령 쪽이 부른다
        assertTrue(gate.accepting());
        assertEquals(Phase.IDLE, brokenFlow.phase());
    }

    @Test
    void activeEndedOutsideReturnsToIdle() {
        flow.start("점검", 1, T0);
        maintenance.fire();
        flow.tick(T0.plusSeconds(60));
        maintenance.deactivate(); // /maintenance off

        flow.tick(T0.plusSeconds(61));
        assertEquals(Phase.IDLE, flow.phase());
        assertFalse(flow.end(), "이미 꺼져 있으면 끌 것이 없다");
    }
}
