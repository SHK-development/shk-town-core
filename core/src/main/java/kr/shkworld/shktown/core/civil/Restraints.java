package kr.shkworld.shktown.core.civil;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 경찰 도구로 움직이지 못하는 사람 (CIVIL-REQ-031·032). 메모리에만 있어 접속을 끊거나 서버를 다시 켜면 풀린다.
 * 메인 스레드에서만 쓴다. 시각은 모두 밀리초다.
 */
public final class Restraints {
    public enum State {
        FREE,
        /** 전기충격기나 테이저건에 맞았다. */
        HELPLESS,
        /** 수갑으로 체포됐다. */
        ARRESTED
    }

    /** 수갑을 채울 수 있는가. */
    public enum Cuffing { ALLOWED, ALREADY_ARRESTED, NOT_HELPLESS, NO_OMEN }

    private record Hold(State state, long until) {}

    private final Map<UUID, Hold> holds = new HashMap<>();

    public State state(UUID player, long now) {
        var hold = holds.get(player);
        if (hold == null) {
            return State.FREE;
        }
        if (hold.until() <= now) {
            holds.remove(player);
            return State.FREE;
        }
        return hold.state();
    }

    /** 풀릴 때까지 남은 시간. 묶여 있지 않으면 0. */
    public long remaining(UUID player, long now) {
        return state(player, now) == State.FREE ? 0 : holds.get(player).until() - now;
    }

    /** 무방비로 만든다. 체포된 사람의 남은 시간은 바꾸지 않는다. */
    public void stun(UUID player, long until, long now) {
        if (state(player, now) != State.ARRESTED) {
            holds.put(player, new Hold(State.HELPLESS, until));
        }
    }

    public void arrest(UUID player, long until) {
        holds.put(player, new Hold(State.ARRESTED, until));
    }

    /** 무방비이거나 기절한 사람 가운데 흉조가 걸린 사람만 체포한다. */
    public Cuffing cuffing(UUID player, boolean fainted, boolean omened, long now) {
        var state = state(player, now);
        if (state == State.ARRESTED) {
            return Cuffing.ALREADY_ARRESTED;
        }
        if (state != State.HELPLESS && !fainted) {
            return Cuffing.NOT_HELPLESS;
        }
        return omened ? Cuffing.ALLOWED : Cuffing.NO_OMEN;
    }

    public void release(UUID player) {
        holds.remove(player);
    }

    /** 묶여 있을 수 있는 사람. 이미 풀렸는지는 {@link #state}로 본다. */
    public java.util.Set<UUID> players() {
        return java.util.Set.copyOf(holds.keySet());
    }
}
