package kr.shkworld.shktown.core.license;

import java.util.Map;

/**
 * 전문 라이선스 슬롯 (POLICIES-POL-016·017). occupancy는 라이선스 ID별 점유 칸수(1~3)이며, 없는 ID는
 * {@link LicenseType}의 기본값(미등록 ID는 1칸)을 쓴다.
 */
public record ProfessionalSlotSettings(int base, int maximum, Map<String, Integer> occupancy) {
    public static final int MIN_OCCUPANCY = 1;
    public static final int MAX_OCCUPANCY = 3;

    public ProfessionalSlotSettings(int base, int maximum) {
        this(base, maximum, Map.of());
    }

    public ProfessionalSlotSettings {
        if (base < 0 || maximum < base) {
            throw new IllegalArgumentException("config.yml의 license.professional.slots 설정은 0 <= base <= maximum이어야 합니다.");
        }
        occupancy = Map.copyOf(occupancy);
        occupancy.forEach((id, slots) -> {
            if (slots < MIN_OCCUPANCY || slots > MAX_OCCUPANCY) {
                throw new IllegalArgumentException("license.professional.occupancy." + id + "는 "
                        + MIN_OCCUPANCY + "~" + MAX_OCCUPANCY + "이어야 합니다: " + slots);
            }
        });
    }

    public int capacity(int extraSlots) {
        if (extraSlots < 0) {
            throw new IllegalArgumentException("추가 슬롯 수는 음수일 수 없습니다.");
        }

        return (int) Math.min(maximum, (long) base + extraSlots);
    }

    /** 이 라이선스가 점유하는 칸수. */
    public int occupancy(String licenseId) {
        var configured = occupancy.get(licenseId);
        return configured != null ? configured : LicenseType.professionalSlotsFor(licenseId);
    }
}
