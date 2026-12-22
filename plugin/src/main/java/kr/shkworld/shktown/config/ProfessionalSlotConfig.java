package kr.shkworld.shktown.config;

import kr.shkworld.shktown.core.license.ProfessionalSlotSettings;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;

/** config.yml {@code license.professional}: 전문 라이센스 칸 수·차지하는 칸·확장 비용. 잘못된 값은 예외로 알린다. */
public final class ProfessionalSlotConfig {
    public static final String PATH = "license.professional";
    private static final String SLOTS = PATH + ".slots";

    private ProfessionalSlotConfig() {
    }

    public static ProfessionalSlotSettings read(ConfigurationSection config, Consumer<String> warn) {
        var slots = config.getConfigurationSection(SLOTS);
        if (slots == null) {
            throw new IllegalArgumentException(SLOTS + " 섹션이 필요합니다.");
        }
        var occupancy = new HashMap<String, Integer>();
        var section = config.getConfigurationSection(PATH + ".occupancy");
        if (section != null) {
            for (var key : section.getKeys(false)) {
                occupancy.put(key, section.getInt(key));
            }
        }
        int base = requireInt(slots, "base");
        int maximum = requireInt(slots, "maximum");
        return new ProfessionalSlotSettings(base, maximum, occupancy, expansionCredits(slots, base, maximum, warn));
    }

    /**
     * 전문 슬롯 확장 비용(LICENSE-REQ-014). 키가 없는 기존 서버 설정은 기획값(기본 3칸·최대 9칸일 때)을 쓴다.
     * 칸 수가 기획과 다른데 키가 없으면 확장을 끈다(임의 비용을 만들지 않는다).
     */
    private static List<Long> expansionCredits(ConfigurationSection slots, int base, int maximum, Consumer<String> warn) {
        if (slots.contains("expansion-credits")) {
            var costs = new ArrayList<Long>();
            for (var value : slots.getList("expansion-credits", List.of())) {
                if (!(value instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())) {
                    throw new IllegalArgumentException(SLOTS + ".expansion-credits는 정수 목록이어야 합니다: " + value);
                }
                costs.add(number.longValue());
            }
            return costs;
        }
        if (maximum - base == ProfessionalSlotSettings.PLANNED_EXPANSION_CREDITS.size()) {
            return ProfessionalSlotSettings.PLANNED_EXPANSION_CREDITS;
        }
        warn.accept(SLOTS + ".expansion-credits가 없고 칸 수가 기획(3~9칸)과 달라 슬롯 확장을 끕니다.");
        return List.of();
    }

    private static int requireInt(ConfigurationSection section, String key) {
        if (!section.isInt(key)) {
            throw new IllegalArgumentException(SLOTS + "." + key + "에는 정수가 필요합니다.");
        }
        return section.getInt(key);
    }
}
