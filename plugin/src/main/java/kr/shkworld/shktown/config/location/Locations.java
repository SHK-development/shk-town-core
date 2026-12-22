package kr.shkworld.shktown.config.location;

import kr.shkworld.shktown.config.ServerYaml;
import kr.shkworld.shktown.core.location.LocationRegistry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

/**
 * {@code locations.yml} 레지스트리를 읽어 들고 있는다 (locations.md). 기동 때 메인 스레드에서 읽고, 콘텐츠의 기존 리로드
 * 경로(예: {@code /shknav reload})가 {@link #reload()}로 다시 읽는다 (LOC-REQ-009). 파일을 읽지 못하면 이전 레지스트리를 유지한다.
 */
public final class Locations {
    static final String FILE = "locations.yml";

    private final JavaPlugin plugin;
    private volatile LocationRegistry registry = LocationRegistry.empty();
    /** 마지막으로 기록한 경고. 같은 경고를 다시 읽을 때마다 반복해 남기지 않는다. */
    private List<String> loggedWarnings = List.of();

    public Locations(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public LocationRegistry registry() {
        return registry;
    }

    /** 지금 레지스트리로 {@code ref}를 푸는 도구. 콘텐츠 설정을 읽을 때마다 새로 받는다. */
    public LocationRefs refs() {
        return new LocationRefs(registry, plugin.getLogger()::warning);
    }

    /** @return 새 레지스트리를 쓰면 true. false면 이전 값을 유지했다 (이유는 콘솔). */
    public boolean reload() {
        LocationRegistry loaded;
        try {
            var yaml = ServerYaml.load(plugin, FILE);
            loaded = LocationRegistry.parse(map(yaml.getConfigurationSection("worlds")),
                    map(yaml.getConfigurationSection("points")), map(yaml.getConfigurationSection("zones")),
                    world -> plugin.getServer().getWorld(world) != null);
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, FILE + "을 읽지 못했습니다. 이전 위치 레지스트리를 유지합니다 (ref는 풀리지 않을 수 있음).", e);
            return false;
        }
        if (!loaded.warnings().equals(loggedWarnings)) {
            loaded.warnings().forEach(warning -> plugin.getLogger().warning(FILE + " " + warning));
            loggedWarnings = loaded.warnings();
        }
        registry = loaded;
        plugin.getLogger().info("위치 레지스트리: 지점 " + loaded.points().size() + "개, 구역 " + loaded.zones().size()
                + "개 (경고 " + loaded.warnings().size() + "개)");
        return true;
    }

    /**
     * Citizens NPC와 지점 위치를 비교해 어긋나면 경고한다. 읽기 전용이다 (LOC-REQ-007). Citizens가 없으면 건너뛴다.
     * Citizens가 NPC를 불러온 뒤(기동이 끝난 다음 틱)에 부른다.
     */
    public void checkNpcs() {
        var current = registry;
        if (current.points().stream().noneMatch(point -> point.npcId() != null)) {
            return;
        }
        if (!plugin.getServer().getPluginManager().isPluginEnabled("Citizens")) {
            plugin.getLogger().info("Citizens가 없어 위치 레지스트리의 NPC 위치 점검을 건너뜁니다.");
            return;
        }
        try {
            current.npcWarnings(new CitizensNpcs())
                    .forEach(warning -> plugin.getLogger().warning(FILE + " " + warning));
        } catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.WARNING, "Citizens NPC 위치를 읽지 못해 점검을 건너뜁니다.", e);
        }
    }

    /** YAML 섹션을 중첩 맵으로 (core 레지스트리는 Bukkit을 모른다). 섹션이 없으면 빈 맵. */
    public static Map<String, Object> map(ConfigurationSection section) {
        var result = new LinkedHashMap<String, Object>();
        if (section == null) {
            return result;
        }
        for (var entry : section.getValues(false).entrySet()) {
            result.put(entry.getKey(), entry.getValue() instanceof ConfigurationSection child ? map(child) : entry.getValue());
        }
        return result;
    }
}
