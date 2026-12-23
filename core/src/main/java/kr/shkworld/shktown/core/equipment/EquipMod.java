package kr.shkworld.shktown.core.equipment;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

import kr.shkworld.shktown.core.vitals.BuffEffect;

/**
 * 개조 한 종류 (ENCH-REQ-020·025·028). 같은 수식어가 다른 효과로도 쓰이므로 이름이 아니라 ID로 구분한다.
 *
 * @param name    장비 이름 앞에 붙는 수식어
 * @param grade   내부 등급. 플레이어에게 보이지 않는다
 * @param targets 나올 수 있는 적용 부위
 * @param buffs   효과별 수치 범위. 페널티는 음수다
 */
public record EquipMod(String id, String name, String grade, List<ModTarget> targets, Map<BuffEffect, BuffRange> buffs) {
    public EquipMod {
        targets = List.copyOf(targets);
        if (targets.isEmpty() || buffs.isEmpty()) {
            throw new IllegalArgumentException(id + ": 적용 부위와 효과가 하나 이상 있어야 합니다.");
        }
        buffs = Map.copyOf(buffs);
    }

    /** 적용 부위를 균등하게 하나 고른다 [임시: ENCH-REQ-021]. */
    public ModTarget rollTarget(RandomGenerator random) {
        return targets.get(random.nextInt(targets.size()));
    }

    /** 효과마다 범위 안에서 따로 균등하게 뽑는다. */
    public EquipOption roll(RandomGenerator random) {
        var values = new EnumMap<BuffEffect, Double>(BuffEffect.class);
        new EnumMap<>(buffs).forEach((effect, range) -> values.put(effect, range.roll(random)));
        return new EquipOption(id, values);
    }
}
