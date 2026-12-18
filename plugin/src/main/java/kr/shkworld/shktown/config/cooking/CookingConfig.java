package kr.shkworld.shktown.config.cooking;

import kr.shkworld.shktown.config.ConfigInts;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.license.LicenseType;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.MemoryConfiguration;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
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
 * @param eating     섭취 뒤 그릇·캔 반환 설정 (COOK-REQ-031·032)
 */
public record CookingConfig(ProfessionConfig profession, Map<String, Food> foods, ExtraCooking extra, Eating eating) {
    private static final Pattern STATION_ID = Pattern.compile("cooking_[a-z][a-z0-9_]*");
    private static final Set<String> BUFF_KEYS = Set.of("id", "minutes", "uses");
    private static final Set<String> OLD_BUFF_KEYS = Set.of("buff", "buff-minutes", "farm-limit");

    /**
     * 음식이 주는 버프 하나 (COOK-REQ-040~045).
     *
     * @param id      vitals.yml buffs의 버프 ID
     * @param minutes 지속(분)
     * @param uses    횟수 한도(농사 칸). 없으면 null
     */
    public record BuffGrant(String id, int minutes, Integer uses) {
        public long millis() {
            return minutes * 60_000L;
        }
    }

    /**
     * 레시피 하나의 요리 데이터.
     *
     * @param station 만드는 조리대 ID (workbench.yml stations 키)
     * @param hunger  먹었을 때 허기 변화 (0 = 없음, 음수 = 감소)
     * @param thirst  먹었을 때 갈증 변화 (0 = 없음, 음수 = 감소, COOK-REQ-030)
     * @param buffs   먹었을 때 얻는 버프 (없으면 빈 목록). 한 음식이 여럿을 줄 수 있다
     */
    public record Food(String station, int hunger, int thirst, List<BuffGrant> buffs) {}

    /** 그릇 말고 따로 돌려주는 아이템 (콩통조림의 빈 통조림 캔, COOK-REQ-032). */
    public record Return(String item, int amount, int percent) {}

    /**
     * @param bowlItem          빈 그릇 아이템. 레시피 inputs에 있으면 먹은 뒤 그릇을 돌려준다
     * @param bowlReturnPercent 칸 여유가 있을 때 그릇을 돌려주는 확률 (COOK-REQ-031: 90)
     * @param returns           음식 아이템 → 따로 돌려주는 아이템
     */
    public record Eating(String bowlItem, int bowlReturnPercent, Map<String, Return> returns) {}

    /**
     * 먹을 수 있는 음식 아이템 하나의 섭취 효과 (cooking.yml 레시피에서 만든다).
     *
     * @param recipeId  이 아이템을 만드는 레시피
     * @param bowl      레시피에 빈 그릇이 들어가 먹으면 그릇 반환 판정을 한다
     * @param extra     그릇 말고 따로 돌려주는 아이템, 없으면 null
     */
    public record Meal(String recipeId, int hunger, int thirst, List<BuffGrant> buffs, boolean bowl, Return extra) {}

    /** 이 레시피가 완성 음식이면 요리 추가 획득 1회분 (COOK-REQ-044). 정식·음료·가공이면 비어 있다. */
    public Optional<ExtraCooking.Batch> extraBatch(kr.shkworld.shktown.core.workbench.Recipe recipe) {
        return food(recipe.id()).flatMap(food -> extra.batch(recipe, food.station()));
    }

    public Optional<Food> food(String recipeId) {
        return Optional.ofNullable(foods.get(recipeId));
    }

    /**
     * 먹을 수 있는 음식 아이템 ID → 섭취 효과. 허기·갈증·버프 중 하나라도 있는 레시피의 산출물이다 (꺼진 2단계 레시피 포함:
     * 아이템이 있으면 먹을 수 있어야 한다). 한 아이템을 두 레시피가 만들면 설정 오류다.
     */
    public Map<String, Meal> meals() {
        var result = new LinkedHashMap<String, Meal>();
        for (var recipe : profession.recipes()) {
            var food = foods.get(recipe.id());
            if (food == null || (food.hunger() == 0 && food.thirst() == 0 && food.buffs().isEmpty())) {
                continue;
            }
            for (var item : recipe.outputs().keySet()) {
                var meal = new Meal(recipe.id(), food.hunger(), food.thirst(), food.buffs(),
                        recipe.inputs().containsKey(eating.bowlItem()), eating.returns().get(item));
                if (result.putIfAbsent(item, meal) != null) {
                    throw new IllegalArgumentException("같은 음식 아이템 " + item + "을(를) 두 레시피가 만듭니다: "
                            + result.get(item).recipeId() + ", " + recipe.id());
                }
            }
        }
        return result;
    }

