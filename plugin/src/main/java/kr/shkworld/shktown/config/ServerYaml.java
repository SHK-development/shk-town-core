package kr.shkworld.shktown.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 직업·생산 설정 파일(plugins/SHKTown/*.yml)을 읽는다. 서버 파일이 없으면 JAR 기본값을 복사한다.
 *
 * <p>서버 파일이 이미 있으면 Bukkit은 JAR의 새 키를 넣어 주지 않는다. 그래서 JAR을 바꿔도 서버에서 새 설정이 조용히 빠질 수 있다
 * (QA N3: 벌목 희귀 3종 확률이 서버 woodcutting.yml에 없어 드롭이 꺼진 채 동작). 다음과 같이 처리한다.
 * <ul>
 *   <li><b>값 하나짜리 키</b>가 서버 파일에 없으면 JAR 기본값으로 동작한다 ({@link YamlConfiguration#setDefaults}).
 *       섹션이 서버 파일에 통째로 없으면 값 조회({@code getInt("node.x")})는 JAR 기본값이지만, 키 나열
 *       ({@code getConfigurationSection("node").getKeys(false)})은 빈 목록이라 나열해 읽는 곳은 꺼진다(경고는 남는다).</li>
 *   <li><b>목록형 섹션</b>(작업대, 교환처럼 키를 나열해 읽는 곳)은 기본적으로 합치지 않는다. 서버에서 일부러 지운 항목이
 *       되살아나면 안 되기 때문이다. 예외: 호출자가 지정한 섹션(추가 드롭 확률처럼 새 항목이 빠지면 기능이 조용히 꺼지고,
 *       값 0으로 끌 수 있는 곳)은 빠진 항목만 JAR 기본값으로 채운다.</li>
 *   <li><b>선택 구간</b>(라이센스 구매, 승급 재료, 레시피의 망치·도구처럼 {@link #written}으로 읽는 곳)은 서버 파일에 없으면
 *       그 기능이 꺼지거나 그 조건이 없는 것으로 본다. JAR 기본값을 쓰지 않는다.</li>
 *   <li>어느 쪽이든 서버 파일에 없는 JAR 키를 기동 로그에 <b>경고</b>로 남긴다. 통째로 없는 구간과 값 하나가 빠진 것을 나눠
 *       적는다. 운영자는 이 목록을 보고 서버 파일에 넣거나, 의도한 차이면 그대로 둔다.</li>
 * </ul>
 */
public final class ServerYaml {
    /** 경고에 보여 줄 키 최대 개수 (나머지는 개수만). */
    static final int SHOWN = 20;

    /**
     * 파일별로 서버에 없는 항목을 JAR 기본값에서 채울 목록형 섹션. 새 항목이 빠지면 기능이 조용히 꺼지는 곳에만 쓴다.
     * 채운 항목은 메모리에만 있고 파일은 바꾸지 않는다.
     */
    private static final Map<String, String[]> MERGED = Map.of(
            "woodcutting.yml", new String[]{"drops.extras"}, "mining.yml", new String[]{"drops.extras"},
            "fishing.yml", new String[]{"drops.extras"}, "farming.yml", new String[]{"drops.extras"},
            "skinning.yml", new String[]{"drops.extras"},
            "civil-service.yml", new String[]{"radio", "alert-levels", "rank-quotas", "police.gear"});

    private ServerYaml() {}

    /** 기동과 {@code /shktown reload}가 같은 규칙으로 읽는다. 문법 오류면 예외. */
    public static YamlConfiguration load(JavaPlugin plugin, String name) throws IOException {
        var path = plugin.getDataFolder().toPath().resolve(name);
        if (Files.notExists(path)) {
            plugin.saveResource(name, false);
        }
        var yaml = new YamlConfiguration();
        try {
            yaml.load(path.toFile());
        } catch (InvalidConfigurationException error) {
            throw new IOException("설정을 읽을 수 없습니다: " + name, error);
        }
        var defaults = jarDefaults(plugin, name);
        if (defaults != null) {
            var merged = merge(yaml, defaults, MERGED.getOrDefault(name, new String[0]));
            if (!merged.isEmpty()) {
                plugin.getLogger().warning(name + ": 서버 파일에 없는 항목을 JAR 기본값으로 추가 적용 " + merged.size() + "개 "
                        + "(끄려면 서버 파일에 값 0으로 넣으세요): " + summary(merged));
            }
            var missing = missingKeys(yaml, defaults);
            var sections = missingSections(yaml, missing);
            if (!sections.isEmpty()) {
                plugin.getLogger().warning(name + ": 서버 파일에 통째로 없는 구간 " + sections.size() + "개 "
                        + "(구매·재료·망치 같은 선택 기능과 목록 항목은 꺼진 상태이고, 그 밖의 값은 JAR 기본값으로 동작합니다. "
                        + "필요하면 서버 파일에 넣으세요): " + summary(sections));
            }
            var values = missing.stream().filter(key -> missingSection(yaml, key) == null).toList();
            if (!values.isEmpty()) {
                plugin.getLogger().warning(name + ": 서버 파일에 없는 기본 설정 " + values.size() + "개 "
                        + "(값 하나짜리는 JAR 기본값으로 동작하고, 목록 항목은 적용되지 않습니다. 필요하면 서버 파일에 넣으세요): "
                        + summary(values));
            }
            yaml.setDefaults(defaults);
        }
        return yaml;
    }

    /**
     * 목록형 섹션을 읽되 서버 파일에 섹션이 통째로 없으면 JAR 기본값의 섹션을 돌려준다. 그냥 {@code getConfigurationSection}을 쓰면
     * Bukkit이 빈 섹션을 만들어 주므로 기능이 조용히 꺼진다. 서버 파일에 빈 맵 {@code {}}으로 적은 것은 그대로 비어 있다(끄기).
     *
     * @return 서버 파일에도 JAR에도 없으면 null
     */
    public static ConfigurationSection sectionOrDefault(ConfigurationSection config, String path) {
        var root = config.getRoot();
        if (config.contains(path, true) || root == null || root.getDefaults() == null) {
            return config.getConfigurationSection(path);
        }
        return root.getDefaults().getConfigurationSection(path);
    }

    /**
     * 서버 파일에 적힌 섹션만 돌려준다(없으면 null). 없으면 꺼지는 선택 섹션에 쓴다. JAR 기본값이 연결된 설정에서
     * {@code getConfigurationSection}을 바로 쓰면 지운 섹션도 빈 섹션으로 만들어 주므로, 기능이 꺼지지 않고 필수 값 오류로
     * 파일 전체가 거부되거나 JAR 값 일부만으로 켜진다.
     */
    public static ConfigurationSection written(ConfigurationSection config, String key) {
        return config.contains(key, true) ? config.getConfigurationSection(key) : null;
    }

    /** JAR에 같은 이름의 기본 파일이 없으면 null. */
    static YamlConfiguration jarDefaults(JavaPlugin plugin, String name) throws IOException {
        try (var stream = plugin.getResource(name)) {
            if (stream == null) {
                return null;
            }
            try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                return YamlConfiguration.loadConfiguration(reader);
            }
        }
    }

    /** 지정한 섹션에서 서버에 없는 JAR 항목을 서버 설정(메모리)에 넣고, 넣은 키를 돌려준다. 서버에 섹션이 없으면 섹션째 넣는다. */
    static List<String> merge(YamlConfiguration server, YamlConfiguration defaults, String... sections) {
        var merged = new ArrayList<String>();
        for (var section : sections) {
            var source = defaults.getConfigurationSection(section);
            if (source == null) {
                continue;
            }
            for (var key : source.getKeys(false)) {
                var path = section + "." + key;
                if (!server.contains(path, true)) {
                    server.set(path, source.get(key));
                    merged.add(path);
                }
            }
        }
        merged.sort(null);
        return merged;
    }

    /**
     * JAR 기본값의 끝 키(섹션이 아닌 값) 중 서버 파일에 없는 것. 정렬된 순서. 서버 파일이 위쪽 섹션을 {@code {ref: <id>}}
     * (locations.yml 지점·구역)로 적었으면 그 아래 좌표 키(예: 농사 {@code zone.world})는 빠진 것으로 보지 않는다.
     */
    static List<String> missingKeys(YamlConfiguration server, YamlConfiguration defaults) {
        var missing = new ArrayList<String>();
        for (var key : defaults.getKeys(true)) {
            if (!defaults.isConfigurationSection(key) && !server.contains(key, true) && !replacedByRef(server, key)) {
                missing.add(key);
            }
        }
        missing.sort(null);
        return missing;
    }

    /** {@link #missingKeys} 결과를 덮는, 서버 파일에 통째로 없는 구간(가장 위쪽 것만). 정렬된 순서. */
    static List<String> missingSections(YamlConfiguration server, List<String> missing) {
        return missing.stream().map(key -> missingSection(server, key)).filter(Objects::nonNull).distinct().sorted().toList();
    }

    /** {@code key}의 위쪽 구간 중 서버 파일에 없는 가장 위쪽 것. 구간은 있고 그 값만 없으면 null. */
    private static String missingSection(YamlConfiguration server, String key) {
        for (int dot = key.indexOf('.'); dot > 0; dot = key.indexOf('.', dot + 1)) {
            var section = key.substring(0, dot);
            if (!server.contains(section, true)) {
                return section;
            }
        }
        return null;
    }

    /** {@code key}의 위쪽 섹션 중 하나가 서버 파일에서 {@code ref}를 가지면 true. */
    private static boolean replacedByRef(YamlConfiguration server, String key) {
        for (int dot = key.lastIndexOf('.'); dot > 0; dot = key.lastIndexOf('.', dot - 1)) {
            if (server.contains(key.substring(0, dot) + ".ref", true)) {
                return true;
            }
        }
        return false;
    }

    static String summary(List<String> keys) {
        if (keys.size() <= SHOWN) {
            return String.join(", ", keys);
        }
        return String.join(", ", keys.subList(0, SHOWN)) + " 외 " + (keys.size() - SHOWN) + "개";
    }
}
