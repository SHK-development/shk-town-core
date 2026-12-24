package kr.shkworld.shktown.core.license;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * 라이센스 수첩 전문 탭의 장비창 배치 (LICENSE-REQ-033). 장착한 라이센스를 순서대로 앞 칸부터 점유 칸수만큼 채우고,
 * 열린 칸의 나머지는 빈 칸, 그 뒤 최대 칸까지는 잠긴 칸이다. 표시 전용이다 (장착 판정은 서비스가 한다).
 *
 * @param slots    칸마다 라이센스 ID, {@link #EMPTY}, {@link #LOCKED} (1번 칸이 0번 원소)
 * @param heads    칸마다 점유 첫 칸인가
 * @param used     쓴 칸
 * @param open     열린 칸
 * @param maximum  최대 칸
 * @param nextCost 다음 확장 비용(CD), 확장할 수 없으면 -1
 */
public record ProfessionalSlotBoard(List<String> slots, List<Boolean> heads, int used, int open, int maximum,
                                    long nextCost) {
    public static final String EMPTY = "empty";
    public static final String LOCKED = "locked";
    /** 기관장이 점유한 칸 (POLICIES-POL-106). */
    public static final String RESERVED = "reserved";

    public ProfessionalSlotBoard {
        slots = List.copyOf(slots);
        heads = List.copyOf(heads);
    }

    /**
     * @param equipped  장착한 라이센스 ID (표시 순서)
     * @param occupancy 라이센스 ID → 점유 칸수
     */
    public static ProfessionalSlotBoard of(List<String> equipped, ToIntFunction<String> occupancy, int open,
                                           int maximum, long nextCost) {
        var slots = new ArrayList<String>(maximum);
        var heads = new ArrayList<Boolean>(maximum);
        int used = 0;
        for (var license : equipped) {
            int size = Math.max(1, occupancy.applyAsInt(license));
            used += size;
            for (int i = 0; i < size && slots.size() < maximum; i++) {
                slots.add(license);
                heads.add(i == 0);
            }
        }
        while (slots.size() < maximum) {
            slots.add(slots.size() < open ? EMPTY : LOCKED);
            heads.add(false);
        }
        return new ProfessionalSlotBoard(slots, heads, used, open, maximum, nextCost);
    }

    /**
     * 기관장의 장비창: 모든 칸을 점유한다 (POLICIES-POL-106). 장착한 라이센스(기관장이 되기 전부터 있던 것)는 앞 칸에 그대로
     * 보이고, 나머지 칸은 {@link #RESERVED}다. 확장할 수 없다.
     */
    public static ProfessionalSlotBoard reserved(List<String> equipped, ToIntFunction<String> occupancy, int maximum) {
        var base = of(equipped, occupancy, maximum, maximum, -1);
        var slots = new ArrayList<>(base.slots());
        slots.replaceAll(slot -> EMPTY.equals(slot) ? RESERVED : slot);
        return new ProfessionalSlotBoard(slots, base.heads(), maximum, maximum, maximum, -1);
    }

    /** {@code %shktown_pro_slots_<key>%}의 key. 모르는 키는 null. */
    public String value(String key) {
        switch (key) {
            case "used":
                return String.valueOf(used);
            case "open":
                return String.valueOf(open);
            case "max":
                return String.valueOf(maximum);
            case "next_cost":
                return nextCost < 0 ? "" : kr.shkworld.shktown.core.common.Won.format(nextCost);
            default:
                break;
        }
        if (!key.startsWith("slot_")) {
            return null;
        }
        var rest = key.substring("slot_".length());
        boolean head = rest.endsWith("_head");
        if (head) {
            rest = rest.substring(0, rest.length() - "_head".length());
        }
        int index;
        try {
            index = Integer.parseInt(rest);
        } catch (NumberFormatException e) {
            return null;
        }
        if (index < 1 || index > maximum) {
            return null;
        }
        return head ? String.valueOf(heads.get(index - 1)) : slots.get(index - 1);
    }
}
