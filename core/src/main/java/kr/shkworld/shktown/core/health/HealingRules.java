package kr.shkworld.shktown.core.health;

import java.util.Map;
import java.util.Optional;

/**
 * 치료 아이템 규칙 모음.
 *
 * @param baseMax 기본 최대 체력. 지속 회복 상한(70%)의 기준이다
 * @param kinds   이름 → 치료 아이템
 */
public record HealingRules(int baseMax, Map<String, HealingKind> kinds) {
    public HealingRules {
        if (baseMax <= 0) {
            throw new IllegalArgumentException("기본 최대 체력은 1 이상이어야 합니다: " + baseMax);
        }
        kinds = Map.copyOf(kinds);
    }

    public Optional<HealingKind> kind(String name) {
        return Optional.ofNullable(kinds.get(name));
    }
}
