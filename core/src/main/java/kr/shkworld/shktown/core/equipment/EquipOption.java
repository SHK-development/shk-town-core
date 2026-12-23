package kr.shkworld.shktown.core.equipment;

import kr.shkworld.shktown.core.vitals.BuffEffect;

import java.util.Map;
import java.util.Objects;

/**
 * 장비에 붙은 인첸트나 개조서 하나. 수치는 붙인 순간의 값을 장비가 들고 다녀, 나중에 목록의 값이 바뀌어도 기존 장비는 그대로다
 * (원문 7.다 "기존 장비의 옵션 수치를 보존한다").
 *
 * @param id 인첸트·개조서 ID
 */
public record EquipOption(String id, Map<BuffEffect, Double> buffs) {
    public EquipOption {
        Objects.requireNonNull(id, "id");
        buffs = Map.copyOf(buffs);
    }
}
