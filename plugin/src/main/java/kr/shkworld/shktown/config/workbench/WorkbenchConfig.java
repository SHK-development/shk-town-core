package kr.shkworld.shktown.config.workbench;

import kr.shkworld.shktown.config.location.LocationRefs;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.Station;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * workbench.yml: 작업대 종류와 설치 위치, 진행 주기. 레시피는 직업 설정 파일에 있다.
 *
 * @param tickInterval 진행 갱신 주기(틱)
 * @param maxDistance  작업대에서 이 거리(블록)보다 멀어지면 생산을 멈춘다. 위치가 없는 작업대(명령으로 연 경우)는 연 곳 기준
 * @param feeAccount   이용료를 넣을 국고·기관 계정 ID
 * @param layouts      직업(profession)별 Core 작업대 화면 배치. 없는 직업은 {@link WorkbenchLayout#DEFAULT}
 * @param warnings     불러오면서 무시한 화면 설정 (표시 설정 오류는 작업대를 끄지 않고 기본 배치를 쓴다)
 */
public record WorkbenchConfig(int tickInterval, double maxDistance, String feeAccount, Map<String, Placed> stations,
                              Map<String, WorkbenchLayout> layouts, List<String> warnings) {
    public WorkbenchConfig(int tickInterval, double maxDistance, String feeAccount, Map<String, Placed> stations) {
        this(tickInterval, maxDistance, feeAccount, stations, Map.of(), List.of());
    }

    /**
     * 작업대 정의와 설치된 블록 위치들. 블록 키는 "world,x,y,z". 설정에서는 이 문자열이나 {@code {ref: <지점 id>}}로 적는다.
     *
     * @param scene Glyphwork 화면으로 연다 ({@code screen: glyphwork}). 아니면 상자 화면
     */
    public record Placed(Station station, List<String> blocks, boolean scene) {
        public Placed(Station station, List<String> blocks) {
            this(station, blocks, false);
        }

        /** 그 자리에 놓인 작업대의 블록 키. 이 종류의 작업대 블록이 아니면 빈 문자열. */
        public String benchAt(String world, int x, int y, int z) {
            var key = blockKey(world, x, y, z);
            return blocks.contains(key) ? key : "";
        }
    }

    public WorkbenchLayout layout(String profession) {
        return layouts.getOrDefault(profession, WorkbenchLayout.DEFAULT);
    }

    public Optional<Placed> station(String id) {
        return Optional.ofNullable(stations.get(id));
    }

    public Optional<Placed> at(String blockKey) {
        return stations.values().stream().filter(p -> p.blocks().contains(blockKey)).findFirst();
    }

    /**
     * 직업 설정 파일이 정한 "조리대별 레시피"를 작업대에 채운 설정. workbench.yml에 {@code recipes}를 직접 쓴 작업대는 그대로 둔다
     * (그쪽이 우선). 레시피가 하나도 없는 작업대는 직업의 모든 레시피를 내므로 경고한다.
     */
    public WorkbenchConfig withRecipes(String profession, Map<String, java.util.Set<String>> byStation) {
        var result = new LinkedHashMap<String, Placed>();
        var notes = new ArrayList<>(warnings);
        stations.forEach((id, placed) -> {
            var station = placed.station();
            if (!station.profession().equals(profession) || !station.recipes().isEmpty()) {
                result.put(id, placed);
                return;
            }
            var recipes = byStation.get(id);
            if (recipes == null || recipes.isEmpty()) {
                notes.add("stations." + id + ": 이 작업대에서 만드는 " + profession + " 레시피가 없어 모든 레시피를 냅니다.");
                result.put(id, placed);
                return;
            }
            result.put(id, new Placed(new Station(id, station.name(), station.profession(), station.maxUsers(),
                    station.minRank(), station.successBonus(), station.speed(), recipes, station.activeClicks(),
                    station.clickGapTicks()), placed.blocks(), placed.scene()));
        });
        return new WorkbenchConfig(tickInterval, maxDistance, feeAccount, Map.copyOf(result), layouts, List.copyOf(notes));
    }

    public static String blockKey(String world, int x, int y, int z) {
        return world + "," + x + "," + y + "," + z;
    }

    /** 위치 레지스트리 없이 읽는다: blocks의 {@code {ref: ...}}는 풀리지 않는다 (좌표 문자열만). */
    public static WorkbenchConfig load(ConfigurationSection yaml) {
        return load(yaml, LocationRefs.none());
    }

    /**
     * @param refs blocks의 {@code {ref: <지점 id>}}를 푸는 위치 레지스트리 (locations.yml). 풀 수 없는 항목은 경고하고 그 항목만
     *             건너뛴다 (작업대와 나머지 위치는 그대로).
     */
    public static WorkbenchConfig load(ConfigurationSection yaml, LocationRefs refs) {
        int interval = kr.shkworld.shktown.config.ConfigInts.optional(yaml, "tick-interval", 2);
        if (interval < 1 || interval > 20) {
            throw new IllegalArgumentException("tick-interval은 1~20이어야 합니다.");
        }
        var stations = new LinkedHashMap<String, Placed>();
        var section = yaml.getConfigurationSection("stations");
        if (section != null) {
            for (var id : section.getKeys(false)) {
                var s = section.getConfigurationSection(id);
                try {
                    String minGrade = s.getString("min-grade", "any");
                    int rank = "any".equalsIgnoreCase(minGrade) ? Recipe.ANY_RANK : ProfessionalGrade.ofCode(minGrade).number();
                    var station = new Station(id, s.getString("name", id), s.getString("profession", ""),
                            kr.shkworld.shktown.config.ConfigInts.optional(s, "max-users", 0), rank, s.getDouble("success-bonus", 0), s.getDouble("speed", 1),
                            new HashSet<>(s.getStringList("recipes")),
                            kr.shkworld.shktown.config.ConfigInts.optional(s, "clicks", 0),
                            kr.shkworld.shktown.config.ConfigInts.optional(s, "click-gap-ticks", 0));
                    if (station.profession().isBlank()) {
                        throw new IllegalArgumentException("profession이 필요합니다.");
                    }
                    var blocks = new java.util.LinkedHashSet<String>();
                    for (var raw : s.getList("blocks", List.of())) {
                        var ref = LocationRefs.refOf(raw);
                        if (raw == null || (ref == null && raw instanceof java.util.Map<?, ?>)) {
                            // 빈 줄·ref 없는 맵: 예전(getStringList)처럼 그 항목만 건너뛴다. 작업대 전체를 끄지 않는다 (QA L2 참고 d)
                            refs.warn("workbench.yml stations." + id + ".blocks: 좌표 문자열도 {ref: <지점 id>}도 아닌 항목을 건너뜁니다: " + raw);
                        } else if (ref == null) {
                            blocks.add(normalize(String.valueOf(raw)));
                        } else {
                            for (var each : refs.all(ref)) {
                                refs.blockKey(each, "workbench.yml stations." + id + ".blocks").ifPresent(blocks::add);
                            }
                        }
                    }
                    stations.put(id, new Placed(station, List.copyOf(blocks), scene(s.getString("screen", "menu"))));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("stations." + id + ": " + e.getMessage(), e);
                }
            }
        }
        var layouts = new LinkedHashMap<String, WorkbenchLayout>();
        var warnings = new ArrayList<String>();
        var gui = yaml.getConfigurationSection("gui.layouts");
        if (gui != null) {
            for (var profession : gui.getKeys(false)) {
                try {
                    layouts.put(profession, WorkbenchLayout.load(gui.getConfigurationSection(profession)));
                } catch (IllegalArgumentException e) {
                    warnings.add("gui.layouts." + profession + " 설정을 무시하고 기본 배치를 씁니다: " + e.getMessage());
                }
            }
        }
        return new WorkbenchConfig(interval, yaml.getDouble("max-distance", 8), yaml.getString("fee-account", "treasury"),
                Map.copyOf(stations), Map.copyOf(layouts), List.copyOf(warnings));
    }

    private static boolean scene(String screen) {
        return switch (screen) {
            case "menu" -> false;
            case "glyphwork" -> true;
            default -> throw new IllegalArgumentException("screen은 menu나 glyphwork여야 합니다: " + screen);
        };
    }

    private static String normalize(String raw) {
        var parts = raw.split(",");
        if (parts.length != 4) {
            throw new IllegalArgumentException("blocks 항목은 \"world,x,y,z\" 형식이어야 합니다: " + raw);
        }
        return blockKey(parts[0].trim(), Integer.parseInt(parts[1].trim()), Integer.parseInt(parts[2].trim()),
                Integer.parseInt(parts[3].trim()));
    }
}
