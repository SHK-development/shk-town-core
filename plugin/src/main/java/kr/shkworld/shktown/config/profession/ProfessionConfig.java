package kr.shkworld.shktown.config.profession;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.Blueprints;
import kr.shkworld.shktown.core.workbench.Recipe;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 전문 직업 설정 (woodworking.yml, smelting.yml …). 경제·밸런스 수치는 모두 여기서 바꾼다.
 *
 * @param promotions 현재 등급 → 다음 등급으로 가는 조건. 없는 등급은 승급할 수 없다.
 * @param gradeBonus 등급별 성공률 보너스(%p). 보상표 레시피(재활용)에서는 모든 개별 판정에 더하는 %p다.
 * @param cancelOnDamage 생산 중 피격되면 멈춘다 (재활용 기획서 마). 기본 false
 * @param repeat         한 번 끝나면 같은 레시피를 자동 반복한다 (POL-054 화로식, 기본 true). false면 1회만 하고 멈춘다
 *                       (재활용 기획서 "일괄 재활용 불가"의 해석이 정해지면 고른다, T-PM-005)
 * @param lockMovement   생산 중 제자리 이동을 막는다 (재활용 기획서 "작업 중 이동 불가" 해석용, 기본 false = 멀어지면 중단)
 * @param gradeSeconds   등급별 1회 생산 시간(초). 목록에 없는 등급은 레시피의 seconds (요리 6.5초·6초). 기본은 비어 있다
 * @param blueprint      도면 규칙(제작). 도면이 필요한 레시피가 있는 직업만 설정한다 ({@link Blueprints})
 * @param experienceLimit 승급 경로가 없는 등급의 경험치 상한 (예: 제작 2급 10,000, 요리 2급 20,000. 상한까지 쌓이고 승급은
 *                       없다). 승급 경로가 있는 등급의 상한은 {@code promotions}의 xp라 여기에 쓰지 않는다
 */
