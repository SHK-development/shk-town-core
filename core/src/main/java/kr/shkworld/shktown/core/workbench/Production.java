package kr.shkworld.shktown.core.workbench;

import java.util.Objects;
import java.util.Optional;

/**
 * 한 플레이어의 화로식 반복 생산 진행 (메인 스레드에서만 쓴다). 틱을 쌓다가 한 주기가 차면 호출자가 재료 차감·지급을
 * 하고 {@link #completeCycle}을 부른다. 차감·지급 전에는 아무것도 바뀌지 않으므로 어느 시점에 멈춰도 손실이 없다.
 */
public final class Production {
    public enum State { IDLE, RUNNING, STOPPED }

    private Recipe recipe;
    private long cycleTicks;
    private long elapsed;
    private State state = State.IDLE;
    private StopReason reason;
    private int produced;
    private int failed;
    private Boolean lastSuccess;

    public Optional<Recipe> recipe() {
        return Optional.ofNullable(recipe);
    }

    /** 레시피를 고른다. 진행 중이면 멈추지 않는다 (호출자가 먼저 멈춘다). 이번 작업 집계를 0으로 한다. */
    public void select(Recipe recipe, long cycleTicks) {
        if (state == State.RUNNING) {
            throw new IllegalStateException("생산 중에는 레시피를 바꿀 수 없습니다.");
        }
        this.recipe = Objects.requireNonNull(recipe);
        this.cycleTicks = Math.max(1, cycleTicks);
        this.elapsed = 0;
        this.produced = 0;
        this.failed = 0;
        this.lastSuccess = null;
        this.state = State.IDLE;
        this.reason = null;
    }

    public void start() {
        if (recipe == null) {
            throw new IllegalStateException("레시피를 먼저 골라야 합니다.");
        }
        if (state != State.RUNNING) {
            elapsed = 0;
            state = State.RUNNING;
            reason = null;
        }
    }

    /** 다음 주기부터 쓸 시간. 주기 중간에는 바꾸지 않는다 (버프가 켜지거나 꺼져도 시작한 주기는 그 시간대로 끝난다). */
    public void cycleTicks(long ticks) {
        if (elapsed == 0) {
            cycleTicks = Math.max(1, ticks);
        }
    }

    /** 진행 중인 주기는 버린다 (아직 아무것도 차감하지 않았다). */
    public void stop(StopReason reason) {
        if (state == State.RUNNING) {
            state = State.STOPPED;
            this.reason = Objects.requireNonNull(reason);
            elapsed = 0;
        }
    }

    /** @return 이번 진행으로 한 주기가 찼으면 true (호출자가 생산을 처리하고 {@link #completeCycle}을 부른다) */
    /**
     * 시작하지 못한 이유를 상태로 남긴다 (진행 중이 아닐 때만). 화면이 채팅을 볼 수 없어도 멈춘 이유를 표시할 수 있다.
     */
    public void refuse(StopReason reason) {
        if (state != State.RUNNING) {
            state = State.STOPPED;
            this.reason = Objects.requireNonNull(reason);
            elapsed = 0;
        }
    }

    public boolean advance(long ticks) {
        if (state != State.RUNNING) {
            return false;
        }
        elapsed = Math.min(cycleTicks, elapsed + ticks);
        return elapsed >= cycleTicks;
    }

    public void completeCycle(boolean success) {
        if (success) {
            produced++;
        } else {
            failed++;
        }
        lastSuccess = success;
        elapsed = 0;
    }

    public State state() {
        return state;
    }

    public Optional<StopReason> reason() {
        return Optional.ofNullable(reason);
    }

    public double progress() {
        return state == State.RUNNING && cycleTicks > 0 ? (double) elapsed / cycleTicks : 0;
    }

    public long elapsedTicks() {
        return elapsed;
    }

    public long cycleTicks() {
        return cycleTicks;
    }

    public int produced() {
        return produced;
    }

    public int failed() {
        return failed;
    }

    public Optional<Boolean> lastSuccess() {
        return Optional.ofNullable(lastSuccess);
    }
}
