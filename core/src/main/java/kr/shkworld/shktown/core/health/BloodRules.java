package kr.shkworld.shktown.core.health;

import java.util.Set;

/**
 * 가상 체력이 깎일 때 피가 튀는 효과 (vitals.md 6장, health.yml blood).
 *
 * @param causes        효과를 내는 피해 원인 (소문자, 예: fall). 비어 있으면 끈다.
 * @param min           한 번에 튀는 조각의 최소 개수
 * @param perDamage     가상 체력 피해 1마다 더하는 개수
 * @param max           한 번에 튀는 조각의 최대 개수
 * @param intervalTicks 같은 사람에게 다시 내기까지의 간격
 */
public record BloodRules(Set<String> causes, int min, double perDamage, int max, int intervalTicks) {
    public static final BloodRules OFF = new BloodRules(Set.of(), 1, 0, 1, 0);

    public BloodRules {
        causes = Set.copyOf(causes);
        if (min < 1 || max < min || !(perDamage >= 0) || intervalTicks < 0) {
            throw new IllegalArgumentException("피 효과 값이 올바르지 않습니다: 최소 " + min + ", 최대 " + max + ", 피해 1마다 " + perDamage
                    + ", 간격 " + intervalTicks + "틱");
        }
    }

    /** 이 피해에 튀는 조각 수. 효과를 내지 않는 원인이면 0. */
    public int count(String cause, double damage) {
        return causes.contains(cause) ? (int) Math.min(max, min + Math.round(damage * perDamage)) : 0;
    }
}
