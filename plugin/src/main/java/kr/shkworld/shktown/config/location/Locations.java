package kr.shkworld.shktown.config.location;

import kr.shkworld.shktown.config.ServerYaml;
import kr.shkworld.shktown.core.living.slaughter.PenRooms;
import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.mapsetup.LocationFileEdit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.regex.Pattern;

/**
 * {@code locations.yml} 레지스트리를 읽어 들고 있는다 (locations.md). 기동 때 메인 스레드에서 읽고, 콘텐츠의 기존 리로드
 * 경로(예: {@code /shknav reload})가 {@link #reload()}로 다시 읽는다 (LOC-REQ-009). 파일을 읽지 못하면 이전 레지스트리를 유지한다.
 */
public final class Locations {
    static final String FILE = "locations.yml";
    /** 번호를 붙인 지점도 함께 쓰는 설정 (작업대, 수리 시설, 내비). */
    private static final List<String> NUMBERED_FILES = List.of("workbench.yml", "repair.yml", "navigation.yml");
    /** transit.yml에서는 객실의 하차벨과 노선도만 번호를 붙인 지점도 쓴다 (정류장·승강장은 적은 지점만). */
    private static final Pattern CABIN_LINE = Pattern.compile("(?<![A-Za-z0-9_-])(?:bell|map)\\s*:");
    /** 버스 정류장의 노선도 블록. transit.yml의 bus에 정류장만 적혀 있으면 된다. */
    private static final Pattern STOP_MAP_ID = Pattern.compile("(.+)" + LocationRegistry.STOP_MAP + "(?:_(?:[2-9]|[1-9][0-9]{1,2}))?");
    private static final Pattern NUMBERED_ID = Pattern.compile("(.+)_(?:[2-9]|[1-9][0-9]{1,2})");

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
            loaded = parse(ServerYaml.load(plugin, FILE));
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

    private LocationRegistry parse(ConfigurationSection yaml) {
        return LocationRegistry.parse(map(yaml.getConfigurationSection("worlds")),
                map(yaml.getConfigurationSection("points")), map(yaml.getConfigurationSection("zones")),
                world -> plugin.getServer().getWorld(world) != null);
    }