public record ProfessionConfig(LicenseType license, String name, String certificateItem, Optional<Purchase> purchase,
                               Map<ProfessionalGrade, Promotion> promotions, Map<ProfessionalGrade, Double> gradeBonus,
                               List<Recipe> recipes, boolean cancelOnDamage, boolean repeat, boolean lockMovement,
                               Map<ProfessionalGrade, Double> gradeSeconds, Optional<Blueprints.Rules> blueprint,
                               Map<ProfessionalGrade, Integer> experienceLimit) {
    /**
     * @param requiresHistory 구매하려면 이 전문 라이센스를 한 번이라도 취득한 이력이 있어야 한다 (재활용 → 제작, LICENSE-REQ-022).
     *                        해제해도 이력은 남는다
     */
    public record Purchase(long price, Map<String, Integer> materials, Optional<LicenseType> requiresHistory) {}

    public record Promotion(int xp, long price, Map<String, Integer> materials) {}

    public double bonus(ProfessionalGrade grade) {
        return gradeBonus.getOrDefault(grade, 0.0);
    }

    /** 이 등급이 레시피를 한 번 만드는 데 걸리는 시간(초). */
    public double seconds(ProfessionalGrade grade, Recipe recipe) {
        return gradeSeconds.getOrDefault(grade, recipe.seconds());
    }

    public Optional<Recipe> recipe(String id) {
        return recipes.stream().filter(r -> r.id().equalsIgnoreCase(id)).findFirst();
    }

    public static ProfessionConfig load(LicenseType license, ConfigurationSection yaml) {
        String name = yaml.getString("name", license.getId());
        String certificate = require(yaml, "certificate-item");
        Optional<Purchase> purchase = Optional.empty();
        var buy = yaml.getConfigurationSection("license-purchase");
        if (buy != null) {
            purchase = Optional.of(new Purchase(positive(buy, "price"), amounts(buy.getConfigurationSection("materials")),
                    requiredHistory(buy)));
        }
        var promotions = new EnumMap<ProfessionalGrade, Promotion>(ProfessionalGrade.class);
        var promo = yaml.getConfigurationSection("promotions");
        if (promo != null) {
            for (var key : promo.getKeys(false)) {
                var grade = ProfessionalGrade.ofCode(key);
                if (grade.next().isEmpty()) {
                    throw new IllegalArgumentException("promotions." + key + ": 1급은 더 승급할 수 없습니다.");
                }
                var rule = promo.getConfigurationSection(key);
                int xp = kr.shkworld.shktown.config.ConfigInts.optional(rule, "xp", -1);
                if (xp < 0) {
                    throw new IllegalArgumentException("promotions." + key + ".xp가 필요합니다.");
                }
                promotions.put(grade, new Promotion(xp, positive(rule, "price"),
                        amounts(rule.getConfigurationSection("materials"))));
            }
        }
        var bonus = new EnumMap<ProfessionalGrade, Double>(ProfessionalGrade.class);
        var grades = yaml.getConfigurationSection("grade-bonus");
        if (grades != null) {
            for (var key : grades.getKeys(false)) {
                bonus.put(ProfessionalGrade.ofCode(key), grades.getDouble(key));
            }
        }
        var gradeSeconds = new EnumMap<ProfessionalGrade, Double>(ProfessionalGrade.class);
        var seconds = yaml.getConfigurationSection("grade-seconds");
        if (seconds != null) {
            for (var key : seconds.getKeys(false)) {
                double value = seconds.getDouble(key);
                if (!(value > 0)) {
                    throw new IllegalArgumentException("grade-seconds." + key + "는 0보다 커야 합니다: " + seconds.get(key));
                }
                gradeSeconds.put(ProfessionalGrade.ofCode(key), value);
            }
        }
        var recipes = new ArrayList<Recipe>();
        var section = yaml.getConfigurationSection("recipes");
        if (section != null) {
            for (var id : section.getKeys(false)) {
                recipes.add(recipe(license.getId(), id, section.getConfigurationSection(id)));
            }
        }
        var limits = new EnumMap<ProfessionalGrade, Integer>(ProfessionalGrade.class);
        var limitSection = yaml.getConfigurationSection("experience-limit");
        if (limitSection != null) {
            for (var key : limitSection.getKeys(false)) {
                var grade = ProfessionalGrade.ofCode(key);
                if (promotions.containsKey(grade)) {
                    throw new IllegalArgumentException("experience-limit." + key + ": 승급 경로가 있는 등급의 상한은 promotions의 xp입니다.");
                }
                int limit = kr.shkworld.shktown.config.ConfigInts.optional(limitSection, key, -1);
                if (limit < 1) {
                    throw new IllegalArgumentException("experience-limit." + key + "는 1 이상의 경험치여야 합니다.");
                }
                limits.put(grade, limit);
            }
        }
        var blueprint = blueprintRules(yaml.getConfigurationSection("blueprint"));
        for (var recipe : recipes) {
            if (recipe.blueprint().isPresent() && blueprint.isEmpty()) {
                throw new IllegalArgumentException("recipes." + recipe.id() + ": 도면이 필요한 레시피는 blueprint 설정(chances, pick, "
                        + "protection-item)이 있어야 합니다.");
            }
        }
        return new ProfessionConfig(license, name, certificate, purchase, Map.copyOf(promotions), Map.copyOf(bonus),
                List.copyOf(recipes), flag(yaml, "cancel-on-damage", false), flag(yaml, "repeat", true),
                flag(yaml, "lock-movement", false), Map.copyOf(gradeSeconds), blueprint, Map.copyOf(limits));
    }

    /** blueprint: {chances: 기본 기회, pick: fewest-first|most-first, protection-item: 도면 보호권 아이템 ID} */
    /** {@code requires-history: crafting}: 선행 전문 라이센스 ID. 모르는 ID거나 전문이 아니면 설정 오류다. */
    private static Optional<LicenseType> requiredHistory(ConfigurationSection buy) {
        String id = buy.getString("requires-history");
        if (id == null) {
            return Optional.empty();
        }
        var type = LicenseType.byId(id).filter(t -> t.getCategory() == kr.shkworld.shktown.core.license.LicenseCategory.PROFESSIONAL)
                .orElseThrow(() -> new IllegalArgumentException("license-purchase.requires-history: 전문 라이센스 ID가 아닙니다: " + id));
        return Optional.of(type);
    }

    private static Optional<Blueprints.Rules> blueprintRules(ConfigurationSection section) {
        if (section == null) {
            return Optional.empty();
        }
        return Optional.of(new Blueprints.Rules(kr.shkworld.shktown.config.ConfigInts.optional(section, "chances", 3),
                Blueprints.Pick.ofCode(section.getString("pick", Blueprints.Pick.FEWEST_FIRST.code())),
                require(section, "protection-item")));
    }

    private static boolean flag(ConfigurationSection yaml, String key, boolean fallback) {
        var value = yaml.get(key, fallback);
        if (!(value instanceof Boolean result)) {
            throw new IllegalArgumentException(key + "는 true 또는 false여야 합니다: " + value);
        }
        return result;
    }

    /** 레시피 한 개. 작업대 설정과 다른 콘텐츠(제작·요리·재활용)도 같은 형식을 쓴다. */
    public static Recipe recipe(String profession, String id, ConfigurationSection r) {
        if (r == null) {
            throw new IllegalArgumentException("recipes." + id + "가 비어 있습니다.");
        }
        try {
            var failures = new ArrayList<Recipe.FailureRule>();
            for (var raw : r.getMapList("failure")) {
                var destroy = new LinkedHashMap<String, Integer>();
                if (raw.get("destroy") instanceof Map<?, ?> map) {
                    map.forEach((k, v) -> destroy.put(String.valueOf(k), Integer.parseInt(String.valueOf(v))));
                }
                failures.add(new Recipe.FailureRule(Double.parseDouble(String.valueOf(raw.get("chance"))), destroy));
            }
            Optional<Recipe.ToolUse> tool = Optional.empty();
            var toolSection = r.getConfigurationSection("tool");
            if (toolSection != null) {
                tool = Optional.of(new Recipe.ToolUse(require(toolSection, "item"), kr.shkworld.shktown.config.ConfigInts.optional(toolSection, "durability", 1)));
            }
            var rewards = new ArrayList<Recipe.Reward>();
            for (var raw : r.getMapList("rewards")) {
                var item = raw.get("item");
                if (!(item instanceof String text) || text.isBlank()) {
                    throw new IllegalArgumentException("rewards의 item이 필요합니다.");
                }
                if (!(raw.get("chance") instanceof Number chance)) {
                    throw new IllegalArgumentException("rewards " + text + "의 chance(%)는 숫자여야 합니다.");
                }
                var rolls = raw.containsKey("rolls") ? raw.get("rolls") : 1;
                if (!(rolls instanceof Integer count)) {
                    throw new IllegalArgumentException("rewards " + text + "의 rolls는 정수여야 합니다: " + rolls);
                }
                rewards.add(new Recipe.Reward(text, chance.doubleValue(), count));
            }
            Optional<Recipe.Hammer> hammer = Optional.empty();
            var hammerSection = r.getConfigurationSection("hammer");
            if (hammerSection != null) {
                if (!hammerSection.contains("failure-consume") || !(hammerSection.get("failure-consume") instanceof Number consume)) {
                    throw new IllegalArgumentException("hammer.failure-consume(실패 시 망치가 소모될 확률 %)는 숫자여야 합니다.");
                }
                hammer = Optional.of(new Recipe.Hammer(require(hammerSection, "item"), consume.doubleValue()));
            }
            Optional<String> blueprint = Optional.empty();
            if (r.contains("blueprint")) {
                if (!(r.get("blueprint") instanceof String blueprintId) || blueprintId.isBlank()) {
                    throw new IllegalArgumentException("blueprint는 도면 아이템 ID여야 합니다.");
                }
                blueprint = Optional.of(blueprintId);
            }
            String unlock = r.getString("unlock", "any");
            int rank = "any".equalsIgnoreCase(unlock) ? Recipe.ANY_RANK : ProfessionalGrade.ofCode(unlock).number();
            return new Recipe(id, r.getString("name", id), profession, rank, amounts(r.getConfigurationSection("inputs")),
                    amounts(r.getConfigurationSection("outputs")), r.getDouble("seconds", 5), r.getDouble("success-rate", 100),
                    kr.shkworld.shktown.config.ConfigInts.optional(r, "xp.success", 0), kr.shkworld.shktown.config.ConfigInts.optional(r, "xp.failure", 0), failures, kr.shkworld.shktown.config.ConfigInts.optionalLong(r, "fee", 0), tool,
                    r.getBoolean("enabled", true), rewards, unitDestroy(r), hammer, blueprint,
                    amounts(r.getConfigurationSection("returns")));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("recipes." + id + ": " + e.getMessage(), e);
        }
    }

    static Map<String, Integer> amounts(ConfigurationSection section) {
        var result = new LinkedHashMap<String, Integer>();
        if (section != null) {
            for (var key : section.getKeys(false)) {
                int amount = kr.shkworld.shktown.config.ConfigInts.require(section, key);
                if (amount < 1) {
                    throw new IllegalArgumentException(section.getCurrentPath() + "." + key + "는 1 이상이어야 합니다.");
                }
                result.put(key, amount);
            }
        }
        return result;
    }

    private static long positive(ConfigurationSection section, String key) {
        long value = kr.shkworld.shktown.config.ConfigInts.optionalLong(section, key, -1);
        if (value < 0) {
            throw new IllegalArgumentException(section.getCurrentPath() + "." + key + "는 0 이상이어야 합니다.");
        }
        return value;
    }

    private static String require(ConfigurationSection section, String key) {
        var value = section.getString(key, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException(section.getCurrentPath() + "." + key + "가 필요합니다.");
        }
        return value;
    }

    /** failure-unit-destroy: 실패 시 재료 개당 파괴 확률(%). 숫자가 아니면 거부. 없으면 0(사용 안 함). */
    private static double unitDestroy(org.bukkit.configuration.ConfigurationSection r) {
        if (!r.contains("failure-unit-destroy")) {
            return 0;
        }
        if (!(r.get("failure-unit-destroy") instanceof Number value)) {
            throw new IllegalArgumentException("failure-unit-destroy는 확률(%) 숫자여야 합니다: " + r.get("failure-unit-destroy"));
        }
        return value.doubleValue();
    }
}
