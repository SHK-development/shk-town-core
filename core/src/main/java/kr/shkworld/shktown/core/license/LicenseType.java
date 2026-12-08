package kr.shkworld.shktown.core.license;

public enum LicenseType {
    WOODCUTTING("woodcutting", LicenseCategory.LIFE),
    MINING("mining", LicenseCategory.LIFE),
    FISHING("fishing", LicenseCategory.LIFE),
    FARMING("farming", LicenseCategory.LIFE),
    GATHERING("gathering", LicenseCategory.LIFE),
    SKINNING("skinning", LicenseCategory.LIFE),
    CRAFTING("crafting", 1),
    RECYCLING("recycling", 2);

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
