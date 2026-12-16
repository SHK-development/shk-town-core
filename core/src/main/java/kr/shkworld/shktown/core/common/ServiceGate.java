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

    /** 진행 중인 종료 준비. */
    public record Drain(String reason, Instant startedAt, Instant deadline) {
        public Drain {
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(startedAt, "startedAt");
            Objects.requireNonNull(deadline, "deadline");
        }
    }

    private volatile State state = State.OPEN;
    private volatile Drain drain;
    private volatile String refusal = DEFAULT_REFUSAL;

    /** 신규 요청을 거절할 때 플레이어에게 보여 줄 문구. */
    public String refusal() {
        return refusal;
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

    /** OPEN일 때만 DRAINING으로 바꾼다. */
    public synchronized boolean beginDrain(String reason, Instant now, Duration timeout) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("종료 사유가 비어 있습니다.");
        }
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("대기 시간은 0보다 커야 합니다.");
        }
        if (state != State.OPEN) {
            return false;
        }
        drain = new Drain(reason, now, now.plus(timeout));
        state = State.DRAINING;
        return true;
    }

    /** DRAINING일 때만 OPEN으로 되돌린다. STOPPING은 취소할 수 없다. */
    public synchronized boolean cancel() {
        if (state != State.DRAINING) {
            return false;
        }
        drain = null;
        state = State.OPEN;
        return true;
    }

    /** DRAINING일 때만 STOPPING으로 바꾼다. */
    public synchronized boolean beginStopping() {
        if (state != State.DRAINING) {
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
