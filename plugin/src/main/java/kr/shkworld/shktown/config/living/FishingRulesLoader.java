package kr.shkworld.shktown.config.living;

import static kr.shkworld.shktown.core.living.fishing.FishingRules.*;

import kr.shkworld.shktown.core.living.fishing.FishingRules;
import org.bukkit.configuration.ConfigurationSection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** {@link FishingRules}를 설정 파일에서 읽고 검증한다. 규칙 판정은 core의 FishingRules가 맡는다. */
public final class FishingRulesLoader {
    private FishingRulesLoader() {}

    public static FishingRules load(ConfigurationSection config) {
        var rods = Set.copyOf(config.getStringList("rods"));
        if (rods.isEmpty() || rods.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("낚시 설정 rods가 비어 있습니다.");
        }
        int baseWait = kr.shkworld.shktown.config.ConfigInts.require(config, "wait.base-ticks");
        var waitTicks = new HashMap<Integer, Integer>();
        for (int grade = MIN_GRADE; grade <= MAX_GRADE; grade++) {
            int ticks = kr.shkworld.shktown.config.ConfigInts.require(config, "wait.ticks." + grade);
            if (ticks < 1 || ticks > baseWait) {
                throw new IllegalArgumentException("낚시 " + grade + "급 대기 틱은 1 이상 base-ticks(" + baseWait
                        + ") 이하여야 합니다: " + ticks);
            }
            waitTicks.put(grade, ticks);
        }
        int experience = kr.shkworld.shktown.config.ConfigInts.require(config, "catch.xp-per-catch");
        if (experience < 1) {
            throw new IllegalArgumentException("낚시 catch.xp-per-catch는 1 이상이어야 합니다.");
        }
        var fish = config.getStringList("catch.ids");
        if (fish.isEmpty() || fish.stream().anyMatch(String::isBlank) || Set.copyOf(fish).size() != fish.size()) {
            throw new IllegalArgumentException("낚시 catch.ids가 비어 있거나 중복됩니다.");
        }
        var weights = new HashMap<Integer, List<Integer>>();
        for (int grade = MIN_GRADE; grade <= MAX_GRADE; grade++) {
            var values = config.getIntegerList("catch.weights." + grade);
            if (values.size() != fish.size() || values.stream().anyMatch(v -> v < 0 || v > 100)
                    || values.stream().mapToInt(Integer::intValue).sum() != 100) {
                throw new IllegalArgumentException("낚시 " + grade + "급 어종 확률은 어종 수만큼, 합 100이어야 합니다.");
            }
            weights.put(grade, List.copyOf(values));
        }
        var extras = new LinkedHashMap<String, Integer>();
        var extraSection = config.getConfigurationSection("catch.extras");
        if (extraSection != null) {
            for (String id : extraSection.getKeys(false)) {
                extras.put(id, basisPoints(id, extraSection.getDouble(id)));
            }
        }
        String floatItem = config.getString("float.item", "");
        int floatFactor = kr.shkworld.shktown.config.ConfigInts.require(config, "float.multiplier");
        if (floatItem.isBlank() || floatFactor < 1) {
            throw new IllegalArgumentException("낚시 float.item과 float.multiplier(1 이상)가 필요합니다.");
        }
        return new FishingRules(rods, baseWait, Map.copyOf(waitTicks), experience, List.copyOf(fish),
                Map.copyOf(weights), java.util.Collections.unmodifiableMap(extras), floatItem, floatFactor);
    }
}
