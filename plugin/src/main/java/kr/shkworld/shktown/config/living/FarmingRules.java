package kr.shkworld.shktown.config.living;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * 농사 규칙 (docs/specs/living/farming.md). 서버 시작 시 {@code farming.yml}을 한 번 읽고 검증한다. 잘못되면 예외를
 * 던져 농사만 꺼진다 (다른 생활 직업은 그대로, OPERATIONS-DEC-003 (3)).
 *
 * @param crops   CustomCrops 작물 ID → 작물 (FARMING-REQ-004)
 * @param chances 등급별 2배 수확 만분율 (FARMING-REQ-006)
 * @param sickles 수확을 허용하는 낫 CraftEngine ID → 추가 획득 만분율 (FARMING-DEC-006)
 * @param deeds   농지 슬롯(1, 2) → 구매 서류 (FARMING-REQ-002)
 * @param zone    농사 구역 (보호·심기 범위). 설정이 없으면 null: 어디서도 심을 수 없다
 * @param plots   밭 목록 (5×5)
 * @param syncSeconds 작물 외형 단계를 맞추는 주기 (초)
 */
public record FarmingRules(Map<String, Crop> crops, Map<Integer, Integer> chances, Map<String, Integer> sickles,
                           Map<Integer, Deed> deeds, Zone zone, List<Plot> plots, int syncSeconds) {
    public static final int MIN_GRADE = 5;
    public static final int MAX_GRADE = 9;
    public static final int SCALE = 10_000;
    public static final int PLOT_SIZE = 5;

    /**
     * @param grade   이 등급(숫자) 이하에서 심을 수 있다 (9급 콩 → 9, 5급 감자 → 5). 상위 등급도 하위 작물을 계속 재배한다
     * @param seconds 심은 뒤 다 자랄 때까지 (현실 시간, 오프라인·서버 정지 중에도 흐른다)
     */
    public record Crop(String id, String seed, String item, int grade, long seconds, int xp) {}

    public record Deed(int slot, String item, int price, int grade) {}

    public record Zone(String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public boolean contains(String world, int x, int y, int z) {
            return this.world.equals(world) && x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }
    }

    /** 경작지 층(y)과 작물 층(y+1), x·z 방향 5칸. id는 운영·로그용 (예: A1). */
    public record Plot(String id, String world, int x, int y, int z) {
        public boolean containsColumn(String world, int bx, int bz) {
            return this.world.equals(world) && bx >= x && bx < x + PLOT_SIZE && bz >= z && bz < z + PLOT_SIZE;
        }

        /** 경작지 또는 작물 블록. */
        public boolean contains(String world, int bx, int by, int bz) {
            return containsColumn(world, bx, bz) && (by == y || by == y + 1);
        }

        boolean overlaps(Plot other) {
            return world.equals(other.world) && x < other.x + PLOT_SIZE && other.x < x + PLOT_SIZE
                    && z < other.z + PLOT_SIZE && other.z < z + PLOT_SIZE && Math.abs(y - other.y) <= 1;
        }
    }

    public static FarmingRules load(ConfigurationSection config) {
        var crops = new LinkedHashMap<String, Crop>();
        var seeds = new HashSet<String>();
        var section = require(config, "crops");
        for (String id : section.getKeys(false)) {
            var c = require(section, id);
            String seed = c.getString("seed", "");
            String item = c.getString("item", "");
            int grade = c.getInt("grade");
            long minutes = c.getLong("minutes");
            int xp = c.getInt("xp");
            if (seed.isBlank() || item.isBlank() || grade < MIN_GRADE || grade > MAX_GRADE || minutes < 1 || xp < 1) {
                throw new IllegalArgumentException("농사 작물 설정이 잘못되었습니다 (seed·item 필요, grade 5~9, minutes·xp 1 이상): "
                        + id);
            }
            if (!seeds.add(seed)) {
                throw new IllegalArgumentException("여러 작물에 같은 씨앗: " + seed);
            }
            crops.put(id, new Crop(id, seed, item, grade, minutes * 60, xp));
        }
        if (crops.isEmpty()) {
            throw new IllegalArgumentException("농사 설정 crops가 비어 있습니다.");
        }
        var chances = new HashMap<Integer, Integer>();
        var chanceSection = require(config, "double-chance");
        for (int grade = MIN_GRADE; grade <= MAX_GRADE; grade++) {
            if (!chanceSection.contains(String.valueOf(grade))) {
                throw new IllegalArgumentException("농사 double-chance에 " + grade + "급이 없습니다.");
            }
            chances.put(grade, basisPoints("double-chance." + grade, chanceSection.getDouble(String.valueOf(grade))));
        }
        var sickles = new LinkedHashMap<String, Integer>();
        var toolSection = require(config, "tools");
        for (String id : toolSection.getKeys(false)) {
            sickles.put(id, basisPoints("tools." + id, toolSection.getDouble(id + ".extra-percent")));
        }
        if (sickles.isEmpty()) {
            throw new IllegalArgumentException("농사 설정 tools(낫)가 비어 있습니다.");
        }
        var deeds = new HashMap<Integer, Deed>();
        var deedSection = require(config, "deeds");
        for (int slot = 1; slot <= 2; slot++) {
            var d = require(deedSection, String.valueOf(slot));
            String item = d.getString("item", "");
            int price = d.getInt("price");
            int grade = d.getInt("grade");
            if (item.isBlank() || price < 0 || grade < MIN_GRADE || grade > MAX_GRADE) {
                throw new IllegalArgumentException("농지 구매 서류 " + slot + " 설정이 잘못되었습니다 (item, price 0 이상, grade 5~9).");
            }
            deeds.put(slot, new Deed(slot, item, price, grade));
        }
        if (deeds.get(1).item().equals(deeds.get(2).item())) {
            throw new IllegalArgumentException("첫째·둘째 농지 구매 서류는 다른 아이템이어야 합니다.");
        }
        Zone zone = null;
        var zoneSection = config.getConfigurationSection("zone");
        String zoneWorld = zoneSection == null ? "" : zoneSection.getString("world", "");
        if (!zoneWorld.isBlank()) {
            var min = zoneSection.getIntegerList("min");
            var max = zoneSection.getIntegerList("max");
            if (min.size() != 3 || max.size() != 3) {
                throw new IllegalArgumentException("농사 zone.min·max는 [x, y, z]여야 합니다.");
            }
            zone = new Zone(zoneWorld, Math.min(min.get(0), max.get(0)), Math.min(min.get(1), max.get(1)),
                    Math.min(min.get(2), max.get(2)), Math.max(min.get(0), max.get(0)), Math.max(min.get(1), max.get(1)),
                    Math.max(min.get(2), max.get(2)));
        }
        var plots = new ArrayList<Plot>();
        var ids = new HashSet<String>();
        for (var raw : config.getMapList("plots")) {
            String id = String.valueOf(raw.get("id"));
            if (zone == null) {
                throw new IllegalArgumentException("농사 zone 없이 plots를 둘 수 없습니다.");
            }
            int x = integer(raw.get("x"), id);
            int y = integer(raw.get("y"), id);
            int z = integer(raw.get("z"), id);
            var plot = new Plot(id, zone.world(), x, y, z);
            if (id.isBlank() || "null".equals(id) || !ids.add(id)) {
                throw new IllegalArgumentException("농지 id가 비어 있거나 중복됩니다: " + id);
            }
            if (!zone.contains(zone.world(), x, y, z)
                    || !zone.contains(zone.world(), x + PLOT_SIZE - 1, y + 1, z + PLOT_SIZE - 1)) {
                throw new IllegalArgumentException("농지가 농사 구역(zone) 밖에 있습니다: " + id);
            }
            for (var other : plots) {
                if (plot.overlaps(other)) {
                    throw new IllegalArgumentException("농지가 겹칩니다: " + id + ", " + other.id());
                }
            }
            plots.add(plot);
        }
        int sync = config.getInt("visual-sync-seconds", 10);
        if (sync < 1) {
            throw new IllegalArgumentException("농사 visual-sync-seconds는 1 이상이어야 합니다.");
        }
        return new FarmingRules(Collections.unmodifiableMap(crops), Map.copyOf(chances),
                Collections.unmodifiableMap(sickles), Map.copyOf(deeds), zone, List.copyOf(plots), sync);
    }

    private static ConfigurationSection require(ConfigurationSection config, String path) {
        var section = config.getConfigurationSection(path);
        if (section == null) {
            throw new IllegalArgumentException("농사 설정에 " + path + "가 없습니다.");
        }
        return section;
    }

    private static int integer(Object value, String id) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        throw new IllegalArgumentException("농지 좌표(x, y, z)가 숫자가 아닙니다: " + id);
    }

    /** 확률(%, 소수 둘째 자리까지)을 만분율로. 만분율로 나타낼 수 없는 값은 반올림하지 않고 거부한다. */
    static int basisPoints(String path, double percent) {
        double scaled = percent * 100;
        long rounded = Math.round(scaled);
        if (!(percent >= 0 && percent <= 100) || Math.abs(scaled - rounded) > 1e-6) {
            throw new IllegalArgumentException("농사 확률은 0~100%, 소수 둘째 자리까지입니다: " + path + " = " + percent);
        }
        return (int) rounded;
    }

    static int clamp(int grade) {
        return Math.min(MAX_GRADE, Math.max(MIN_GRADE, grade));
    }

    public Optional<Crop> crop(String id) {
        return Optional.ofNullable(crops.get(id));
    }

    /** 해금 등급 이상이면 심을 수 있다. 상위 등급(숫자가 작음)도 하위 작물을 계속 재배한다 (기획 §3.가.c). */
    public static boolean canPlant(int grade, Crop crop) {
        return grade <= crop.grade();
    }

    public boolean isSickle(String item) {
        return sickles.containsKey(item);
    }

    /** 위치가 속한 밭 (경작지 층 또는 작물 층). */
    public Optional<Plot> plotAt(String world, int x, int y, int z) {
        return plots.stream().filter(plot -> plot.contains(world, x, y, z)).findFirst();
    }

    /** 높이와 무관하게 x·z 열로 찾는다 (서류 사용 위치). */
    public Optional<Plot> plotAtColumn(String world, int x, int z) {
        return plots.stream().filter(plot -> plot.containsColumn(world, x, z)).findFirst();
    }

    public Optional<Plot> plot(String id) {
        return plots.stream().filter(plot -> plot.id().equals(id)).findFirst();
    }

    public boolean inZone(String world, int x, int y, int z) {
        return zone != null && zone.contains(world, x, y, z);
    }

    /**
     * 수확 수량 (FARMING-DEC-007, 개발자 2026-12-09): 기본 1개 → 낫 추가 획득이면 +1 → 등급 2배 수확이면 ×2.
     * 둘 다 일어나면 4개. 경험치는 수량과 무관하게 1회분이다.
     */
    public static int amount(boolean sickleExtra, boolean doubled) {
        return (1 + (sickleExtra ? 1 : 0)) * (doubled ? 2 : 1);
    }

    public int amount(int grade, String sickle, RandomGenerator random) {
        boolean extra = random.nextInt(SCALE) < sickles.getOrDefault(sickle, 0);
        boolean doubled = random.nextInt(SCALE) < chances.get(clamp(grade));
        return amount(extra, doubled);
    }

    public static boolean ripe(long plantedAtMillis, long nowMillis, Crop crop) {
        return nowMillis - plantedAtMillis >= crop.seconds() * 1000;
    }

    /** 남은 시간(초, 올림). 다 자랐으면 0. */
    public static long remainingSeconds(long plantedAtMillis, long nowMillis, Crop crop) {
        long left = crop.seconds() * 1000 - (nowMillis - plantedAtMillis);
        return left <= 0 ? 0 : (left + 999) / 1000;
    }

    /**
     * 외형 단계 (CustomCrops 점수): 경과 비율 × maxPoints를 내림, 다 자라면 maxPoints. 마지막 단계는 다 자란 뒤에만
     * 보인다 (경과가 성장 시간보다 짧으면 maxPoints − 1 이하).
     */
    public static int visualPoint(long plantedAtMillis, long nowMillis, Crop crop, int maxPoints) {
        if (ripe(plantedAtMillis, nowMillis, crop)) {
            return maxPoints;
        }
        long elapsed = Math.max(0, nowMillis - plantedAtMillis);
        return (int) Math.min(maxPoints - 1L, elapsed * maxPoints / (crop.seconds() * 1000));
    }
}
