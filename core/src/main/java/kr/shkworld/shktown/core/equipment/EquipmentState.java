package kr.shkworld.shktown.core.equipment;

import kr.shkworld.shktown.core.vitals.BuffEffect;

import java.util.EnumMap;
import java.util.Map;

/**
 * 장비 한 개의 바뀌는 값 (EQUIP-REQ-022·023·030·031·040·041·051). 규칙은 새 상태를 돌려주고 아이템에는 호출자가 쓴다.
 *
 * @param durability 현재 내구도. 0이면 파괴 상태
 * @param max        최대 내구도. 부활할 때마다 2씩, 수리·인첸트 제거·개조가 실패하면 1씩(휴대 장비는 {@link EquipmentRules#loss}) 줄어든다. 0이면 되살릴 수 없다
 * @param enchant    인첸트, 없으면 null
 * @param mod        개조서, 없으면 null
 */
public record EquipmentState(int durability, int max, EquipOption enchant, EquipOption mod) {
    public static final int NEW_DURABILITY = 10;
    public static final int REVIVE_COST = 2;

    public EquipmentState {
        if (max < 0 || durability < 0 || durability > max) {
            throw new IllegalArgumentException("내구도가 범위를 벗어났습니다: " + durability + "/" + max);
        }
    }

    public static EquipmentState fresh() {
        return new EquipmentState(NEW_DURABILITY, NEW_DURABILITY, null, null);
    }

    public boolean broken() {
        return durability == 0;
    }

    /** 사망으로 현재 내구도 1을 잃는다. */
    public EquipmentState worn() {
        return new EquipmentState(Math.max(0, durability - 1), max, enchant, mod);
    }

    /**
     * 수리·인첸트 제거·개조 실패로 최대 내구도를 잃는다 (ENCH-REQ-031). 현재 내구도는 새 최대치를 넘지 않는다:
     * 5/10 → 5/9, 10/10 → 9/9, 1/1 → 0/0(파괴).
     */
    public EquipmentState lessened(int loss) {
        int next = Math.max(0, max - loss);
        return new EquipmentState(Math.min(durability, next), next, enchant, mod);
    }

    /** 일반 수리 대상: 파괴되지 않았고 닳은 장비. */
    public boolean repairable() {
        return durability >= 1 && durability < max;
    }

    public EquipmentState repaired() {
        if (!repairable()) {
            throw new IllegalStateException("수리할 수 없는 내구도입니다: " + durability + "/" + max);
        }
        return new EquipmentState(durability + 1, max, enchant, mod);
    }

    /** 부활권을 쓸 수 있는가: 파괴됐고 최대 내구도가 2보다 크다. */
    public boolean revivable() {
        return broken() && max > REVIVE_COST;
    }

    public EquipmentState revived() {
        if (!revivable()) {
            throw new IllegalStateException("부활할 수 없는 내구도입니다: " + durability + "/" + max);
        }
        return new EquipmentState(max - REVIVE_COST, max - REVIVE_COST, enchant, mod);
    }

    /** 인첸트를 붙인다. 이미 있으면 먼저 제거해야 한다. */
    public EquipmentState enchanted(EquipOption option) {
        if (enchant != null) {
            throw new IllegalStateException("이미 인첸트가 있습니다: " + enchant.id());
        }
        return new EquipmentState(durability, max, option, mod);
    }

    public EquipmentState withoutEnchant() {
        return new EquipmentState(durability, max, null, mod);
    }

    /** 개조서를 붙인다. 기존 개조서는 새 것으로 바뀐다. */
    public EquipmentState modified(EquipOption option) {
        return new EquipmentState(durability, max, enchant, option);
    }

    /** 기본 버프 + 인첸트 + 개조서 (EQUIP-REQ-020). 파괴된 장비는 효과가 없다. */
    public Map<BuffEffect, Double> buffs(EquipmentType type) {
        var total = new EnumMap<BuffEffect, Double>(BuffEffect.class);
        if (broken()) {
            return total;
        }
        type.buffs().forEach((effect, value) -> total.merge(effect, value, Double::sum));
        if (enchant != null) {
            enchant.buffs().forEach((effect, value) -> total.merge(effect, value, Double::sum));
        }
        if (mod != null) {
            mod.buffs().forEach((effect, value) -> total.merge(effect, value, Double::sum));
        }
        return total;
    }
}
