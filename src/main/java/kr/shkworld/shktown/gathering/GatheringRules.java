package kr.shkworld.shktown.gathering;

import kr.shkworld.shktown.license.LicenseType;
import org.bukkit.configuration.ConfigurationSection;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

record GatheringRules(LicenseType license, String mob, String tag, int min, int max, long respawnMillis,
                      double reach, double halfLength, double halfWidth, double height, int ticks, int rankSpeed,
                      int xp, int hitInterval, String hitSound, String finishSound, String progressPrefix,
                      Map<String, Tool> tools, List<String> drops, Map<Integer, List<Integer>> weights,
                      Map<String, Integer> extras) {
    record Tool(int speed, int extraPercent) {}

    static GatheringRules load(LicenseType type, ConfigurationSection config) {
        var tools = new HashMap<String, Tool>();
        var section = Objects.requireNonNull(config.getConfigurationSection("tools"));
        for (String id : section.getKeys(false)) {
            var tool = Objects.requireNonNull(section.getConfigurationSection(id));
            tools.put(id, new Tool(tool.getInt("speed-ticks"), percent(tool.getInt("extra-percent"))));
        }
        var drops = config.getStringList("drops.ids");
        var weights = new HashMap<Integer, List<Integer>>();
        for (int grade = 5; grade <= 9; grade++) {
            var values = config.getIntegerList("drops.weights." + grade);
            if (values.size() != drops.size() || values.stream().mapToInt(GatheringRules::percent).sum() != 100) {
                throw new IllegalArgumentException(type.getId() + " " + grade + "급 보상 확률 합은 100이어야 합니다.");
            }
            weights.put(grade, List.copyOf(values));
        }
        var extras = new HashMap<String, Integer>();
        var extraSection = config.getConfigurationSection("drops.extras");
        if (extraSection != null) {
            for (String id : extraSection.getKeys(false)) {
                extras.put(id, percent(extraSection.getInt(id)));
            }
        }
        int min = config.getInt("node.capacity-min");
        int max = config.getInt("node.capacity-max");
        int ticks = config.getInt("harvest.ticks");
        int rankSpeed = config.getInt("harvest.rank-speed-ticks");
        int interval = config.getInt("harvest.hit-interval-ticks");
        int respawn = config.getInt("node.respawn-seconds");
        int xp = config.getInt("harvest.xp-per-item");
        double reach = config.getDouble("node.reach");
        double length = config.getDouble("node.half-length");
        double width = config.getDouble("node.half-width");
        double height = config.getDouble("node.height");
        if (min < 1 || max < min || max == Integer.MAX_VALUE || interval < 1 || xp < 1 || respawn < 1
                || reach <= 0 || width <= 0 || length <= 0 || height <= 0 || rankSpeed < 0 || tools.isEmpty()
                || tools.values().stream().anyMatch(tool -> tool.speed() < 0 || ticks - 4L * rankSpeed - tool.speed() < 1)) {
            throw new IllegalArgumentException(type.getId() + " 채취 설정의 수치가 올바르지 않습니다.");
        }
        return new GatheringRules(type, required(config, "node.mob"), required(config, "node.tag"), min, max,
                1_000L * respawn, reach, length, width, height, ticks, rankSpeed, xp, interval,
                required(config, "harvest.hit-sound"), required(config, "harvest.finish-sound"),
                config.getString("harvest.progress-model-prefix"), Map.copyOf(tools), List.copyOf(drops),
                Map.copyOf(weights), Map.copyOf(extras));
    }

    static String required(ConfigurationSection config, String path) {
        String value = config.getString(path, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException("필수 설정이 비어 있습니다: " + path);
        }
        return value;
    }

    static int percent(int value) {
        if (value < 0 || value > 100) {
            throw new IllegalArgumentException("확률은 0에서 100 사이여야 합니다.");
        }
        return value;
    }

    int duration(int grade, Tool tool) {
        return ticks - (9 - Math.max(5, grade)) * rankSpeed - tool.speed();
    }

    String drop(int grade, int roll) {
        var values = weights.get(Math.max(5, grade));
        for (int index = 0; index < values.size(); index++) {
            roll -= values.get(index);
            if (roll < 0) {
                return drops.get(index);
            }
        }
        throw new IllegalArgumentException("광물 판정 값이 범위를 벗어났습니다.");
    }
}
