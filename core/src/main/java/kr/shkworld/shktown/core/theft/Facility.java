package kr.shkworld.shktown.core.theft;

import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 절도 시설 한 곳(자판기·주택)의 개방 상태 (절도 기획서 §3.마·사). 시각은 밀리초 단위 단조 시계를 받는다.
 * 대기 → (락픽 성공) 개방: 유지시간 동안 공유 절도 기회 → 폐쇄: 재생성 대기 → 대기. 기회를 다 써도 폐쇄는 유지시간이 끝날 때다.
 * 메인 스레드에서만 쓴다.
 */
public final class Facility {
    public enum State { READY, OPEN, REGENERATING }

    /**
     * @param openMillis  개방 유지시간
     * @param regenMillis 폐쇄 뒤 재생성 대기시간
     * @param chances     개방 한 회차의 공유 절도 기회
     */
    public record Timing(long openMillis, long regenMillis, int chances) {
        public Timing {
            if (openMillis <= 0 || regenMillis < 0 || chances < 1) {
                throw new IllegalArgumentException("시설 시간·기회 값이 잘못되었습니다");
            }
        }
    }

    private final String id;
    private final Supplier<Timing> timingNow;
    private final LongSupplier regenMillisNow;
    /** 이번 회차의 시간·기회. */
    private Timing timing;
    private long regenMillis;
    private UUID opener;
    private long openedAt;
    private int chancesLeft;
    private boolean everOpened;

    public Facility(String id, Timing timing) {
        this(id, () -> timing, timing::regenMillis);
    }

    /**
     * @param timingNow      시간·기회 설정을 그때그때 알려 준다 (설정 다시 읽기 반영용).
     * @param regenMillisNow 재생성 대기시간을 그때그때 알려 준다 (시간 배율 반영용). 둘 다 개방할 때 한 번 읽어 그 회차에 쓰므로,
     *                       값이 바뀌어도 이미 열린 회차의 재생성은 이전 값으로 끝나고 다음 회차부터 바뀐다.
     */
    public Facility(String id, Supplier<Timing> timingNow, LongSupplier regenMillisNow) {
        this.id = id;
        this.timingNow = timingNow;
        this.timing = timingNow.get();
        this.regenMillisNow = regenMillisNow;
        this.regenMillis = timing.regenMillis();
    }

    public String id() {
        return id;
    }

    public State state(long now) {
        if (!everOpened) {
            return State.READY;
        }
        long closesAt = openedAt + timing.openMillis();
        if (now < closesAt) {
            return State.OPEN;
        }
        return now < closesAt + regenMillis ? State.REGENERATING : State.READY;
    }

    /** 락픽 판정 전에 확인한다: 대기 상태일 때만 락픽을 쓸 수 있다. */
    public boolean lockable(long now) {
        return state(now) == State.READY;
    }

    /** 락픽 개방 성공. 대기 상태가 아니면 false (그 사이 다른 사람이 열었다). */
    public boolean open(UUID player, long now) {
        if (!lockable(now)) {
            return false;
        }
        opener = player;
        openedAt = now;
        timing = timingNow.get();
        regenMillis = Math.max(0, regenMillisNow.getAsLong());
        chancesLeft = timing.chances();
        everOpened = true;
        return true;
    }

    /** 이번 회차를 연 사람. 개방 중이 아니면 없다. */
    public Optional<UUID> opener(long now) {
        return state(now) == State.OPEN ? Optional.of(opener) : Optional.empty();
    }

    public int chancesLeft(long now) {
        return state(now) == State.OPEN ? chancesLeft : 0;
    }

    /** 미니게임 성공 시 기회 1회를 쓴다. 기회가 없거나 닫혔으면 false (경험치·판정 없음). */
    public boolean useChance(long now) {
        if (chancesLeft(now) <= 0) {
            return false;
        }
        chancesLeft--;
        return true;
    }

    /** 개방이 끝나는 시각 (개방 중일 때). */
    public long closesAt() {
        return openedAt + timing.openMillis();
    }

    /** 재생성이 끝나는 시각 (한 번이라도 열린 뒤). */
    public long readyAt() {
        return openedAt + timing.openMillis() + regenMillis;
    }
}
