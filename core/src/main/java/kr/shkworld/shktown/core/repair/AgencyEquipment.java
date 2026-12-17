package kr.shkworld.shktown.core.repair;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 기관 장비 판정 (REPAIR-REQ-003/004/064). 아이템 이름이 아니라 CraftEngine 아이템 ID와 기관 표식으로 가른다.
 * ID 패턴은 정확히 같은 ID이거나 끝이 {@code *}인 접두 일치이며, 어떤 기관인지는 설정이 정한다 (경찰 등 일부 기획은 미확정).
 * 표식은 아이템에 기관 ID를 직접 적어 둔 값이고, ID 패턴보다 먼저 본다.
 */
public final class AgencyEquipment {
    private final Map<String, List<String>> patterns;

    /** @param patterns 기관 ID(police·medical·cityhall·broadcast) -> CE 아이템 ID 패턴 목록 */
    public AgencyEquipment(Map<String, List<String>> patterns) {
        var copy = new LinkedHashMap<String, List<String>>();
        patterns.forEach((agency, list) -> copy.put(agency, List.copyOf(list)));
        this.patterns = java.util.Collections.unmodifiableMap(copy);
    }

    public boolean knows(String agency) {
        return patterns.containsKey(agency);
    }

    public java.util.Set<String> agencies() {
        return patterns.keySet();
    }

    /**
     * @param customItemId CraftEngine 아이템 ID (없으면 null)
     * @param marker       아이템의 기관 표식 값 (없으면 null)
     * @return 기관 ID. 일반 장비면 빈 값
     */
    public Optional<String> agencyOf(String customItemId, String marker) {
        if (marker != null && !marker.isBlank()) {
            return Optional.of(marker);
        }
        if (customItemId == null) {
            return Optional.empty();
        }
        for (var entry : patterns.entrySet()) {
            for (var pattern : entry.getValue()) {
                if (matches(pattern, customItemId)) {
                    return Optional.of(entry.getKey());
                }
            }
        }
        return Optional.empty();
    }

    static boolean matches(String pattern, String id) {
        return pattern.endsWith("*") ? id.startsWith(pattern.substring(0, pattern.length() - 1)) : pattern.equals(id);
    }
}
