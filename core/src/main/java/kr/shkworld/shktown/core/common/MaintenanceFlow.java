package kr.shkworld.shktown.core.common;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * 점검 시작 절차 (operations.md 8.1, POL-100 ⑥). 점검 모드 자체는 {@link MaintenanceSwitch}(Maintenance 플러그인)가
 * 켜고, 이 절차는 켜지기 {@code drainLead} 전에 {@link ServiceGate}를 드레인해 새 거래·채집·상점 요청을 막는다.
 * 점검 모드가 켜져 접속자가 나가면 게이트를 다시 연다(점검 중 접속하는 운영진이 작업할 수 있어야 한다).
 *
 * <p>{@code IDLE → COUNTDOWN → DRAINING → ACTIVE → IDLE}. 운영진이 플러그인 명령으로 예약을 직접 취소하면
 * 다음 {@link #tick}에서 알아채고 드레인을 푼다. 게이트는 이 절차가 연 드레인일 때만 푼다(안전 종료 드레인은 건드리지 않음).
 * 메인 스레드에서만 부른다.
 */
public final class MaintenanceFlow {
    /** 예약 시간의 범위(분). */
    public static final int MIN_MINUTES = 1;
    public static final int MAX_MINUTES = 1440;
    /** 예약이 끝났는데도 점검 모드가 켜지지 않을 때 기다리는 여유. 넘기면 드레인을 풀고 IDLE로 돌아간다. */
    public static final Duration ENABLE_GRACE = Duration.ofSeconds(60);

    public enum Phase { IDLE, COUNTDOWN, DRAINING, ACTIVE }

    public enum Start { STARTED, MISSING_REASON, INVALID_MINUTES, ALREADY_ACTIVE, ALREADY_SCHEDULED, GATE_BUSY }

    /** tick이 알리는 변화. 운영 로그에 남긴다. */
    public enum Event { NONE, DRAIN_STARTED, DRAIN_SKIPPED, ACTIVATED, ABORTED_EXTERNALLY, NOT_ACTIVATED }

    private final ServiceGate gate;
    private final MaintenanceSwitch maintenance;
    private Duration drainLead;
    private final String refusal;

    private Phase phase = Phase.IDLE;
    private String reason;
    private Instant end;
    private Instant drainAt;
    private ServiceGate.Drain ownDrain;

    /**
     * @param drainLead 점검이 켜지기 얼마 전에 드레인할지 (0보다 커야 함)
     * @param refusal 드레인 동안 플레이어에게 보여 줄 거절 문구
     */
    public MaintenanceFlow(ServiceGate gate, MaintenanceSwitch maintenance, Duration drainLead, String refusal) {
        this.gate = Objects.requireNonNull(gate, "gate");
        this.maintenance = Objects.requireNonNull(maintenance, "maintenance");
        drainLead(drainLead);
        this.refusal = Objects.requireNonNull(refusal, "refusal");
    }

    /** 드레인 시간을 바꾼다. 이미 예약한 점검의 드레인 시각은 그대로다. */
    public void drainLead(Duration drainLead) {
        if (drainLead.isNegative() || drainLead.isZero()) {
            throw new IllegalArgumentException("드레인 시간은 0보다 커야 합니다.");
        }
        this.drainLead = drainLead;
    }

    /** 점검을 {@code minutes}분 뒤로 예약한다. 관리 권한 사용이라 사유는 필수다 (POL-101). */
    public Start start(String reason, int minutes, Instant now) {
        if (reason == null || reason.isBlank()) {
            return Start.MISSING_REASON;
        }
        if (minutes < MIN_MINUTES || minutes > MAX_MINUTES) {
            return Start.INVALID_MINUTES;
        }
        if (maintenance.active()) {
            return Start.ALREADY_ACTIVE;
        }
        if (phase == Phase.COUNTDOWN || phase == Phase.DRAINING || maintenance.timerRunning()) {
            return Start.ALREADY_SCHEDULED;
        }
        if (!gate.accepting()) {
            return Start.GATE_BUSY;
        }
        maintenance.startTimer(minutes);
        this.reason = reason.trim();
        end = now.plus(Duration.ofMinutes(minutes));
        var lead = end.minus(drainLead);
        drainAt = lead.isBefore(now) ? now : lead;
        phase = Phase.COUNTDOWN;
        return Start.STARTED;
    }

    /** 주기적으로(1초마다) 부른다. */
    public Event tick(Instant now) {
        switch (phase) {
            case COUNTDOWN -> {
                if (maintenance.active()) {
                    phase = Phase.ACTIVE;
                    return Event.ACTIVATED;
                }
                if (!maintenance.timerRunning()) {
                    reset();
                    return Event.ABORTED_EXTERNALLY;
                }
                if (!now.isBefore(drainAt)) {
                    phase = Phase.DRAINING;
                    var timeout = Duration.between(now, end).plus(ENABLE_GRACE);
                    if (gate.beginDrain(ServiceGate.Owner.MAINTENANCE, "점검: " + reason, now, timeout, refusal)) {
                        ownDrain = gate.drain().orElse(null);
                        return Event.DRAIN_STARTED;
                    }
                    return Event.DRAIN_SKIPPED;
                }
                return Event.NONE;
            }
            case DRAINING -> {
                if (maintenance.active()) {
                    releaseGate();
                    phase = Phase.ACTIVE;
                    return Event.ACTIVATED;
                }
                if (!maintenance.timerRunning()) {
                    reset();
                    return Event.ABORTED_EXTERNALLY;
                }
                if (!now.isBefore(end.plus(ENABLE_GRACE))) {
                    reset();
                    return Event.NOT_ACTIVATED;
                }
                return Event.NONE;
            }
            case ACTIVE -> {
                if (!maintenance.active()) {
                    reset();
                }
                return Event.NONE;
            }
            default -> {
                return Event.NONE;
            }
        }
    }

    /** 예약을 취소한다. 예약 중이 아니면 false. */
    public boolean cancel() {
        if (phase != Phase.COUNTDOWN && phase != Phase.DRAINING) {
            return false;
        }
        try {
            if (maintenance.timerRunning()) {
                maintenance.abortTimer();
            }
        } finally {
            reset(); // 플러그인 호출이 실패해도 차단은 푼다
        }
        return true;
    }

    /** 점검 모드를 끈다. 켜져 있지 않으면 false. */
    public boolean end() {
        if (!maintenance.active()) {
            return false;
        }
        try {
            maintenance.deactivate();
        } finally {
            reset();
        }
        return true;
    }

    /**
     * Maintenance 플러그인 호출이 예외를 냈을 때 부른다. 플러그인을 다시 부르지 않고 이 절차가 연 차단만 풀고 IDLE로
     * 돌아간다 (차단이 남아 신규 요청을 계속 막지 않게). 점검 모드 자체의 상태는 {@code /maintenance status}로 확인한다.
     */
    public void abandon() {
        releaseGate();
        phase = Phase.IDLE;
        end = null;
        drainAt = null;
        reason = null;
    }

    public Phase phase() {
        return phase;
    }

    public Optional<String> reason() {
        return Optional.ofNullable(reason);
    }

    /** 점검 모드가 켜질 예정 시각 (예약 중일 때만). */
    public Optional<Instant> scheduledEnd() {
        return phase == Phase.COUNTDOWN || phase == Phase.DRAINING ? Optional.of(end) : Optional.empty();
    }

    private void reset() {
        releaseGate();
        phase = Phase.IDLE;
        end = null;
        drainAt = null;
        boolean active;
        try {
            active = maintenance.active();
        } catch (RuntimeException e) {
            active = false;
        }
        if (!active) {
            reason = null;
        }
    }

    /** 이 절차가 연 드레인이 아직 그대로일 때만 연다. */
    private void releaseGate() {
        if (ownDrain != null && gate.drain().orElse(null) == ownDrain) {
            gate.cancel(ServiceGate.Owner.MAINTENANCE);
        }
        ownDrain = null;
    }
}