    /**
     * 파일의 지점·구역 한 항목을 바꾼다 ({@code /shkmap set}). 주석과 다른 항목은 그대로 둔다. 바꾼 글을 다시 읽어 그 항목만
     * 달라졌을 때만 저장한다. 메모리의 레지스트리는 {@link #reload()}가 바꾼다.
     *
     * @param section points 또는 zones
     * @param entry   논리 월드 이름을 받아 만든 한 줄 값. 항목을 지우려면 null
     * @param world   항목이 놓인 실제 월드 이름 (지울 때는 쓰지 않는다)
     */
    public void save(String section, String id, String world, java.util.function.UnaryOperator<String> entry)
            throws IOException {
        var path = plugin.getDataFolder().toPath().resolve(FILE);
        var text = Files.readString(path);
        String changed;
        LocationRegistry before;
        LocationRegistry after;
        try {
            var yaml = new YamlConfiguration();
            yaml.loadFromString(text);
            before = parse(yaml);
            if (entry == null) {
                changed = LocationFileEdit.remove(text, section, id);
            } else {
                // 이미 적힌 논리 월드 이름이 같은 월드를 가리키면 그대로 둔다 (한 월드를 두 섬 이름이 함께 쓸 수 있다)
                var written = yaml.getString(section + "." + id + ".world");
                var logical = written != null && before.realWorld(written).equals(world) ? written : before.logicalWorld(world);
                changed = LocationFileEdit.put(text, section, id, entry.apply(logical));
            }
            var next = new YamlConfiguration();
            next.loadFromString(changed);
            after = parse(next);
        } catch (InvalidConfigurationException | IllegalArgumentException error) {
            throw new IOException(FILE + "을 고칠 수 없습니다: " + error.getMessage(), error);
        }
        boolean written = after.point(id).isPresent() || after.zone(id).isPresent();
        if (written == (entry == null) || !others(before, id).equals(others(after, id))
                || !before.warnings().containsAll(after.warnings())) {
            throw new IOException(FILE + "의 다른 항목이 함께 바뀌거나 새 경고가 생겨 저장하지 않았습니다: " + after.warnings());
        }
        var temp = path.resolveSibling(FILE + ".tmp");
        Files.writeString(temp, changed);
        Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static List<Object> others(LocationRegistry registry, String id) {
        var result = new ArrayList<Object>();
        registry.points().stream().filter(point -> !point.id().equals(id)).forEach(result::add);
        registry.zones().stream().filter(zone -> !zone.id().equals(id)).forEach(result::add);
        return result;
    }

    /**
     * 이 ID를 쓰는 설정 파일 이름 (주석 줄 제외). 새 ID를 아무 설정도 가리키지 않으면 운영자에게 알리려고 쓴다. 도축 방 지점은
     * 설정에 ID를 적지 않고 정해진 이름으로 찾으므로 이름만 보고 안다. 번호를 붙인 지점({@link LocationRegistry#numbered})은
     * 번호를 뗀 ID를 쓰는 {@link #NUMBERED_FILES}도 쓰는 것으로 본다.
     */
    public List<String> usedBy(String id) {
        return usedBy(id, true);
    }

    /** 이 ID를 그대로 적은 설정 파일 이름. 번호를 붙인 지점은 지워도 나머지 지점이 남으므로 번호를 뗀 ID는 보지 않는다. */
    public List<String> namedBy(String id) {
        return usedBy(id, false);
    }

    private List<String> usedBy(String id, boolean withNumbered) {
        var word = word(Pattern.quote(id));
        var numbered = NUMBERED_ID.matcher(id);
        var family = numbered.matches() ? word(Pattern.quote(numbered.group(1)) + "(?:_1)?") : word;
        var stopMap = STOP_MAP_ID.matcher(id);
        var stop = withNumbered && stopMap.matches() ? word(Pattern.quote(stopMap.group(1))) : null;
        var result = new ArrayList<String>();
        try (var files = Files.list(plugin.getDataFolder().toPath())) {
            for (var file : files.filter(each -> each.toString().endsWith(".yml")).sorted().toList()) {
                var name = file.getFileName().toString();
                boolean byName = name.equals("skinning.yml") && PenRooms.isRoomPoint(id);
                boolean cabins = name.equals("transit.yml");
                var uses = withNumbered && (cabins || NUMBERED_FILES.contains(name)) ? family : word;
                if (byName || cabins && stop != null && busLines(Files.readString(file)).anyMatch(line -> stop.matcher(line).find())
                        || !name.equals(FILE) && Files.readString(file).lines()
                        .anyMatch(line -> !line.strip().startsWith("#")
                                && (word.matcher(line).find() || (!cabins || CABIN_LINE.matcher(line).find()) && uses.matcher(line).find()))) {
                    result.add(name);
                }
            }
        } catch (IOException | java.io.UncheckedIOException error) {
            plugin.getLogger().log(Level.WARNING, "위치 ID를 쓰는 설정을 찾지 못했습니다: " + id, error);
        }
        return result;
    }

    /** transit.yml의 {@code bus:} 구간에서 주석이 아닌 줄. */
    static java.util.stream.Stream<String> busLines(String yaml) {
        return yaml.lines().dropWhile(line -> !line.startsWith("bus:")).skip(1)
                .takeWhile(line -> line.isBlank() || line.startsWith(" ") || line.startsWith("#"))
                .filter(line -> !line.strip().startsWith("#"));
    }

    private static Pattern word(String regex) {
        return Pattern.compile("(?<![A-Za-z0-9_-])" + regex + "(?![A-Za-z0-9_-])");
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
