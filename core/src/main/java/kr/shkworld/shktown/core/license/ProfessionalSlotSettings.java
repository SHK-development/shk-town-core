package kr.shkworld.shktown.core.license;

import java.util.List;
import java.util.Map;

/**
 * 전문 라이선스 슬롯 (POLICIES-POL-016·017). occupancy는 라이선스 ID별 점유 칸수(1~3)이며, 없는 ID는
 * {@link LicenseType}의 기본값(미등록 ID는 1칸)을 쓴다.
 * expansionCredits는 크레딧 슬롯 확장 비용(LICENSE-REQ-014, 크레딧 기획서 §3.라): n번째 값이 기본 칸 다음 n번째 칸의
 * 비용(CD)이다. 비어 있으면 확장할 수 없고, 있으면 길이가 maximum - base여야 한다.
 */
public record ProfessionalSlotSettings(int base, int maximum, Map<String, Integer> occupancy, List<Long> expansionCredits) {
    public static final int MIN_OCCUPANCY = 1;
    public static final int MAX_OCCUPANCY = 3;
    /** 크레딧 기획서 §3.라: 4칸째 1,500 CD, 5~9칸 칸당 2,100 CD (기본 3칸·최대 9칸 기준, 누적 12,000 CD). */
    public static final List<Long> PLANNED_EXPANSION_CREDITS = List.of(1_500L, 2_100L, 2_100L, 2_100L, 2_100L, 2_100L);

    public ProfessionalSlotSettings(int base, int maximum) {
        this(base, maximum, Map.of());
    }

    public ProfessionalSlotSettings(int base, int maximum, Map<String, Integer> occupancy) {
        this(base, maximum, occupancy, List.of());
    }

    public ProfessionalSlotSettings {
        if (base < 0 || maximum < base) {
            throw new IllegalArgumentException("config.yml의 license.professional.slots 설정은 0 <= base <= maximum이어야 합니다.");
        }
        occupancy = Map.copyOf(occupancy);
        expansionCredits = List.copyOf(expansionCredits);
        if (!expansionCredits.isEmpty() && expansionCredits.size() != maximum - base) {
            throw new IllegalArgumentException("license.professional.slots.expansion-credits는 maximum - base("
                    + (maximum - base) + ")개여야 합니다: " + expansionCredits.size() + "개");
        }
        for (var cost : expansionCredits) {
            if (cost == null || cost < 1 || cost > 1_000_000) {
                throw new IllegalArgumentException("license.professional.slots.expansion-credits 값은 1~1,000,000 CD여야 합니다: " + cost);
            }
        }
        occupancy.forEach((id, slots) -> {
            if (slots < MIN_OCCUPANCY || slots > MAX_OCCUPANCY) {
                throw new IllegalArgumentException("license.professional.occupancy." + id + "는 "
                        + MIN_OCCUPANCY + "~" + MAX_OCCUPANCY + "이어야 합니다: " + slots);
            }
        });
    }

    /**
     * 기관장이 점유하는 칸수 (POLICIES-POL-106): 확장 여부와 관계없이 최대 칸 전부.
     * 기관장은 퇴근할 수 없어 다른 전문 라이센스를 쓰지 못하게 한다. 값은 {@code license.professional.slots.maximum}을 따른다.
     */
    public int headOccupancy() {
        return maximum;
    }

    public int capacity(int extraSlots) {
        if (extraSlots < 0) {
            throw new IllegalArgumentException("추가 슬롯 수는 음수일 수 없습니다.");
        }

        return (int) Math.min(maximum, (long) base + extraSlots);
    }

    /**
     * 추가 슬롯이 {@code extraSlots}개일 때 다음 한 칸의 비용(CD). 최대 칸이거나 확장 비용이 설정되지 않았으면 -1.
     */
    public long nextExpansionCost(int extraSlots) {
        if (extraSlots < 0 || capacity(extraSlots) >= maximum || extraSlots >= expansionCredits.size()) {
            return -1;
        }
        return expansionCredits.get(extraSlots);
    }

    /** 이 라이선스가 점유하는 칸수. */
    public int occupancy(String licenseId) {
        var configured = occupancy.get(licenseId);
        return configured != null ? configured : LicenseType.professionalSlotsFor(licenseId);
    }
}
