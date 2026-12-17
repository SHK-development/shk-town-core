package kr.shkworld.shktown.core.vitals;

/**
 * 한 플레이어의 능력치 하나 (0~최대치). 시간 감소가 1분에 1보다 작을 수 있어 소수로 들고, 화면에는 올림한 정수를 보인다
 * (0보다 크면 1 이상으로 보여 "0인데 아직 작업이 된다"는 혼동을 막는다).
 */
public record VitalLevel(double value, int max) {
    /** HUD 구간 (%shktown_vital_&lt;id&gt;_state%). */
    public enum State { NORMAL, LOW, EMPTY }

    public VitalLevel {
        if (max < 1) {
            throw new IllegalArgumentException("최대치는 1 이상이어야 합니다: " + max);
        }
        if (Double.isNaN(value)) {
            throw new IllegalArgumentException("능력치 값이 숫자가 아닙니다");
        }
        value = Math.max(0, Math.min(max, value));
    }

    public static VitalLevel full(int max) {
        return new VitalLevel(max, max);
    }

    public VitalLevel spend(double amount) {
        return amount <= 0 ? this : new VitalLevel(value - amount, max);
    }

    /**
     * 먹거나 마셔서 바뀐다 (COOK-REQ-030). 양수는 회복, 음수는 감소(예: 구운 음식의 갈증 -5)이고 결과는 0~최대치로 자른다.
     * 가득 차 있어도 먹고 마실 수 있고(요리 기획 3.바) 넘치는 양은 버린다.
     */
    public VitalLevel change(int delta) {
        return delta == 0 ? this : new VitalLevel(value + delta, max);
    }

    /** 회복(양수 변화). 음수·0은 그대로 둔다. 감소까지 다루려면 {@link #change}. */
    public VitalLevel restore(int amount) {
        return amount <= 0 ? this : change(amount);
    }

    public int shown() {
        return (int) Math.ceil(value);
    }

    public boolean empty() {
        return value <= 0;
    }

    public State state(int low) {
        if (empty()) {
            return State.EMPTY;
        }
        return shown() <= low ? State.LOW : State.NORMAL;
    }
}
