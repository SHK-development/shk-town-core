package kr.shkworld.shktown.core.equipment;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 개조서 한 장의 적용 부위: 의류 부위 하나이거나 휴대 장비 한 종류 (ENCH-REQ-021). 둘 중 하나만 있다.
 *
 * @param slot     의류 부위, 휴대 장비면 null
 * @param handheld 휴대 장비 종류, 의류면 null
 */
public record ModTarget(EquipSlot slot, HandheldKind handheld) {
    private static final String ALL_CLOTHING = "clothing";

    public ModTarget {
        if ((slot == null) == (handheld == null)) {
            throw new IllegalArgumentException("의류 부위나 휴대 장비 가운데 하나여야 합니다.");
        }
    }

    /** 설정과 아이템에 쓰는 ID (feet, pickaxe). */
    public String id() {
        return slot != null ? slot.id() : handheld.name().toLowerCase(Locale.ROOT);
    }

    public String label() {
        return slot != null ? slot.label() : handheld.label();
    }

    public static ModTarget of(String id) {
        var kind = Arrays.stream(HandheldKind.values()).filter(value -> value.name().equalsIgnoreCase(id)).findFirst();
        return kind.map(value -> new ModTarget(null, value)).orElseGet(() -> new ModTarget(EquipSlot.byId(id).orElseThrow(
                () -> new IllegalArgumentException("알 수 없는 적용 부위입니다: " + id)), null));
    }

    /** {@code [pickaxe, clothing, -feet]}처럼 적은 목록을 푼다. clothing은 의류 부위 전체, 앞의 -는 제외다. 적은 순서대로 적용한다. */
    public static List<ModTarget> list(List<String> names, Set<EquipSlot> clothing) {
        var targets = new LinkedHashSet<ModTarget>();
        for (var name : names) {
            if (name.equals(ALL_CLOTHING)) {
                clothing.forEach(slot -> targets.add(new ModTarget(slot, null)));
            } else if (name.startsWith("-")) {
                if (!targets.remove(of(name.substring(1)))) {
                    throw new IllegalArgumentException("앞에 없는 부위를 뺄 수 없습니다: " + name);
                }
            } else {
                targets.add(of(name));
            }
        }
        if (targets.isEmpty()) {
            throw new IllegalArgumentException("적용 부위가 하나 이상 있어야 합니다.");
        }
        return List.copyOf(targets);
    }
}
