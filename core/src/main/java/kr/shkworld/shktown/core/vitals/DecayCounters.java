package kr.shkworld.shktown.core.vitals;

import java.util.EnumMap;
import java.util.Map;

/**
 * 한 플레이어의 능력치 하나에 대한 행동별 누적 수량 (VITAL-REQ-008·009). 수량을 더하면 {@link DecayStep#per}를 넘긴 횟수만큼
 * 정수 감소량을 돌려주고, 남은 수량은 이어서 센다. 저장하지 않는다 (접속을 끊으면 최대 한 단위 미만을 잃는다).
 * 한 스레드(메인 스레드)에서만 쓴다.
 */
public final class DecayCounters {
    private final Map<DecayAction, Double> pending = new EnumMap<>(DecayAction.class);

    /**
     * 수량을 더하고 지금 뺄 양(정수)을 돌려준다.
     *
     * @param quantity 이번에 쌓인 수량 (0 이하·숫자 아님은 무시)
     */
    public int add(DecayAction action, DecayStep step, double quantity) {
        if (!(quantity > 0)) {
            return 0;
        }
        double total = pending.getOrDefault(action, 0.0) + quantity;
        long times = (long) Math.floor(total / step.per() + 1e-9);
        double rest = Math.max(0, total - times * step.per());
        if (rest > 0) {
            pending.put(action, rest);
        } else {
            pending.remove(action);
        }
        return (int) Math.min(Integer.MAX_VALUE, times * step.amount());
    }

    /** 쌓여 있는 수량 (시험·진단용). */
    public double pending(DecayAction action) {
        return pending.getOrDefault(action, 0.0);
    }
}
