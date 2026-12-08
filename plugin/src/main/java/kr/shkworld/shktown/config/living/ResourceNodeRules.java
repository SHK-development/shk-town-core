package kr.shkworld.shktown.config.living;

import kr.shkworld.shktown.core.license.LicenseType;
import org.bukkit.configuration.ConfigurationSection;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record ResourceNodeRules(LicenseType license, String mob, String tag, int min, int max, long respawnMillis,
                      double reach, double halfLength, double halfWidth, double height, int ticks, int rankSpeed,
                      int xp, int hitInterval, String hitSound, String finishSound, String progressPrefix,
                      Map<String, Tool> tools, List<String> drops, Map<Integer, List<Integer>> weights,
                      Map<String, Integer> extras) {
    /** 추가 아이템 확률의 분모: 값은 만분율(0.01% 단위)이다. */
    public static final int EXTRA_SCALE = 10_000;

    public record Tool(int speed, int extraPercent) {}

    public static ResourceNodeRules load(LicenseType type, ConfigurationSection config) {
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
            if (values.size() != drops.size() || values.stream().mapToInt(ResourceNodeRules::percent).sum() != 100) {
                throw new IllegalArgumentException(type.getId() + " " + grade + "급 보상 확률 합은 100이어야 합니다.");
            }
            weights.put(grade, List.copyOf(values));
        }
        var extras = new HashMap<String, Integer>();
        var extraSection = config.getConfigurationSection("drops.extras");
        if (extraSection != null) {
            for (String id : extraSection.getKeys(false)) {
                extras.put(id, basisPoints(id, extraSection.getDouble(id)));
            }
        }
        int min = config.getInt("node.capacity-min");
        int max = config.getInt("node.capacity-max");
        int ticks = config.getInt("harvest.ticks");
        int rankSpeed = config.getInt("harvest.rank-speed-ticks");
        int interval = config.getInt("harvest.hit-interval-ticks");
        int respawn = config.getInt("node.respawn-seconds");
        int xp = experiencePerAction(config);
        double reach = config.getDouble("node.reach");
        double length = config.getDouble("node.half-length");
        double width = config.getDouble("node.half-width");
        double height = config.getDouble("node.height");
        if (min < 1 || max < min || max == Integer.MAX_VALUE || interval < 1 || xp < 1 || respawn < 1
                || reach <= 0 || width <= 0 || length <= 0 || height <= 0 || rankSpeed < 0 || tools.isEmpty()
                || tools.values().stream().anyMatch(tool -> tool.speed() < 0 || ticks - 4L * rankSpeed - tool.speed() < 1)) {
            throw new IllegalArgumentException(type.getId() + " 채취 설정의 수치가 올바르지 않습니다.");
        }
        return new ResourceNodeRules(type, required(config, "node.mob"), required(config, "node.tag"), min, max,
                1_000L * respawn, reach, length, width, height, ticks, rankSpeed, xp, interval,
                required(config, "harvest.hit-sound"), required(config, "harvest.finish-sound"),
                config.getString("harvest.progress-model-prefix"), Map.copyOf(tools), List.copyOf(drops),
                Map.copyOf(weights), Map.copyOf(extras));
    }

    /**
     * 성공적으로 완료된 채취 1회당 경험치. 이전 키 {@code harvest.xp-per-item}은 서버 데이터 폴더에 이미 저장된
     * 설정 파일을 위해 읽기만 지원한다 (새 키가 없을 때만 사용, 파일은 수정하지 않는다).
     */
    public static int experiencePerAction(ConfigurationSection config) {
        if (config.contains("harvest.xp-per-action")) {
            return config.getInt("harvest.xp-per-action");
        }
        return config.getInt("harvest.xp-per-item");
    }

    public static String required(ConfigurationSection config, String path) {
        String value = config.getString(path, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException("필수 설정이 비어 있습니다: " + path);
        }
        return value;
    }

    public static int percent(int value) {
        if (value < 0 || value > 100) {
            throw new IllegalArgumentException("확률은 0에서 100 사이여야 합니다.");
        }
        return value;
    }

    /**
     * 추가 아이템 확률(퍼센트, 소수 둘째 자리까지)을 만분율로 바꾼다. 설정의 정수 10은 그대로 10%이고(이전 설정 호환),
     * 0.4는 0.4%다. 0.005처럼 만분율로 나타낼 수 없는 값은 조용히 반올림하지 않고 거부한다.
     */
    public static int basisPoints(String id, double percent) {
        double scaled = percent * 100;
        long rounded = Math.round(scaled);
        if (!(percent >= 0 && percent <= 100) || Math.abs(scaled - rounded) > 1e-6) {
            throw new IllegalArgumentException("추가 아이템 확률은 0~100%, 소수 둘째 자리까지입니다: " + id + " = " + percent);
        }
        return (int) rounded;
    }

    /** 추가 아이템 판정. roll은 0 이상 {@link #EXTRA_SCALE} 미만이며 만분율 확률 미만이면 준다. */
    public static boolean extraDrops(int basisPoints, int roll) {
        return roll < basisPoints;
    }

    /** 도구의 추가 획득 판정. roll은 0~99이며 extraPercent 미만이면 자원을 1개 더 준다. */
    public int quantity(int roll, Tool tool) {
        return roll < tool.extraPercent() ? 2 : 1;
    }

    /** 자원 노드 수확 1회의 경험치. 추가 획득으로 늘지 않는다 (POLICIES-POL-032). */
    public int experience() {
        return xp;
    }

    public int duration(int grade, Tool tool) {
        return ticks - (9 - Math.max(5, grade)) * rankSpeed - tool.speed();
    }

    public String drop(int grade, int roll) {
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
