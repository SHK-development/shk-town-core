package kr.shkworld.shktown.config.cooking;

import kr.shkworld.shktown.config.ConfigInts;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.license.LicenseType;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.MemoryConfiguration;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * cooking.yml (COOK-REQ-050): 요리 직업 설정과 레시피 데이터. 라이센스·승급·레시피는 다른 전문 직업과 같은
 * {@link ProfessionConfig}로 읽고, 요리에서 더하는 값(조리대, 섭취 효과)은 {@link Food}로 따로 읽는다.
 * {@code recipe-defaults}는 레시피에 없는 키를 채운다 (조리 시간·성공률·실패 파괴 확률을 한 곳에서 바꾸기 위해).
 *
 * @param profession 라이센스·승급·레시피 (공통 작업대 엔진이 쓴다)
 * @param foods      레시피 ID → 조리대와 섭취 효과
 * @param extra      요리 추가 획득(COOK-REQ-044) 대상 분류
 */
public record CookingConfig(ProfessionConfig profession, Map<String, Food> foods, ExtraCooking extra) {
    private static final Pattern STATION_ID = Pattern.compile("cooking_[a-z][a-z0-9_]*");

    /**
     * 레시피 하나의 요리 데이터.
     *
     * @param station     만드는 조리대 ID (workbench.yml stations 키)
     * @param hunger      먹었을 때 허기 변화 (0 = 없음)
     * @param thirst      먹었을 때 갈증 변화 (음수 = 갈증 증가)
     * @param buff        버프 설명 문구 (없으면 빈 문자열). 효과 적용은 버프 연동 단계에서 한다
     * @param buffMinutes 버프 지속(분), 버프가 없으면 0
     * @param farmLimit   농사 한도(칸), 없으면 0
     */
    public record Food(String station, int hunger, int thirst, String buff, int buffMinutes, int farmLimit) {}

    /** 이 레시피가 완성 음식이면 요리 추가 획득 1회분 (COOK-REQ-044). 정식·음료·가공이면 비어 있다. */
    public Optional<ExtraCooking.Batch> extraBatch(kr.shkworld.shktown.core.workbench.Recipe recipe) {
        return food(recipe.id()).flatMap(food -> extra.batch(recipe, food.station()));
    }

    public Optional<Food> food(String recipeId) {
        return Optional.ofNullable(foods.get(recipeId));
    }

    /** 조리대 ID → 그 조리대에서 만드는 레시피 ID (꺼진 레시피 포함, 켜고 끄는 것은 {@code enabled}가 맡는다). */
    public Map<String, Set<String>> stationRecipes() {
        var result = new LinkedHashMap<String, Set<String>>();
        foods.forEach((id, food) -> result.computeIfAbsent(food.station(), key -> new LinkedHashSet<>()).add(id));
        return result;
    }

    /** 켜진 레시피가 하나라도 있는 조리대 ID. workbench.yml에 없으면 그 요리를 만들 수 없다. */
    public Set<String> activeStations() {
        var result = new LinkedHashSet<String>();
        for (var recipe : profession.recipes()) {
            if (recipe.enabled()) {
                result.add(foods.get(recipe.id()).station());
            }
        }
        return result;
    }

    public static CookingConfig load(ConfigurationSection yaml) {
        var merged = withDefaults(yaml);
        var profession = ProfessionConfig.load(LicenseType.COOKING, merged);
        var foods = new LinkedHashMap<String, Food>();
        var recipes = yaml.getConfigurationSection("recipes");
        if (recipes != null) {
            for (var id : recipes.getKeys(false)) {
                try {
                    foods.put(id, food(recipes.getConfigurationSection(id)));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("recipes." + id + ": " + e.getMessage(), e);
                }
            }
        }
        return new CookingConfig(profession, Map.copyOf(foods), ExtraCooking.load(yaml.getConfigurationSection("extra-cooking")));
    }

    private static Food food(ConfigurationSection r) {
        var station = r.getString("station", "");
        if (!STATION_ID.matcher(station).matches()) {
            throw new IllegalArgumentException("station은 cooking_로 시작하는 조리대 ID여야 합니다: " + station);
        }
        var buff = r.getString("buff", "");
        int minutes = ConfigInts.optional(r, "buff-minutes", 0);
        int farmLimit = ConfigInts.optional(r, "farm-limit", 0);
        if (minutes < 0 || farmLimit < 0 || (!buff.isBlank() && minutes < 1)) {
            throw new IllegalArgumentException("buff-minutes는 버프가 있으면 1 이상, farm-limit은 0 이상이어야 합니다.");
        }
        return new Food(station, ConfigInts.optional(r, "hunger", 0), ConfigInts.optional(r, "thirst", 0), buff, minutes,
                farmLimit);
    }

    /** 원본은 건드리지 않고, recipe-defaults를 채운 복사본을 만든다. */
    private static ConfigurationSection withDefaults(ConfigurationSection yaml) {
        var copy = new MemoryConfiguration();
        yaml.getValues(true).forEach((path, value) -> {
            if (!(value instanceof ConfigurationSection)) {
                copy.set(path, value);
            }
        });
        var defaults = yaml.getConfigurationSection("recipe-defaults");
        var recipes = yaml.getConfigurationSection("recipes");
        if (defaults != null && recipes != null) {
            for (var id : recipes.getKeys(false)) {
                for (var key : defaults.getKeys(false)) {
                    var path = "recipes." + id + "." + key;
                    if (!copy.contains(path)) {
                        copy.set(path, defaults.get(key));
                    }
                }
            }
        }
        return copy;
    }
}
