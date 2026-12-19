package kr.shkworld.shktown.core.license;

public enum LicenseType {
    WOODCUTTING("woodcutting", LicenseCategory.LIFE),
    MINING("mining", LicenseCategory.LIFE),
    FISHING("fishing", LicenseCategory.LIFE),
    FARMING("farming", LicenseCategory.LIFE),
    SKINNING("skinning", LicenseCategory.LIFE),
    CRAFTING("crafting", 1),
    RECYCLING("recycling", 1),
    WOODWORKING("woodworking", 1),
    SMELTING("smelting", 1),
    COOKING("cooking", 2),
    THEFT("theft", 1),
    APPRAISAL("appraisal", 1);

    private final String id;
    private final LicenseCategory category;
    private final int professionalSlots;

    LicenseType(String id, LicenseCategory category) {
        this(id, category, 0);
    }

    LicenseType(String id, int professionalSlots) {
        this(id, LicenseCategory.PROFESSIONAL, professionalSlots);
    }

    LicenseType(String id, LicenseCategory category, int professionalSlots) {
        this.id = id;
        this.category = category;
        this.professionalSlots = professionalSlots;
    }

    public String getId() {
        return id;
    }

    public LicenseCategory getCategory() {
        return category;
    }

    /** 기본 점유 칸수 (config.yml license.professional.occupancy로 바꿀 수 있다). 생활 라이선스는 0. */
    public int defaultProfessionalSlots() {
        return professionalSlots;
    }

    /**
     * 이 전문 라이센스를 구매·취득하려면 한 번이라도 취득한 이력(성장 기록, 해제해도 남음)이 있어야 하는 선행 라이센스.
     * 재활용 → 제작 (LICENSE-REQ-022, RECY-REQ-008). 플레이어 구매(ProfessionCommands)와
     * ProfessionalLicenseService.acquire가 이 규칙 하나를 읽는다. 운영진 지급 /shkpro grant는 복구·시험 도구라 일부러 확인하지 않는다.
     */
    public java.util.Optional<LicenseType> requiredHistory() {
        return this == RECYCLING ? java.util.Optional.of(CRAFTING) : java.util.Optional.empty();
    }

    public static java.util.Optional<LicenseType> byId(String id) {
        for (var type : values()) {
            if (type.id.equalsIgnoreCase(id)) {
                return java.util.Optional.of(type);
            }
        }
        return java.util.Optional.empty();
    }

    public static int professionalSlotsFor(String licenseId) {
        for (var type : values()) {
            if (type.id.equals(licenseId) && type.category == LicenseCategory.PROFESSIONAL) {
                return type.professionalSlots;
            }
        }
        // Previously stored professional IDs occupied one slot per row.
        return 1;
    }
}
