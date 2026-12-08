package kr.shkworld.shktown.config.living;

import org.bukkit.configuration.ConfigurationSection;

import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 직업별 경제 활동 설정: 기본 도구 구매, 승급, 교환, 일일 납품 (RESOURCE-NODE-DEC-004). 서버 시작 시 한 번 읽고 검증한다.
 * 섹션이 없으면 그 기능은 꺼진다 (모든 생활 콘텐츠에 같은 기능을 강제하지 않음). 형식이 잘못되면 시작 시 예외를 던진다.
 */
public record LivingJobOffers(Optional<Tool> tool, Map<Integer, Promotion> promotions, Map<String, Trade> exchanges,
                 Optional<Delivery> delivery) {
    public record Tool(String item, int price) {}

    public record Promotion(int xp, int price, Map<String, Integer> materials) {}

    /** 재료를 받고 돈 또는 상자(또는 둘 다)를 준다. box는 없으면 null. */
    public record Trade(String item, int amount, int money, String box) {
        public Map<String, Integer> materials() {
            return Map.of(item, amount);
        }
    }

    /** quests의 키는 소문자 (명령 인자를 소문자로 바꿔 찾는다). */
    public record Delivery(ZoneId zone, Map<String, Trade> quests) {}

    public static LivingJobOffers load(ConfigurationSection config) {
        return new LivingJobOffers(tool(config), promotions(config), trades(config.getConfigurationSection("exchanges"), false),
                delivery(config));
    }

    /** {@code basic-axe}는 이미 배포된 벌목 설정 파일을 위한 이전 키다 (새 키가 없을 때만 읽음, 파일은 수정하지 않음). */
    private static Optional<Tool> tool(ConfigurationSection config) {
        var section = config.getConfigurationSection("basic-tool");
        if (section == null) {
            section = config.getConfigurationSection("basic-axe");
        }
        if (section == null) {
            return Optional.empty();
        }
        return Optional.of(new Tool(ResourceNodeRulesLoader.required(section, "item"), positive(section, "price")));
    }

    private static Map<Integer, Promotion> promotions(ConfigurationSection config) {
        var result = new LinkedHashMap<Integer, Promotion>();
        var section = config.getConfigurationSection("promotions");
        if (section == null) {
            return Map.of();
        }
        for (String key : section.getKeys(false)) {
            int grade;
            try {
                grade = Integer.parseInt(key);
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException("승급 등급은 숫자여야 합니다: " + path(section, key));
            }
            if (grade < 6 || grade > 9) {
                throw new IllegalArgumentException("승급할 수 있는 등급은 9~6급입니다: " + path(section, key));
            }
            var rule = required(section, key);
            var materialSection = required(rule, "materials");
            var materials = new LinkedHashMap<String, Integer>();
            for (String item : materialSection.getKeys(false)) {
                materials.put(item, positive(materialSection, item));
            }
            if (materials.isEmpty()) {
                throw new IllegalArgumentException("승급 재료가 비어 있습니다: " + path(rule, "materials"));
            }
            result.put(grade, new Promotion(positive(rule, "xp"), positive(rule, "price"), Map.copyOf(materials)));
        }
        return Map.copyOf(result);
    }

    private static Optional<Delivery> delivery(ConfigurationSection config) {
        var section = config.getConfigurationSection("delivery");
        if (section == null) {
            return Optional.empty();
        }
        var zone = ZoneId.of(ResourceNodeRulesLoader.required(section, "timezone"));
        var quests = trades(required(section, "ends"), true);
        if (quests.isEmpty()) {
            throw new IllegalArgumentException("납품 퀘스트가 비어 있습니다: " + path(section, "ends"));
        }
        return Optional.of(new Delivery(zone, quests));
    }

    private static Map<String, Trade> trades(ConfigurationSection section, boolean lowerCaseKeys) {
        if (section == null) {
            return Map.of();
        }
        var result = new LinkedHashMap<String, Trade>();
        for (String key : section.getKeys(false)) {
            var rule = required(section, key);
            int money = rule.getInt("money");
            String box = rule.getString("box");
            if (money < 0 || (box != null && box.isBlank()) || (money == 0 && box == null)) {
                throw new IllegalArgumentException("보상은 0 이상의 돈 또는 상자가 필요합니다: " + rule.getCurrentPath());
            }
            String name = lowerCaseKeys ? key.toLowerCase(Locale.ROOT) : key;
            if (result.put(name, new Trade(ResourceNodeRulesLoader.required(rule, "item"), positive(rule, "amount"), money, box)) != null) {
                throw new IllegalArgumentException("대소문자만 다른 중복 키: " + rule.getCurrentPath());
            }
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    private static ConfigurationSection required(ConfigurationSection section, String key) {
        var child = section.getConfigurationSection(key);
        if (child == null) {
            throw new IllegalArgumentException("필수 설정이 비어 있습니다: " + path(section, key));
        }
        return child;
    }

    private static int positive(ConfigurationSection section, String key) {
        int value = section.getInt(key);
        if (value <= 0) {
            throw new IllegalArgumentException("양수 설정이 필요합니다: " + path(section, key));
        }
        return value;
    }

    private static String path(ConfigurationSection section, String key) {
        return section.getCurrentPath().isEmpty() ? key : section.getCurrentPath() + "." + key;
    }
}
