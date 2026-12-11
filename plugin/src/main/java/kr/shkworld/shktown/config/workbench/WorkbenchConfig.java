package kr.shkworld.shktown.config.workbench;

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
 * @param layouts      직업(profession)별 Core 작업대 화면 배치. 없는 직업은 {@link Layout#DEFAULT}
 */
public record WorkbenchConfig(int tickInterval, double maxDistance, String feeAccount, Map<String, Placed> stations,
                              Map<String, Layout> layouts) {
    public WorkbenchConfig(int tickInterval, double maxDistance, String feeAccount, Map<String, Placed> stations) {
        this(tickInterval, maxDistance, feeAccount, stations, Map.of());
    }

    /** 작업대 정의와 설치된 블록 위치들. 블록 키는 "world,x,y,z". */
    public record Placed(Station station, List<String> blocks) {}

    /**
     * Core 작업대 화면(45칸)의 칸 배치. 생산 로직과 무관한 표시 설정이다.
     *
     * @param inputs     재료 칸 (레시피 설정 순서대로 채운다, 최대 9)
     * @param bar        진행 막대 첫 칸. 이 칸부터 한 줄(9칸)을 쓴다
     * @param titleGlyph 제목 앞에 붙일 배경 글리프 문자열 (CraftEngine {@code <image:..>}·{@code <shift:..>}). 비면 기본 제목
     */
    public record Layout(List<Integer> recipes, List<Integer> inputs, int progress, int output, int bar, int info,
                         int start, int stop, int close, String titleGlyph) {
        public static final int SIZE = 45;
        public static final int MAX_INPUTS = 9;
        public static final Layout DEFAULT = new Layout(List.of(0, 1, 2, 3, 4, 5, 6, 7, 8), List.of(18, 19, 20, 21),
                22, 24, 27, 36, 39, 40, 44, "");

        public Layout {
            recipes = List.copyOf(recipes);
            inputs = List.copyOf(inputs);
            titleGlyph = titleGlyph == null ? "" : titleGlyph;
            if (inputs.isEmpty() || inputs.size() > MAX_INPUTS) {
                throw new IllegalArgumentException("inputs는 1~" + MAX_INPUTS + "칸이어야 합니다.");
            }
            if (bar < 0 || bar > SIZE - 9 || bar % 9 != 0) {
                throw new IllegalArgumentException("bar는 줄의 첫 칸(0, 9, 18, 27, 36)이어야 합니다.");
            }
            var used = new HashSet<Integer>();
            var all = new ArrayList<Integer>(recipes);
            all.addAll(inputs);
            all.addAll(List.of(progress, output, info, start, stop, close));
            for (int i = 0; i < 9; i++) {
                all.add(bar + i);
            }
            for (int slot : all) {
                if (slot < 0 || slot >= SIZE || !used.add(slot)) {
                    throw new IllegalArgumentException("칸 번호는 0~" + (SIZE - 1) + "이고 겹치지 않아야 합니다: " + slot);
                }
            }
        }

        static Layout load(ConfigurationSection s) {
            return new Layout(slots(s, "recipes", DEFAULT.recipes), slots(s, "inputs", DEFAULT.inputs),
                    s.getInt("progress", DEFAULT.progress), s.getInt("output", DEFAULT.output),
                    s.getInt("bar", DEFAULT.bar), s.getInt("info", DEFAULT.info), s.getInt("start", DEFAULT.start),
                    s.getInt("stop", DEFAULT.stop), s.getInt("close", DEFAULT.close), s.getString("title-glyph", ""));
        }

        private static List<Integer> slots(ConfigurationSection s, String key, List<Integer> fallback) {
            return s.contains(key) ? s.getIntegerList(key) : fallback;
        }
    }

    public Layout layout(String profession) {
        return layouts.getOrDefault(profession, Layout.DEFAULT);
    }

    public Optional<Placed> station(String id) {
        return Optional.ofNullable(stations.get(id));
    }

    public Optional<Placed> at(String blockKey) {
        return stations.values().stream().filter(p -> p.blocks().contains(blockKey)).findFirst();
    }

    public static String blockKey(String world, int x, int y, int z) {
        return world + "," + x + "," + y + "," + z;
    }

    public static WorkbenchConfig load(ConfigurationSection yaml) {
        int interval = yaml.getInt("tick-interval", 2);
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
                            s.getInt("max-users", 0), rank, s.getDouble("success-bonus", 0), s.getDouble("speed", 1),
                            new HashSet<>(s.getStringList("recipes")));
                    if (station.profession().isBlank()) {
                        throw new IllegalArgumentException("profession이 필요합니다.");
                    }
                    var blocks = new ArrayList<String>();
                    for (var raw : s.getStringList("blocks")) {
                        blocks.add(normalize(raw));
                    }
                    stations.put(id, new Placed(station, List.copyOf(blocks)));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("stations." + id + ": " + e.getMessage(), e);
                }
            }
        }
        var layouts = new LinkedHashMap<String, Layout>();
        var gui = yaml.getConfigurationSection("gui.layouts");
        if (gui != null) {
            for (var profession : gui.getKeys(false)) {
                try {
                    layouts.put(profession, Layout.load(gui.getConfigurationSection(profession)));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("gui.layouts." + profession + ": " + e.getMessage(), e);
                }
            }
        }
        return new WorkbenchConfig(interval, yaml.getDouble("max-distance", 8), yaml.getString("fee-account", "treasury"),
                Map.copyOf(stations), Map.copyOf(layouts));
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
