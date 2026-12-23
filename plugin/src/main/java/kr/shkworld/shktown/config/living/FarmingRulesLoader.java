package kr.shkworld.shktown.config.living;

import static kr.shkworld.shktown.core.living.farming.FarmingRules.*;

import kr.shkworld.shktown.config.location.LocationRefs;
import kr.shkworld.shktown.core.living.farming.FarmingRules;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** {@link FarmingRules}를 설정 파일에서 읽고 검증한다. 규칙 판정은 core의 FarmingRules가 맡는다. */
public final class FarmingRulesLoader {
    private FarmingRulesLoader() {}

    /** 위치 레지스트리 없이 읽는다: {@code zone: {ref: ...}}는 풀리지 않는다 (인라인 좌표만). */
    public static FarmingRules load(ConfigurationSection config) {
        return load(config, LocationRefs.none());
    }

    /** @param refs {@code zone: {ref: <구역 id>}}를 푸는 위치 레지스트리. 풀 수 없으면 경고하고 zone 없이 읽는다 (plots가 있으면 예외). */
    public static FarmingRules load(ConfigurationSection config, LocationRefs refs) {
        return load(config, refs, plot -> {
            throw new IllegalArgumentException("농지가 농사 구역(zone) 밖에 있습니다: " + plot.id()
                    + " (/shkmap plots로 구역 밖의 밭을 빼고 다시 등록할 수 있습니다)");
        });
    }

    /** @param outside 농사 구역 밖에 있어 규칙에 넣지 않은 밭을 받는다 ({@code /shkmap plots}가 구역을 옮긴 뒤 정리할 때 쓴다) */
    public static FarmingRules load(ConfigurationSection config, LocationRefs refs, Consumer<Plot> outside) {
        var crops = new LinkedHashMap<String, Crop>();
        var seeds = new HashSet<String>();
        var section = require(config, "crops");
        for (String id : section.getKeys(false)) {
            var c = require(section, id);
            String seed = c.getString("seed", "");
            String item = c.getString("item", "");
            int grade = kr.shkworld.shktown.config.ConfigInts.require(c, "grade");
            long minutes = kr.shkworld.shktown.config.ConfigInts.require(c, "minutes");
            int xp = kr.shkworld.shktown.config.ConfigInts.require(c, "xp");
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
            int price = kr.shkworld.shktown.config.ConfigInts.require(d, "price");
            int grade = kr.shkworld.shktown.config.ConfigInts.require(d, "grade");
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
        String zoneRef = zoneSection == null ? null : zoneSection.getString("ref");
        if (zoneRef != null) {
            zone = refs.zone(zoneRef, "zone", "farming").map(found -> new Zone(found.world(), found.minX(), found.minY(),
                    found.minZ(), found.maxX(), found.maxY(), found.maxZ())).orElse(null);
        } else if (!zoneWorld.isBlank()) {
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
                outside.accept(plot);
                continue;
            }
            for (var other : plots) {
                if (plot.overlaps(other)) {
                    throw new IllegalArgumentException("농지가 겹칩니다: " + id + ", " + other.id());
                }
            }
            plots.add(plot);
        }
        int sync = kr.shkworld.shktown.config.ConfigInts.optional(config, "visual-sync-seconds", 10);
        if (sync < 1) {
            throw new IllegalArgumentException("농사 visual-sync-seconds는 1 이상이어야 합니다.");
        }
        return new FarmingRules(Collections.unmodifiableMap(crops), Map.copyOf(chances),
                Collections.unmodifiableMap(sickles), Map.copyOf(deeds), zone, List.copyOf(plots), potSoil(config), sync);
    }

    /** 없거나 비어 있으면 맵의 흙을 바꾸지 않는다 (FARMING-DEC-015). */
    private static Set<String> potSoil(ConfigurationSection config) {
        var soil = new HashSet<String>();
        for (String name : config.getStringList("pot-soil")) {
            if (name.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") && !name.startsWith("minecraft:")) {
                soil.add(name); // CraftEngine 블록 ID
                continue;
            }
            var material = Material.matchMaterial(name);
            if (material == null) {
                throw new IllegalArgumentException("농사 pot-soil에 쓸 수 없는 블록입니다: " + name);
            }
            soil.add(material.name());
        }
        return Set.copyOf(soil);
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
}
