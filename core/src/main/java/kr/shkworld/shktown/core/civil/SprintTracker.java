package kr.shkworld.shktown.core.civil;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 전력질주 입력 판정과 대기시간 (CIVIL-REQ-025). Shift를 누른 순간마다 {@link #tap}을 부르면, 정해진 시간 안에 정해진 횟수가
 * 모였을 때 발동한다. 발동하면 효과 시간 + 대기 시간 동안 다시 발동하지 않는다. 상태는 메모리에만 있다(서버를 재시작하면 초기화).
 * 시각은 호출자가 준다(밀리초). 메인 스레드 전용.
 */
public final class SprintTracker {
    public enum Result {
        /** 아직 횟수가 모자라다(또는 대기시간 안의 평범한 Shift). */
        COUNTED,
        /** 발동했다. 효과를 준다. */
        ACTIVATED,
        /** 횟수는 채웠지만 대기 중이다. */
        COOLING
    }

    private static final class State {
        final ArrayDeque<Long> taps = new ArrayDeque<>();
        /** 효과가 끝나는 시각. */
        long activeUntil;
        /** 다시 발동할 수 있는 시각. */
        long readyAt;
    }

    private PoliceRules.Sprint sprint;
    private final Map<UUID, State> states = new HashMap<>();

    public SprintTracker(PoliceRules.Sprint sprint) {
        this.sprint = sprint;
    }

    /** 규칙을 바꾼다. 이미 발동한 효과와 대기시간은 그대로 둔다. */
    public void rules(PoliceRules.Sprint next) {
        sprint = next;
    }

    public Result tap(UUID id, long now) {
        var state = states.computeIfAbsent(id, ignored -> new State());
        while (!state.taps.isEmpty() && now - state.taps.peekFirst() > sprint.tapWindowMs()) {
            state.taps.pollFirst();
        }
        state.taps.addLast(now);
        if (state.taps.size() < sprint.taps()) {
            return Result.COUNTED;
        }
        state.taps.clear(); // 한 번 채우면 처음부터: 길게 눌러 둔 입력이 연달아 발동하지 않는다
        if (now < state.readyAt) {
            return Result.COOLING;
        }
        state.activeUntil = now + sprint.durationMs();
        state.readyAt = now + sprint.totalMs();
        return Result.ACTIVATED;
    }

    /** 효과가 아직 남아 있는가. */
    public boolean active(UUID id, long now) {
        var state = states.get(id);
        return state != null && now < state.activeUntil;
    }

    /** 다시 쓸 수 있을 때까지 남은 시간(밀리초). 쓸 수 있으면 0. */
    public long remainingMs(UUID id, long now) {
        var state = states.get(id);
        return state == null ? 0 : Math.max(0, state.readyAt - now);
    }

    /**
     * 효과만 끝낸다 (퇴근). 대기시간은 그대로 둔다: 퇴근·출근을 반복해 대기시간을 건너뛰지 못하게 한다.
     *
     * @return 효과가 남아 있었으면 true (호출자가 포션 효과를 지운다)
     */
    public boolean stop(UUID id, long now) {
        var state = states.get(id);
        if (state == null) {
            return false;
        }
        boolean wasActive = now < state.activeUntil;
        state.activeUntil = 0;
        state.taps.clear();
        return wasActive;
    }

    /** 접속 종료: 입력 기록을 버리고, 대기시간이 끝났으면 상태도 지운다 (대기 중이면 다시 접속해도 이어진다). */
    public void release(UUID id, long now) {
        var state = states.get(id);
        if (state == null) {
            return;
        }
        state.taps.clear();
        if (now >= state.readyAt) {
            states.remove(id);
        }
    }
}
