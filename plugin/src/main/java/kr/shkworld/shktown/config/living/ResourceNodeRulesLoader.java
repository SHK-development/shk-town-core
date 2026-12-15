package kr.shkworld.shktown.config.living;

import static kr.shkworld.shktown.core.living.resource.ResourceNodeRules.*;

import kr.shkworld.shktown.core.living.resource.ResourceNodeRules;
import kr.shkworld.shktown.core.license.LicenseType;
import org.bukkit.configuration.ConfigurationSection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** {@link ResourceNodeRules}를 설정 파일에서 읽고 검증한다. 규칙 판정은 core의 ResourceNodeRules가 맡는다. */
public final class ResourceNodeRulesLoader {
    private ResourceNodeRulesLoader() {}

    public static ResourceNodeRules load(LicenseType type, ConfigurationSection config) {
        var tools = new HashMap<String, Tool>();
        var section = Objects.requireNonNull(config.getConfigurationSection("tools"));
        for (String id : section.getKeys(false)) {
            var tool = Objects.requireNonNull(section.getConfigurationSection(id));
            tools.put(id, new Tool(kr.shkworld.shktown.config.ConfigInts.require(tool, "speed-ticks"), percent(kr.shkworld.shktown.config.ConfigInts.require(tool, "extra-percent"))));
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
        int min = kr.shkworld.shktown.config.ConfigInts.require(config, "node.capacity-min");
        int max = kr.shkworld.shktown.config.ConfigInts.require(config, "node.capacity-max");
        int ticks = kr.shkworld.shktown.config.ConfigInts.require(config, "harvest.ticks");
        int rankSpeed = kr.shkworld.shktown.config.ConfigInts.require(config, "harvest.rank-speed-ticks");
        int interval = kr.shkworld.shktown.config.ConfigInts.require(config, "harvest.hit-interval-ticks");
        int respawn = kr.shkworld.shktown.config.ConfigInts.require(config, "node.respawn-seconds");
        int xp = experiencePerAction(config);
        double reach = config.getDouble("node.reach");
        // 자동 작업이 풀리는 이동 거리. 시점은 제한하지 않고 노드에서 이만큼 멀어지면 취소한다. 기본은 도달 거리 + 3블록.
        double cancelDistance = config.getDouble("node.cancel-distance", reach + 3.0);
        // 우클릭을 누르고 있는 동안 클라이언트는 약 4틱마다 입력을 보낸다. 이 시간 동안 입력이 없으면 버튼을 뗀 것으로 본다. 첫 입력과 연속 입력을 가르는 유예 시간이기도 하다.
        int releaseGrace = kr.shkworld.shktown.config.ConfigInts.optional(config, "node.release-grace-ticks", 6);
        double length = config.getDouble("node.half-length");
        double width = config.getDouble("node.half-width");
        double height = config.getDouble("node.height");
        if (min < 1 || max < min || max == Integer.MAX_VALUE || interval < 1 || xp < 1 || respawn < 1
                || reach <= 0 || cancelDistance < reach || releaseGrace < 5 || releaseGrace > 40 || width <= 0 || length <= 0 || height <= 0 || rankSpeed < 0 || tools.isEmpty()
                || tools.values().stream().anyMatch(tool -> tool.speed() < 0 || ticks - 4L * rankSpeed - tool.speed() < 1)) {
            throw new IllegalArgumentException(type.getId() + " 자원 노드 설정의 수치가 올바르지 않습니다.");
        }
        return new ResourceNodeRules(type, required(config, "node.mob"), required(config, "node.tag"), min, max,
                1_000L * respawn, reach, cancelDistance, releaseGrace, length, width, height, ticks, rankSpeed, xp, interval,
                required(config, "harvest.hit-sound"), required(config, "harvest.finish-sound"),
                config.getString("harvest.progress-model-prefix"), config.getString("harvest.hint-model"), Map.copyOf(tools), List.copyOf(drops),
                Map.copyOf(weights), Map.copyOf(extras));
    }

    public static int experiencePerAction(ConfigurationSection config) {
        if (config.contains("harvest.xp-per-action")) {
            return kr.shkworld.shktown.config.ConfigInts.require(config, "harvest.xp-per-action");
        }
        return config.contains("harvest.xp-per-item") ? kr.shkworld.shktown.config.ConfigInts.require(config, "harvest.xp-per-item") : 0;
    }

    public static String required(ConfigurationSection config, String path) {
        String value = config.getString(path, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException("필수 설정이 비어 있습니다: " + path);
        }
        return value;
    }
}
