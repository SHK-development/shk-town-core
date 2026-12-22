package kr.shkworld.shktown.config.living;

import kr.shkworld.shktown.config.location.LocationRefs;
import kr.shkworld.shktown.core.license.LicenseType;
import org.bukkit.configuration.ConfigurationSection;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 직업별 경제 활동 설정: 기본 도구 구매, 승급, 교환, 일일 납품 (RESOURCE-NODE-DEC-004). 서버 시작 시 한 번 읽고 검증한다.
 * 섹션이 없으면 그 기능은 꺼진다 (모든 생활 콘텐츠에 같은 기능을 강제하지 않음). 형식이 잘못되면 시작 시 예외를 던진다.
 */
public record LivingJobOffers(Optional<Tool> tool, Map<Integer, Promotion> promotions, Map<String, Trade> exchanges,
                 Optional<Delivery> delivery, Optional<Purchase> purchase) {
    public record Tool(String item, int price) {}

    public record Promotion(int xp, int price, Map<String, Integer> materials) {}

    /**
     * NPC 라이센스 구매 (POLICIES-POL-022, 도축 기획 §3.가). requires: 선행 라이센스 → 이 등급(숫자) 이하여야 한다.
     * 영수증 결제·작업 기록을 쓰는 승급과 같은 흐름이다 (ECONOMY-DEC-002 확장, 개발자 T1).
     */
    public record Purchase(int price, Map<LicenseType, Integer> requires, Map<String, Integer> materials) {}

    /** 재료를 받고 돈 또는 상자(또는 둘 다)를 준다. box는 없으면 null. */
    public record Trade(String item, int amount, int money, String box) {
        public Map<String, Integer> materials() {
            return Map.of(item, amount);
        }
    }

    /**
     * quests의 키는 소문자 (명령 인자를 소문자로 바꿔 찾는다). places는 납품할 수 있는 장소이며 비어 있으면 납품을 받지 않는다
     * (POLICIES-POL-093 ③, RESOURCE-NODE-REQ-015~017).
     */
    public record Delivery(ZoneId zone, Map<String, Trade> quests, List<Place> places) {
        /** 블록 좌표가 어느 납품 장소 안에 있는가. */
        public boolean atPlace(String world, int x, int y, int z) {
            return places.stream().anyMatch(place -> place.contains(world, x, y, z));
        }

        /** 안내 문구용 장소 이름 (설정 순서, 같은 이름은 한 번). */
        public String placeNames() {
            return String.join(", ", places.stream().map(Place::name).distinct().toList());
        }
    }

    /** 납품 장소 하나: 이름과 직육면체(양 끝 포함). 좌표는 어느 쪽이 작아도 된다. */
    public record Place(String name, String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public Place {
            int x0 = Math.min(minX, maxX), x1 = Math.max(minX, maxX);
            int y0 = Math.min(minY, maxY), y1 = Math.max(minY, maxY);
            int z0 = Math.min(minZ, maxZ), z1 = Math.max(minZ, maxZ);
            minX = x0; maxX = x1; minY = y0; maxY = y1; minZ = z0; maxZ = z1;
        }

        public boolean contains(String world, int x, int y, int z) {
            return this.world.equals(world) && x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }
    }

    /** 위치 레지스트리 없이 읽는다: 납품 장소의 {@code ref:}는 풀리지 않는다 (인라인 좌표만). */
    public static LivingJobOffers load(ConfigurationSection config) {
        return load(config, LocationRefs.none(), "");
    }

    /**
     * @param refs 납품 장소 {@code ref:}를 푸는 위치 레지스트리
     * @param kind 납품 장소 구역에 기대하는 locations.yml kind (다르면 경고만, 빈 문자열이면 검사 안 함)
     */
    public static LivingJobOffers load(ConfigurationSection config, LocationRefs refs, String kind) {
        return new LivingJobOffers(tool(config), promotions(config), trades(section(config, "exchanges"), false),
                delivery(config, refs, kind), purchase(config));
    }

    /** {@code basic-axe}는 이미 배포된 벌목 설정 파일을 위한 이전 키다 (새 키가 없을 때만 읽음, 파일은 수정하지 않음). */
    private static Optional<Tool> tool(ConfigurationSection config) {
        var section = section(config, "basic-tool");
        if (section == null) {
            section = section(config, "basic-axe");
        }
        if (section == null) {
            return Optional.empty();
        }
        return Optional.of(new Tool(ResourceNodeRulesLoader.required(section, "item"), positive(section, "price")));
    }

    private static Map<Integer, Promotion> promotions(ConfigurationSection config) {
        var result = new LinkedHashMap<Integer, Promotion>();
        var section = section(config, "promotions");
        if (section == null) {
            return Map.of();
        }
        for (String key : section.getKeys(false)) {
            int grade;
            try {
                grade = Integer.parseInt(key);
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException("승급 등급은 숫자여야 합니다: " + path(section, key));
            }
            if (grade < 6 || grade > 9) {
                throw new IllegalArgumentException("승급할 수 있는 등급은 9~6급입니다: " + path(section, key));
            }
            var rule = required(section, key);
            // 재료 없이 돈만 받는 승급(도축)은 materials 키를 생략한다. 키가 있는데 비어 있으면 설정 실수로 보고 거부한다.
            var materials = rule.contains("materials") ? materials(rule) : Map.<String, Integer>of();
            result.put(grade, new Promotion(positive(rule, "xp"), positive(rule, "price"), materials));
        }
        return Map.copyOf(result);
    }

    private static Map<String, Integer> materials(ConfigurationSection rule) {
        var materialSection = required(rule, "materials");
        var materials = new LinkedHashMap<String, Integer>();
        for (String item : materialSection.getKeys(false)) {
            materials.put(item, positive(materialSection, item));
        }
        if (materials.isEmpty()) {
            throw new IllegalArgumentException("재료가 비어 있습니다: " + path(rule, "materials"));
        }
        return Map.copyOf(materials);
    }

    private static Optional<Purchase> purchase(ConfigurationSection config) {
        var section = section(config, "license-purchase");
        if (section == null) {
            return Optional.empty();
        }
        var requires = new java.util.EnumMap<LicenseType, Integer>(LicenseType.class);
        var requireSection = required(section, "requires");
        for (String id : requireSection.getKeys(false)) {
            var type = java.util.Arrays.stream(LicenseType.values()).filter(t -> t.getId().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("알 수 없는 선행 라이센스: " + path(requireSection, id)));
            int grade = positive(requireSection, id);
            if (type.getCategory() != kr.shkworld.shktown.core.license.LicenseCategory.LIFE || grade > 9) {
                throw new IllegalArgumentException("선행 조건은 생활 라이센스 1~9급입니다: " + path(requireSection, id));
            }
            requires.put(type, grade);
        }
        return Optional.of(new Purchase(positive(section, "price"), Map.copyOf(requires),
                section.contains("materials") ? materials(section) : Map.of()));
    }

    private static Optional<Delivery> delivery(ConfigurationSection config, LocationRefs refs, String kind) {
        var section = section(config, "delivery");
        if (section == null) {
            return Optional.empty();
        }
        var zone = ZoneId.of(ResourceNodeRulesLoader.required(section, "timezone"));
        var quests = trades(required(section, "ends"), true);
        if (quests.isEmpty()) {
            throw new IllegalArgumentException("납품 퀘스트가 비어 있습니다: " + path(section, "ends"));
        }
        return Optional.of(new Delivery(zone, quests, places(section, refs, kind)));
    }

    /**
     * {@code places: [{name, world, min: [x,y,z], max: [x,y,z]}, ...]}. 좌표 대신 {@code {name, ref: <구역 id>}}도 쓴다
     * (locations.md). 풀 수 없는 ref는 경고하고 그 장소만 건너뛴다. 없으면 빈 목록 (납품 받지 않음).
     */
    private static List<Place> places(ConfigurationSection section, LocationRefs refs, String kind) {
        var result = new ArrayList<Place>();
        var list = section.getMapList("places");
        for (int i = 0; i < list.size(); i++) {
            var entry = list.get(i);
            var where = path(section, "places") + "[" + i + "]";
            var name = String.valueOf(entry.get("name")).trim();
            if (entry.containsKey("ref")) {
                if (!entry.containsKey("name") || name.isEmpty()) {
                    throw new IllegalArgumentException(where + ": name이 있어야 합니다");
                }
                refs.zone(String.valueOf(entry.get("ref")).trim(), where, kind).ifPresent(zone -> result.add(
                        new Place(name, zone.world(), zone.minX(), zone.minY(), zone.minZ(), zone.maxX(), zone.maxY(),
                                zone.maxZ())));
                continue;
            }
            var world = String.valueOf(entry.get("world")).trim();
            if (!entry.containsKey("name") || name.isEmpty() || !entry.containsKey("world") || world.isEmpty()) {
                throw new IllegalArgumentException(where + ": name과 world가 있어야 합니다");
            }
            var min = point(entry.get("min"), where + ".min");
            var max = point(entry.get("max"), where + ".max");
            result.add(new Place(name, world, min[0], min[1], min[2], max[0], max[1], max[2]));
        }
        return List.copyOf(result);
    }

    private static int[] point(Object value, String where) {
        if (!(value instanceof List<?> list) || list.size() != 3) {
            throw new IllegalArgumentException(where + ": [x, y, z] 세 정수여야 합니다");
        }
        var point = new int[3];
        for (int i = 0; i < 3; i++) {
            if (!(list.get(i) instanceof Number number) || number.doubleValue() != Math.floor(number.doubleValue())) {
                throw new IllegalArgumentException(where + ": [x, y, z] 세 정수여야 합니다");
            }
            point[i] = number.intValue();
        }
        return point;
    }

    private static Map<String, Trade> trades(ConfigurationSection section, boolean lowerCaseKeys) {
        if (section == null) {
            return Map.of();
        }
        var result = new LinkedHashMap<String, Trade>();
        for (String key : section.getKeys(false)) {
            var rule = required(section, key);
            if (rule.contains("enabled") && !rule.isBoolean("enabled")) {
                throw new IllegalArgumentException("enabled는 true/false여야 합니다: " + rule.getCurrentPath());
            }
            if (!rule.getBoolean("enabled", true)) {
                continue; // 기획 개정으로 쉬는 항목: 정의는 남기고 명령·목록에서만 뺀다 (예: 상자 교환, POLICIES-OPEN-023)
            }
            int money = rule.contains("money") ? kr.shkworld.shktown.config.ConfigInts.require(rule, "money") : 0;
            String box = rule.getString("box");
            if (money < 0 || (box != null && box.isBlank()) || (money == 0 && box == null)) {
                throw new IllegalArgumentException("보상은 0 이상의 돈 또는 상자가 필요합니다: " + rule.getCurrentPath());
            }
            String name = lowerCaseKeys ? key.toLowerCase(Locale.ROOT) : key;
            if (result.put(name, new Trade(ResourceNodeRulesLoader.required(rule, "item"), positive(rule, "amount"), money, box)) != null) {
                throw new IllegalArgumentException("대소문자만 다른 중복 키: " + rule.getCurrentPath());
            }
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    /**
     * 서버 파일에 적힌 섹션만 돌려준다. JAR 기본값이 연결된 설정에서 {@code getConfigurationSection}을 바로 쓰면 파일에 없는 섹션도
     * 빈 섹션으로 만들어 주므로, 없는 기능을 끄지 못하고 "필수 설정이 비어 있습니다"로 직업 전체가 꺼진다.
     */
    private static ConfigurationSection section(ConfigurationSection config, String key) {
        return config.contains(key, true) ? config.getConfigurationSection(key) : null;
    }

    private static ConfigurationSection required(ConfigurationSection section, String key) {
        var child = section.getConfigurationSection(key);
        if (child == null) {
            throw new IllegalArgumentException("필수 설정이 비어 있습니다: " + path(section, key));
        }
        return child;
    }

    private static int positive(ConfigurationSection section, String key) {
        int value = kr.shkworld.shktown.config.ConfigInts.require(section, key);
        if (value <= 0) {
            throw new IllegalArgumentException("양수 설정이 필요합니다: " + path(section, key));
        }
        return value;
    }

    private static String path(ConfigurationSection section, String key) {
        return section.getCurrentPath().isEmpty() ? key : section.getCurrentPath() + "." + key;
    }
}
