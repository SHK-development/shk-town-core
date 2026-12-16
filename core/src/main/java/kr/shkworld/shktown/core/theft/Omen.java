package kr.shkworld.shktown.core.theft;

/**
 * 한 플레이어의 흉조 남은 시간 (절도 기획서 §3.카). 새 범죄는 남은 시간과 그 범죄의 지속시간 중 긴 쪽으로 갱신하고 합산하지 않는다.
 * 절도 대상 주택 안에서는 멈춘다.
 */
public final class Omen {
    private long remaining;
    private long since;
    private boolean paused;

    /** 남은 시간 (밀리초). */
    public long remaining(long now) {
        return paused ? remaining : Math.max(0, remaining - (now - since));
    }

    public boolean active(long now) {
        return remaining(now) > 0;
    }

    public void apply(long duration, long now) {
        long left = remaining(now);
        remaining = Math.max(left, duration);
        since = now;
    }

    public void pause(long now) {
        if (!paused) {
            remaining = remaining(now);
            paused = true;
        }
    }

    public void resume(long now) {
        if (paused) {
            paused = false;
            since = now;
        }
    }

    public void clear() {
        remaining = 0;
        paused = false;
    }
}
