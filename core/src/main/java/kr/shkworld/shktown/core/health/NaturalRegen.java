package kr.shkworld.shktown.core.health;

import java.util.List;
import java.util.Objects;

/**
 * 자연 회복 (VITAL-REQ-004): 지정한 능력치가 모두 {@code minVital} 이상이고 체력이 {@code cap} 미만이면
 * {@code intervalSeconds}초마다 {@code amount}만큼 오르며 {@code cap}에서 멈춘다. 전투 중에도 적용하고 피격 뒤 대기는 없다.
 * 조건이 끊기면 기다린 시간은 0부터 다시 센다.
 *
 * @param vitals          모두 {@code minVital} 이상이어야 하는 능력치 ID (배고픔·목마름)
 * @param minVital        화면에 보이는 값 기준 최소치
 * @param cap             회복이 멈추는 체력 (최대 체력의 비율이 아닌 절대 값)
 * @param amount          한 번에 오르는 체력. 0이면 자연 회복을 끈다
 * @param intervalSeconds 몇 초마다 오르는가
 */
public record NaturalRegen(List<String> vitals, int minVital, double cap, double amount, int intervalSeconds) {
    /** 한 번(1초) 진행한 뒤 체력과 기다린 시간. */
    public record Step(double health, int waited) {
    }

    public NaturalRegen {
        vitals = List.copyOf(Objects.requireNonNull(vitals));
        if (minVital < 0 || !(cap >= 0) || !(amount >= 0) || intervalSeconds < 1) {
            throw new IllegalArgumentException("자연 회복 값이 올바르지 않습니다: 능력치 최소 " + minVital + ", 상한 " + cap
                    + ", 양 " + amount + ", 간격 " + intervalSeconds + "초");
        }
    }

    public boolean enabled() {
        return amount > 0;
    }

    /**
     * 1초가 지났을 때. 조건(능력치 충족, 체력이 상한 미만)이 아니면 기다린 시간을 비우고, 맞으면 기다린 시간을 늘려
     * 간격에 닿을 때 {@code amount}만큼 올린다 (상한을 넘기지 않는다).
     *
     * @param vitalsOk {@link #vitals}가 모두 {@link #minVital} 이상인가
     * @param bonus    한 번에 더 오르는 체력 (자연회복량 버프). 상한은 그대로다
     */
    public Step step(double health, int waited, boolean vitalsOk, double bonus) {
        if (!enabled() || !vitalsOk || health >= cap) {
            return new Step(health, 0);
        }
        if (waited + 1 < intervalSeconds) {
            return new Step(health, waited + 1);
        }
        return new Step(Math.min(cap, health + amount + bonus), 0);
    }
}