    /**
     * {@link #meals()}에서 다른 설정이 이미 회복량을 정한 아이템을 뺀다. 구운 고기(slaughter_cooked_*)는 vitals.yml의 12/15/18을 쓰고
     * cooking.yml의 16/19/22는 레시피 데이터로만 둔다 (cooking.md §5 C-2, 개발자 결정 대기). 두 번 적용하지 않기 위해서다.
     */
    public Map<String, Meal> mealsExcept(Set<String> handledElsewhere) {
        var result = meals();
        result.keySet().removeAll(handledElsewhere);
        return result;
    }

    /** 모든 버프 ID가 vitals.yml buffs에 있는지 확인한다. 없으면 설정 오류 (기동 로그). */
    public void validateBuffs(Set<String> knownBuffIds) {
        foods.forEach((recipeId, food) -> food.buffs().forEach(buff -> {
            if (!knownBuffIds.contains(buff.id())) {
                throw new IllegalArgumentException("recipes." + recipeId + ".buffs: vitals.yml buffs에 없는 버프 ID입니다: " + buff.id());
            }
        }));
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
        return new CookingConfig(profession, Map.copyOf(foods), ExtraCooking.load(yaml.getConfigurationSection("extra-cooking")),
                eating(yaml.getConfigurationSection("eating")));
    }

    private static Food food(ConfigurationSection r) {
        var station = r.getString("station", "");
        if (!STATION_ID.matcher(station).matches()) {
            throw new IllegalArgumentException("station은 cooking_로 시작하는 조리대 ID여야 합니다: " + station);
        }
        for (var old : OLD_BUFF_KEYS) {
            if (r.contains(old)) {
                throw new IllegalArgumentException(old + "은(는) 더 이상 쓰지 않습니다. buffs: [{id: 버프ID, minutes: 분}] 형식으로 바꾸세요.");
            }
        }
        int hunger = ConfigInts.optional(r, "hunger", 0);
        int thirst = ConfigInts.optional(r, "thirst", 0);
        if (Math.abs(hunger) > 100 || Math.abs(thirst) > 100) {
            throw new IllegalArgumentException("hunger·thirst는 -100~100이어야 합니다: " + hunger + ", " + thirst);
        }
        return new Food(station, hunger, thirst, buffs(r));
    }

    private static List<BuffGrant> buffs(ConfigurationSection r) {
        var result = new ArrayList<BuffGrant>();
        var seen = new HashSet<String>();
        int index = 0;
        for (var raw : r.getMapList("buffs")) {
            index++;
            var where = "buffs[" + index + "]";
            for (var key : raw.keySet()) {
                if (!BUFF_KEYS.contains(String.valueOf(key))) {
                    throw new IllegalArgumentException(where + "에 알 수 없는 키 " + key + " (id, minutes, uses)");
                }
            }
            if (!(raw.get("id") instanceof String id) || id.isBlank()) {
                throw new IllegalArgumentException(where + ".id가 필요합니다");
            }
            if (!(raw.get("minutes") instanceof Integer minutes) || minutes < 1) {
                throw new IllegalArgumentException(where + ".minutes는 1 이상 정수여야 합니다: " + raw.get("minutes"));
            }
            Integer uses = null;
            if (raw.containsKey("uses")) {
                if (!(raw.get("uses") instanceof Integer count) || count < 1) {
                    throw new IllegalArgumentException(where + ".uses는 1 이상 정수여야 합니다: " + raw.get("uses"));
                }
                uses = count;
            }
            if (!seen.add(id)) {
                throw new IllegalArgumentException(where + ": 같은 버프 ID " + id + "를 한 음식에 두 번 쓸 수 없습니다");
            }
            result.add(new BuffGrant(id, minutes, uses));
        }
        return List.copyOf(result);
    }

    private static Eating eating(ConfigurationSection section) {
        if (section == null) {
            return new Eating("shktown:crafting_ceramic_bowl", 90, Map.of());
        }
        var bowl = section.getString("bowl-item", "shktown:crafting_ceramic_bowl");
        int percent = ConfigInts.optional(section, "bowl-return-percent", 90);
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("eating.bowl-return-percent는 0~100이어야 합니다: " + percent);
        }
        var returns = new LinkedHashMap<String, Return>();
        var returnSection = section.getConfigurationSection("returns");
        if (returnSection != null) {
            for (var food : returnSection.getKeys(false)) {
                var entry = returnSection.getConfigurationSection(food);
                if (entry == null || entry.getString("item", "").isBlank()) {
                    throw new IllegalArgumentException("eating.returns." + food + ".item이 필요합니다");
                }
                int amount = ConfigInts.optional(entry, "amount", 1);
                int chance = ConfigInts.optional(entry, "percent", 100);
                if (amount < 1 || chance < 0 || chance > 100) {
                    throw new IllegalArgumentException("eating.returns." + food + ": amount는 1 이상, percent는 0~100이어야 합니다");
                }
                returns.put(food, new Return(entry.getString("item"), amount, chance));
            }
        }
        return new Eating(bowl, percent, Map.copyOf(returns));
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
