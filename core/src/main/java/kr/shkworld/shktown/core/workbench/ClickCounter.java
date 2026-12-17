package kr.shkworld.shktown.core.workbench;

/**
 * 클릭 조리(도마·믹싱볼, COOK-REQ-010)의 한 플레이어 클릭 상태기계 (메인 스레드에서만 쓴다). 작업대를 좌클릭할 때마다
 * {@link #click}을 부르면 재료가 갖춰진 클릭만 세고, 정해진 횟수째에 {@link Result#COMPLETE}를 한 번 돌려준다. 호출자는
 * COMPLETE를 받았을 때만 성공·실패를 판정한다.
 *
 * <ul>
 *   <li>재료가 모자란 클릭은 횟수를 늘리지 않는다 ({@link Result#BLOCKED}), 이미 센 횟수는 그대로다.
 *   <li>마지막 클릭이 들어오면 횟수를 바로 0으로 되돌리므로 같은 회차를 두 번 완료할 수 없다.
 *   <li>직전 클릭에서 {@code gapTicks}틱이 지나기 전의 클릭은 세지 않는다 ({@link Result#TOO_FAST}). 이벤트 중복이나 연타기로
 *       한 번에 여러 회차가 끝나는 것을 막는다.
 *   <li>취소·접속 종료로 세션이 사라지면 이 객체도 버려지고, 새 세션은 0부터 센다 (클릭 수를 이어받지 않는다).
 * </ul>
 *
 * 투입물은 판정 전까지 인벤토리에서 빠지지 않으므로 (재료 차감은 판정 순간 한 번) 취소할 때 돌려줄 것이 없다.
 */
public final class ClickCounter {
    public enum Result {
        /** 직전 클릭과 너무 가깝다. 세지 않는다. */
        TOO_FAST,
        /** 재료가 모자라 세지 않는다. */
        BLOCKED,
        /** 횟수를 하나 늘렸다. */
        COUNTED,
        /** 정해진 횟수째다: 지금 한 번 판정한다. 횟수는 0으로 돌아갔다. */
        COMPLETE
    }

    private final int required;
    private final int gapTicks;
    private int count;
    private long lastTick = Long.MIN_VALUE / 2;
    private long completed;

    public ClickCounter(int required, int gapTicks) {
        if (required < 1) {
            throw new IllegalArgumentException("클릭 횟수는 1 이상이어야 합니다.");
        }
        if (gapTicks < 0) {
            throw new IllegalArgumentException("클릭 간격은 0 이상이어야 합니다.");
        }
        this.required = required;
        this.gapTicks = gapTicks;
    }

    /**
     * @param nowTick 지금 서버 틱
     * @param ready   이 클릭에서 재료·공간 등 판정 조건이 갖춰져 있는가
     */
    public Result click(long nowTick, boolean ready) {
        if (nowTick - lastTick < gapTicks) {
            return Result.TOO_FAST;
        }
        lastTick = nowTick;
        if (!ready) {
            return Result.BLOCKED;
        }
        count++;
        if (count < required) {
            return Result.COUNTED;
        }
        count = 0;
        completed++;
        return Result.COMPLETE;
    }

    /** 새로 시작한다 (횟수를 0으로). 완료 횟수는 유지한다. */
    public void reset() {
        count = 0;
    }

    public int count() {
        return count;
    }

    public int required() {
        return required;
    }

    /** 지금까지 판정까지 간 회차 수. */
    public long completed() {
        return completed;
    }
}
