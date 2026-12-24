package kr.shkworld.shktown.core.common;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * 서버의 신규 요청 수락 상태 (operations.md 안전 종료). {@code OPEN → DRAINING → STOPPING}.
 *
 * <p>DRAINING부터는 신규 접속·명령·채집·상점 거래를 받지 않는다. 이미 시작된 거래의 후속 단계는 막지 않는다.
 * DRAINING은 취소해 OPEN으로 되돌릴 수 있고, STOPPING은 되돌릴 수 없다. 상태 읽기는 어느 스레드에서도
 * 안전하다(로그인 이벤트는 비동기 스레드).
 */
public final class ServiceGate {
    /** 문구 파일을 읽기 전·읽지 못했을 때의 기본 거절 문구. 운영 문구는 messages.yml common.draining. */
    public static final String DEFAULT_REFUSAL = "서버 종료를 준비 중이라 새 요청을 받지 않습니다. 잠시 후 다시 이용해 주세요.";

    public enum State { OPEN, DRAINING, STOPPING }

    /** 드레인을 시작한 쪽. 드레인은 시작한 쪽만 취소한다. */
    public enum Owner {
        /** {@code /shkstop} 안전 종료. 끝나면 STOPPING으로 넘어간다. */
        SHUTDOWN,
        /** {@code /shkmaint} 점검 직전 차단 (operations.md 8.1). 점검이 켜지면 푼다. */
        MAINTENANCE
    }

    /**
     * 진행 중인 드레인. {@code refusal}은 이 드레인 동안만 쓰는 거절 문구다(점검 직전 드레인, operations.md 8.1).
     * null이면 기본 문구({@link #refusal(String)})를 쓴다.
     */
    public record Drain(Owner owner, String reason, Instant startedAt, Instant deadline, String refusal) {
        public Drain {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(startedAt, "startedAt");
            Objects.requireNonNull(deadline, "deadline");
        }
    }

    private volatile State state = State.OPEN;
    private volatile Drain drain;
    private volatile String refusal = DEFAULT_REFUSAL;

    /** 신규 요청을 거절할 때 플레이어에게 보여 줄 문구. 드레인에 따로 정한 문구가 있으면 그 문구. */
    public String refusal() {
        var current = drain;
        return current != null && current.refusal() != null ? current.refusal() : refusal;
    }

    public void refusal(String text) {
        refusal = Objects.requireNonNull(text, "text");
    }

    public boolean accepting() {
        return state == State.OPEN;
    }

    public State state() {
        return state;
    }

    public Optional<Drain> drain() {
        return Optional.ofNullable(drain);
    }

    /** 안전 종료 드레인. OPEN일 때만 DRAINING으로 바꾼다. 거절 문구는 기본 문구. */
    public boolean beginDrain(String reason, Instant now, Duration timeout) {
        return beginDrain(Owner.SHUTDOWN, reason, now, timeout, null);
    }

    /** OPEN일 때만 DRAINING으로 바꾼다. {@code refusal}이 null이 아니면 이 드레인 동안 그 문구로 거절한다. */
    public synchronized boolean beginDrain(Owner owner, String reason, Instant now, Duration timeout, String refusal) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("종료 사유가 비어 있습니다.");
        }
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("대기 시간은 0보다 커야 합니다.");
        }
        if (state != State.OPEN) {
            return false;
        }
        drain = new Drain(owner, reason, now, now.plus(timeout), refusal);
        state = State.DRAINING;
        return true;
    }

    /**
     * DRAINING이고 {@code owner}가 시작한 드레인일 때만 OPEN으로 되돌린다. STOPPING은 취소할 수 없다.
     * 점검 직전 차단을 {@code /shkstop cancel}이 풀지 않게 한다.
     */
    public synchronized boolean cancel(Owner owner) {
        if (state != State.DRAINING || drain == null || drain.owner() != owner) {
            return false;
        }
        drain = null;
        state = State.OPEN;
        return true;
    }

    /** 지금 DRAINING이고 {@code owner}가 시작한 드레인인가. */
    public boolean drainingBy(Owner owner) {
        var current = drain;
        return state == State.DRAINING && current != null && current.owner() == owner;
    }

    /** 안전 종료 드레인(DRAINING)일 때만 STOPPING으로 바꾼다. */
    public synchronized boolean beginStopping() {
        if (state != State.DRAINING || drain == null || drain.owner() != Owner.SHUTDOWN) {
            return false;
        }
        state = State.STOPPING;
        return true;
    }

    /** DRAINING이고 마감을 지났는가. */
    public boolean expired(Instant now) {
        var current = drain;
        return state == State.DRAINING && current != null && !now.isBefore(current.deadline());
    }
}
