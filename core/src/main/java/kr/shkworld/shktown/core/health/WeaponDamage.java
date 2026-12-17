package kr.shkworld.shktown.core.health;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 무기별 1타 가상 체력 피해 표 (VITAL-REQ-001). 무기 아이템 정의가 없는 것(총기·단검·경봉)은 아이템이 확정된 뒤 연결하므로
 * 지금은 설정 표만 읽고 전투에는 연결하지 않는다. 기존 {@code damage-scale}(바닐라 피해 환산)은 그대로다.
 *
 * @param damage          무기 키 → 1타 피해 (0 이상. 테이저건 0은 무력화를 경찰 기획이 맡는다는 뜻)
 * @param intervalSeconds 공격 간격 (초)
 */
public record WeaponDamage(Map<String, Double> damage, double intervalSeconds) {
    public WeaponDamage {
        if (!(intervalSeconds > 0)) {
            throw new IllegalArgumentException("공격 간격은 0보다 커야 합니다: " + intervalSeconds);
        }
        var copy = new LinkedHashMap<String, Double>();
        damage.forEach((weapon, value) -> {
            if (!(value >= 0)) {
                throw new IllegalArgumentException("무기 피해는 0 이상이어야 합니다: " + weapon + " = " + value);
            }
            copy.put(weapon, value);
        });
        damage = java.util.Collections.unmodifiableMap(copy);
    }

    /** 표에 없는 무기는 비어 있다. */
    public java.util.OptionalDouble of(String weapon) {
        var value = damage.get(weapon);
        return value == null ? java.util.OptionalDouble.empty() : java.util.OptionalDouble.of(value);
    }
}
