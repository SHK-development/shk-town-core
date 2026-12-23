package kr.shkworld.shktown.core.equipment;

import kr.shkworld.shktown.core.vitals.BuffEffect;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 장비 품목 하나의 고정 정보 (EQUIP-REQ-003·021·044).
 *
 * @param itemId   CraftEngine 아이템 ID
 * @param slots    점유 부위. 하나 이상이며 모두 비어 있어야 착용된다
 * @param category 수리·인첸트 분류
 * @param buffs    기본 버프 (통합표 단위). 없으면 빈 맵
 * @param wedding  결혼반지: 약지에만 끼고 내구도·인첸트·개조서·부활이 없다
 * @param handheld 휴대 장비의 종류. 입는 장비면 null. 휴대 장비는 점유 부위와 기본 버프가 없다
 */
public record EquipmentType(String itemId, Set<EquipSlot> slots, EquipCategory category, Map<BuffEffect, Double> buffs,
                            boolean wedding, HandheldKind handheld) {
    public EquipmentType {
        Objects.requireNonNull(itemId, "itemId");
        Objects.requireNonNull(category, "category");
        if ((handheld != null) != (category == EquipCategory.HANDHELD) || handheld != null && !slots.isEmpty()) {
            throw new IllegalArgumentException(itemId + ": 휴대 장비는 handhelds에만 적습니다.");
        }
        if (handheld == null && slots.isEmpty()) {
            throw new IllegalArgumentException(itemId + ": 점유 부위가 하나 이상 있어야 합니다.");
        }
        slots = handheld != null ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(slots));
        buffs = Map.copyOf(buffs);
        if (wedding && !slots.equals(Set.of(EquipSlot.RING))) {
            throw new IllegalArgumentException(itemId + ": 결혼반지는 약지에만 낄 수 있습니다.");
        }
        if (!wedding && slots.contains(EquipSlot.RING)) {
            throw new IllegalArgumentException(itemId + ": 약지에는 결혼반지만 낄 수 있습니다.");
        }
    }

    /** 입는 장비. */
    public EquipmentType(String itemId, Set<EquipSlot> slots, EquipCategory category, Map<BuffEffect, Double> buffs, boolean wedding) {
        this(itemId, slots, category, buffs, wedding, null);
    }

    /** 손에 드는 도구나 근접무기. */
    public static EquipmentType handheld(String itemId, HandheldKind kind) {
        return new EquipmentType(itemId, Set.of(), EquipCategory.HANDHELD, Map.of(), false, kind);
    }

    /**
     * 아이템을 실제로 두는 부위. 휴대 장비에는 없다. 갑옷 칸을 점유하면 바닐라 갑옷 칸이 우선이고, 나머지 점유 부위는 막혀 있다고만 본다.
     * {@link EquipSlot} 순서가 갑옷 칸부터라 첫 부위가 곧 그 칸이다.
     */
    public EquipSlot home() {
        return slots.iterator().next();
    }

    /** 내구도가 있는가. 결혼반지만 없다. */
    public boolean durable() {
        return !wedding;
    }
}
