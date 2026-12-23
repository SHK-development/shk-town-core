package kr.shkworld.shktown.core.transit;

import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.location.Point;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * {@code transit.yml}을 읽은 결과 (TRANSIT-REQ-004·007·012·022). 잘못된 항목은 경고를 남기고 그 항목만 건너뛴다
 * (NAV-REQ-002와 같은 규칙). 요금이 올바르지 않으면 그 수단은 이용할 수 없게 하고(다른 요금으로 조용히 받지 않는다),
 * 좌표는 {@code ref: <locations.yml 지점 id>}로만 받는다 (좌표를 새로 입력하지 않는다).
 *
 * <p>locations.yml의 지점에는 kind가 없으므로 정류장 종류(bus_stop·taxi_stand·train_station)는 transit.yml의 어느
 * 섹션에 적었는가로 정한다.
 */
public record TransitConfig(Optional<Long> busFare, TrainLine train, TaxiRules taxi, Optional<TaxiMap> taxiMap,
                            double boardRadius, Menus menus, TransitObjects objects, int searchRange, Set<BlockedState> blocked,
                            int combatSeconds, BusTrip.Hub hub, TransitNetwork network, List<String> warnings) {
    /** 도착 좌표에서 위아래로 안전한 자리를 찾는 범위(블록) 기본값. */
    public static final int DEFAULT_SEARCH_RANGE = 3;
    static final int MAX_SEARCH_RANGE = 16;

    /** 정류장·역·승강장 근처로 보는 반경(블록) 기본값 [임시]. */
    public static final double DEFAULT_BOARD_RADIUS = 6;
    static final double MAX_BOARD_RADIUS = 64;
    static final int MAX_BUS_SECONDS = 600;
    static final int MAX_COOLDOWN_SECONDS = 86_400;
    static final double DEFAULT_CABIN_RADIUS = 24;
    static final double MAX_CABIN_RADIUS = 256;
    static final int DEFAULT_COMBAT_SECONDS = 10;
    static final int MAX_COMBAT_SECONDS = 600;
    static final BusTrip.Hub DEFAULT_HUB = new BusTrip.Hub("bus_cityhall", 2, 3);
    static final int MAX_HUB_VISITS = 100;

    /**
     * 이용 화면(UI Glyphwork) 이름. 비운 화면은 쓰지 않고 글로 안내한다.
     *
     * @param choose  기차역과 바로 이동하는 버스 정류장의 목적지 선택
     * @param busStop 순환버스 정류장의 도착 안내
     * @param bus     버스 안의 노선도
     * @param taxi    약도를 쓸 수 없을 때의 택시 목적지 선택
     */
    public record Menus(String choose, String busStop, String bus, String taxi) {
        static final Menus DEFAULT = new Menus("shk-transit", "shk-bus-stop", "shk-bus", "shk-taxi");
    }

    /** 요금 키가 아예 없을 때와 올바르지 않을 때 모두 이 수단을 이용할 수 없게 한다. */
    public static TransitConfig empty() {
        return new TransitConfig(Optional.empty(), TrainLine.DEFAULT, TaxiRules.DEFAULT, Optional.empty(),
                DEFAULT_BOARD_RADIUS, Menus.DEFAULT, TransitObjects.DEFAULT, DEFAULT_SEARCH_RANGE, EnumSet.noneOf(BlockedState.class),
                DEFAULT_COMBAT_SECONDS, DEFAULT_HUB, TransitNetwork.empty(), List.of());
    }

    public TransitConfig {
        blocked = Set.copyOf(blocked);
        warnings = List.copyOf(warnings);
    }

    public Optional<Long> fare(TransitMode mode) {
        return switch (mode) {
            case BUS -> busFare;
            // 기차는 표로 타고, 택시는 정액이 없고 구간마다 거리로 계산한다 (TaxiFare)
            case TRAIN, TAXI, BUILDING -> Optional.empty();
        };
    }

    /** 두 정류장 사이를 바로 이동하는 버스 요금: 둘을 잇는 노선 중 가장 싼 요금 (노선 요금이 없으면 bus.fare). */
    public Optional<Long> busFare(String fromId, String toId) {
        return busFare.map(common -> network.directRoutes(fromId, toId).stream()
                .mapToLong(route -> route.fare().orElse(common)).min().orElse(common));
    }

    public static TransitConfig parse(Map<?, ?> root, LocationRegistry registry) {
        var warnings = new ArrayList<String>();
        var bus = section(root, "bus", warnings);
        var train = section(root, "train", warnings);
        var taxi = section(root, "taxi", warnings);
        var stations = new ArrayList<Station>();
        var routes = parseRoutes(bus, registry, stations, warnings);
        parseStations(train, "stations", TransitMode.TRAIN, registry, stations, warnings);
        parseStations(taxi, "stands", TransitMode.TAXI, registry, stations, warnings);
        parseStations(taxi, "buildings", TransitMode.BUILDING, registry, stations, warnings);
        return new TransitConfig(fare(bus, "bus.fare", warnings), TrainLineParser.parse(train, registry, warnings),
                TaxiRulesParser.parse(taxi, registry, warnings), TaxiMapParser.parse(section(taxi, "map", warnings), warnings),
                boardRadius(root, warnings),
                new Menus(menu(root, "", "menu", Menus.DEFAULT.choose(), warnings),
                        menu(bus, "bus.", "stop-menu", Menus.DEFAULT.busStop(), warnings),
                        menu(bus, "bus.", "menu", Menus.DEFAULT.bus(), warnings),
                        menu(taxi, "taxi.", "menu", Menus.DEFAULT.taxi(), warnings)),
                objects(section(root, "objects", warnings), warnings),
                searchRange(section(root, "move", warnings), warnings), blocked(root, warnings),
                whole(root, "combat-seconds", "", DEFAULT_COMBAT_SECONDS, 0, MAX_COMBAT_SECONDS, warnings),
                hub(section(bus, "hub", warnings), warnings), new TransitNetwork(stations, routes, stopMaps(stations, registry)), warnings);
    }

    // --- 요금 ---

    private static Optional<Long> fare(Map<?, ?> section, String where, List<String> warnings) {
        var value = section.get("fare");
        if (value == null) {
            warnings.add(where + ": 요금이 없어 이 수단을 이용할 수 없습니다");
            return Optional.empty();
        }
        var parsed = wholeNumber(value);
        if (parsed == null || parsed < 1) {
            warnings.add(where + ": 요금은 1 이상의 정수여야 합니다 (" + value + "), 이 수단을 이용할 수 없습니다");
            return Optional.empty();
        }
        return Optional.of(parsed);
    }

    /** 메뉴 이름은 콘솔 명령 {@code shkui open <이름> <플레이어>}에 들어가므로 영문·숫자·_·-만 받는다. 빈 값은 메뉴를 쓰지 않는다. */
    static String menu(Map<?, ?> section, String prefix, String key, String fallback, List<String> warnings) {
        if (!section.containsKey(key)) {
            return fallback;
        }
        var name = text(section.get(key));
        if (!name.isEmpty() && !name.matches("[A-Za-z0-9_-]{1,48}")) {
            warnings.add(prefix + key + ": 영문·숫자·_·- 1~48자여야 합니다 (" + name + "), 임시 기본값 " + fallback + " 사용");
            return fallback;
        }
        return name;
    }

    // --- 버스·택시 모양 ---

    private static TransitObjects objects(Map<?, ?> objects, List<String> warnings) {
        var d = TransitObjects.DEFAULT;
        return new TransitObjects(size(objects, "view-distance", "objects", d.viewDistance(), 1, 256, warnings), flag(objects, "show-buses", "objects", d.showBuses(), warnings),
                size(objects, "side-gap", "objects", d.sideGap(), 0, 32, warnings),
                look(section(objects, "bus", warnings), "objects.bus", d.bus(), warnings),
                look(section(objects, "taxi-stand", warnings), "objects.taxi-stand", d.taxiStand(), warnings));
    }

    private static TransitObjects.Look look(Map<?, ?> look, String where, TransitObjects.Look d, List<String> warnings) {
        var scale = new float[]{d.scaleX(), d.scaleY(), d.scaleZ()};
        var rawScale = look.get("scale");
        if (rawScale != null) {
            var parts = rawScale instanceof List<?> list ? list.stream().map(TransitConfig::decimal).toList() : List.<Double>of();
            if (parts.size() == 3 && parts.stream().allMatch(part -> part != null && part > 0 && part <= 64)) {
                for (int i = 0; i < 3; i++) {
                    scale[i] = parts.get(i).floatValue();
                }
            } else {
                warnings.add(where + ".scale: 0 초과 64 이하의 숫자 세 개여야 합니다 (" + rawScale + "), 기본 크기 사용");
            }
        }
        var item = text(look.get("item"));
        return new TransitObjects.Look(item.isEmpty() ? d.item() : item, scale[0], scale[1], scale[2],
                size(look, "forward", where, d.forward(), -16, 16, warnings), size(look, "up", where, d.up(), -16, 16, warnings),
                (float) size(look, "turn", where, d.turn(), -360, 360, warnings),
                (float) size(look, "click-width", where, d.clickWidth(), 0.5, 16, warnings),
                (float) size(look, "click-height", where, d.clickHeight(), 0.5, 16, warnings));
    }

    private static boolean flag(Map<?, ?> section, String key, String where, boolean fallback, List<String> warnings) {
        var value = section.get(key);
        if (value == null || value instanceof Boolean) {
            return value == null ? fallback : (Boolean) value;
        }
        warnings.add(where + "." + key + ": true 또는 false여야 합니다 (" + value + "), " + fallback + " 사용");
        return fallback;
    }

    static double size(Map<?, ?> section, String key, String where, double fallback, double min, double max,
                               List<String> warnings) {
        var value = section.get(key);
        if (value == null) {
            return fallback;
        }
        var parsed = decimal(value);
        if (parsed == null || parsed < min || parsed > max) {
            warnings.add(where + "." + key + ": " + min + "~" + max + "의 숫자여야 합니다 (" + value + "), " + fallback + " 사용");
            return fallback;
        }
        return parsed;
    }

    private static double boardRadius(Map<?, ?> root, List<String> warnings) {
        var value = root.get("board-radius");
        if (value == null) {
            return DEFAULT_BOARD_RADIUS;
        }
        var parsed = decimal(value);
        if (parsed == null || parsed <= 0 || parsed > MAX_BOARD_RADIUS) {
            warnings.add("board-radius: 0 초과 " + MAX_BOARD_RADIUS + " 이하의 숫자여야 합니다 (" + value + "), 임시 기본값 "
                    + DEFAULT_BOARD_RADIUS + " 사용");
            return DEFAULT_BOARD_RADIUS;
        }
        return parsed;
    }

    private static int searchRange(Map<?, ?> move, List<String> warnings) {
        var value = move.get("search-range");
        if (value == null) {
            return DEFAULT_SEARCH_RANGE;
        }
        var parsed = wholeNumber(value);
        if (parsed == null || parsed < 0 || parsed > MAX_SEARCH_RANGE) {
            warnings.add("move.search-range: 0~" + MAX_SEARCH_RANGE + "의 정수여야 합니다 (" + value + "), 기본값 "
                    + DEFAULT_SEARCH_RANGE + " 사용");
            return DEFAULT_SEARCH_RANGE;
        }
        return parsed.intValue();
    }

    private static BusTrip.Hub hub(Map<?, ?> hub, List<String> warnings) {
        var d = DEFAULT_HUB;
        var stop = hub.containsKey("stop") ? TransitNetwork.key(text(hub.get("stop"))) : d.stopId();
        if (stop.isEmpty()) {
            return BusTrip.Hub.NONE;
        }
        int warn = whole(hub, "warn-visits", "bus.hub.", d.warnVisits(), 1, MAX_HUB_VISITS, warnings);
        int force = whole(hub, "force-visits", "bus.hub.", d.forceVisits(), 1, MAX_HUB_VISITS, warnings);
        return new BusTrip.Hub(stop, warn, force);
    }

    /** 범위 안의 정수. 없으면 기본값, 올바르지 않으면 경고하고 기본값. */
    static int whole(Map<?, ?> section, String key, String prefix, int fallback, int min, int max, List<String> warnings) {
        var value = section.get(key);
        if (value == null) {
            return fallback;
        }
        var parsed = wholeNumber(value);
        if (parsed == null || parsed < min || parsed > max) {
            warnings.add(prefix + key + ": " + min + "~" + max + "의 정수여야 합니다 (" + value + "), 기본값 " + fallback + " 사용");
            return fallback;
        }
        return parsed.intValue();
    }

    // --- 이용 불가 상태 ---

    private static Set<BlockedState> blocked(Map<?, ?> root, List<String> warnings) {
        var value = root.get("blocked-states");
        if (value == null) {
            return EnumSet.allOf(BlockedState.class); // 키가 없으면 임시 기본 목록 (REQ-006)
        }
        if (!(value instanceof List<?> list)) {
            warnings.add("blocked-states: 목록이어야 합니다, 임시 기본 목록 사용");
            return EnumSet.allOf(BlockedState.class);
        }
        var result = EnumSet.noneOf(BlockedState.class);
        for (var item : list) {
            var state = BlockedState.of(String.valueOf(item));
            if (state.isPresent()) {
                result.add(state.get());
            } else {
                warnings.add("blocked-states: 모르는 상태 " + item + " (건너뜀)");
            }
        }
        return result;
    }

    // --- 정류장·노선 ---

    private static List<BusRoute> parseRoutes(Map<?, ?> bus, LocationRegistry registry, List<Station> stations,
                                              List<String> warnings) {
        var routes = new ArrayList<BusRoute>();
        var routeIds = new LinkedHashSet<String>();
        var entries = list(bus, "routes", "bus.routes", warnings);
        int moveSeconds = seconds(bus, "move-seconds", "bus", BusRoute.DEFAULT_MOVE_SECONDS, warnings);
        int stopSeconds = seconds(bus, "stop-seconds", "bus", BusRoute.DEFAULT_STOP_SECONDS, warnings);
        double cabinRadius = cabinRadius(bus, warnings);
        int index = 0;
        for (var entry : entries) {
            index++;
            var where = "bus.routes[" + index + "]";
            if (!(entry instanceof Map<?, ?> map)) {
                warnings.add(where + ": 항목 형식이 맞지 않습니다 (id, name, stops 필요)");
                continue;
            }
            var id = text(map.get("id"));
            if (!LocationRegistry.validId(id)) {
                warnings.add(where + ": id는 영문 소문자·숫자·_·- 1~48자여야 합니다 (" + id + ")");
                continue;
            }
            if (!routeIds.add(TransitNetwork.key(id))) {
                warnings.add(where + ": 중복 노선 id " + id);
                continue;
            }
            if (Boolean.FALSE.equals(map.get("enabled"))) {
                continue; // 꺼 둔 노선 (REQ-053)
            }
            var name = text(map.get("name"));
            var stops = new ArrayList<String>();
            var missing = new ArrayList<String>();
            if (!(map.get("stops") instanceof List<?> stopEntries)) {
                warnings.add(where + " " + id + ": stops 목록이 필요합니다");
                continue;
            }
            int stopIndex = 0;
            var declaredIsland = text(map.get("island"));
            String island = declaredIsland;
            for (var stopEntry : stopEntries) {
                stopIndex++;
                var station = station(stopEntry, TransitMode.BUS, where + " " + id + " stops[" + stopIndex + "]", declaredIsland,
                        registry, missing, warnings);
                if (station.isEmpty()) {
                    continue;
                }
                if (stops.contains(station.get().id())) {
                    warnings.add(where + " " + id + " stops[" + stopIndex + "]: 같은 노선에 중복 정류장 " + station.get().id());
                    continue;
                }
                var known = stations.stream().filter(s -> s.mode() == TransitMode.BUS && s.id().equals(station.get().id()))
                        .findFirst();
                if (island.isEmpty()) {
                    island = station.get().island(); // 섬을 적지 않은 노선은 첫 정류장을 따른다
                }
                var stopIsland = known.orElse(station.get()).island();
                if (!stopIsland.equals(island)) {
                    warnings.add(where + " " + id + " stops[" + stopIndex + "]: 버스는 다른 섬으로 가지 않습니다. " + station.get().id()
                            + "(" + stopIsland + ")은(는) 노선의 섬(" + island + ")이 아니라서 이 노선에서 뺍니다");
                    continue;
                }
                stops.add(station.get().id());
                if (known.isEmpty()) {
                    stations.add(station.get());
                }
            }
            if (stops.size() < 2) {
                warnings.add(where + " " + id + ": 정류장이 2개 이상이어야 합니다 (노선 건너뜀)" + unregistered(missing));
                continue;
            }
            if (!missing.isEmpty()) {
                warnings.add(where + " " + id + ": 좌표가 있는 정류장 " + stops.size() + "곳만 운행합니다" + unregistered(missing));
            }
            var mode = mode(map, where + " " + id, warnings);
            routes.add(new BusRoute(TransitNetwork.key(id), text(map.get("number")), name.isEmpty() ? id : name, island, mode, stops,
                    routeFare(map, where + " " + id, warnings),
                    seconds(map, "move-seconds", where + " " + id, moveSeconds, warnings),
                    seconds(map, "stop-seconds", where + " " + id, stopSeconds, warnings),
                    mode == BusRoute.Mode.TELEPORT ? Optional.empty()
                            : cabin(map.get("cabin"), where + " " + id, cabinRadius, island, registry, warnings),
                    Optional.of(text(map.get("item"))).filter(item -> !item.isEmpty())));
        }
        return routes;
    }

    private static BusRoute.Mode mode(Map<?, ?> route, String where, List<String> warnings) {
        var value = text(route.get("mode"));
        for (var mode : BusRoute.Mode.values()) {
            if (mode.name().equalsIgnoreCase(value)) {
                return mode;
            }
        }
        if (!value.isEmpty()) {
            warnings.add(where + ": mode는 loop, shuttle, teleport 중 하나여야 합니다 (" + value + "), loop 사용");
        }
        return BusRoute.Mode.LOOP;
    }

    /** 좌표를 아직 등록하지 않은 지점은 건축 중에 여럿일 수 있어 한 줄로 묶어 알린다. */
    static String unregistered(List<String> missing) {
        return missing.isEmpty() ? "" : ". 좌표가 없는 지점 " + missing.size() + "곳: " + String.join(", ", missing)
                + " (그 자리에 서서 /shkmap set <지점 id>)";
    }

    private static Optional<Long> routeFare(Map<?, ?> route, String where, List<String> warnings) {
        var value = route.get("fare");
        if (value == null) {
            return Optional.empty();
        }
        var parsed = wholeNumber(value);
        if (parsed == null || parsed < 1) {
            warnings.add(where + ": fare는 1 이상의 정수여야 합니다 (" + value + "), bus.fare를 씁니다");
            return Optional.empty();
        }
        return Optional.of(parsed);
    }

    private static int seconds(Map<?, ?> section, String key, String where, int fallback, List<String> warnings) {
        var value = section.get(key);
        if (value == null) {
            return fallback;
        }
        var parsed = wholeNumber(value);
        if (parsed == null || parsed < 1 || parsed > MAX_BUS_SECONDS) {
            warnings.add(where + " " + key + ": 1~" + MAX_BUS_SECONDS + "의 정수여야 합니다 (" + value + "), " + fallback + " 사용");
            return fallback;
        }
        return parsed.intValue();
    }

    private static double cabinRadius(Map<?, ?> bus, List<String> warnings) {
        var value = bus.get("cabin-radius");
        if (value == null) {
            return DEFAULT_CABIN_RADIUS;
        }
        var parsed = decimal(value);
        if (parsed == null || parsed <= 0 || parsed > MAX_CABIN_RADIUS) {
            warnings.add("bus.cabin-radius: 0 초과 " + MAX_CABIN_RADIUS + " 이하의 숫자여야 합니다 (" + value + "), "
                    + DEFAULT_CABIN_RADIUS + " 사용");
            return DEFAULT_CABIN_RADIUS;
        }
        return parsed;
    }

    /**
     * 객실: 지점 ID 하나이거나 {@code {spot, bell, map}}이다. bell과 map은 지점 ID 하나 또는 목록이고 우클릭할 블록을 가리킨다.
     * 번호를 붙여 저장한 지점({@link LocationRegistry#numbered}, 예: bus_bell_north_2)도 같은 객실의 것으로 쓴다.
     * spot이 등록되지 않았으면 비어 있다.
     */
    private static Optional<BusRoute.Cabin> cabin(Object value, String where, double radius, String island,
                                                  LocationRegistry registry, List<String> warnings) {
        var parts = value instanceof Map<?, ?> map ? map : Map.of("spot", text(value));
        var missing = new ArrayList<String>();
        var spot = cabinPoints(parts.get("spot"), "버스 객실", island, registry, missing);
        var bells = cabinPoints(withNumbered(parts.get("bell"), registry), "하차벨", island, registry, missing);
        var maps = cabinPoints(withNumbered(parts.get("map"), registry), "노선도", island, registry, missing);
        if (spot.isEmpty()) {
            warnings.add(where + ": 객실이 없어 버스는 돌지만 탈 수 없습니다" + unregistered(missing));
            return Optional.empty();
        }
        if (bells.isEmpty()) {
            warnings.add(where + ": 객실에 하차벨이 없어 웅크리기로 벨을 누릅니다" + unregistered(missing));
        } else if (!missing.isEmpty()) {
            warnings.add(where + ": 객실에 등록하지 않은 지점이 있습니다" + unregistered(missing));
        }
        return Optional.of(new BusRoute.Cabin(spot.getFirst(), radius, bells, maps));
    }

    /** 적은 지점마다 번호를 붙인 지점을 더한다. 번호를 붙인 지점만 등록했으면 적은 지점이 없어도 된다. */
    private static List<String> withNumbered(Object value, LocationRegistry registry) {
        var refs = new LinkedHashSet<String>();
        for (var item : value instanceof List<?> list ? list : List.of(text(value))) {
            var ref = text(item);
            var numbered = registry.numbered(ref);
            if (numbered.isEmpty() || registry.point(ref).isPresent()) {
                refs.add(ref);
            }
            refs.addAll(numbered);
        }
        return List.copyOf(refs);
    }

    /** 버스 정류장마다 등록한 노선도 블록: {@code <정류장 ID>_map}, {@code <정류장 ID>_map_2} … 설정에 따로 적지 않는다. */
    private static Map<String, List<Station>> stopMaps(List<Station> stations, LocationRegistry registry) {
        var result = new LinkedHashMap<String, List<Station>>();
        for (var stop : stations) {
            if (stop.mode() == TransitMode.BUS) {
                var maps = cabinPoints(withNumbered(stop.id() + LocationRegistry.STOP_MAP, registry), "노선도", stop.island(), registry, new ArrayList<>());
                if (!maps.isEmpty()) {
                    result.put(stop.id(), maps);
                }
            }
        }
        return result;
    }

    private static List<Station> cabinPoints(Object value, String name, String island, LocationRegistry registry,
                                             List<String> missing) {
        var result = new ArrayList<Station>();
        for (var item : value instanceof List<?> list ? list : List.of(text(value))) {
            var ref = text(item);
            if (ref.isEmpty()) {
                continue;
            }
            registry.point(ref).ifPresentOrElse(p -> result.add(new Station(TransitNetwork.key(p.id()), TransitMode.BUS, name,
                    island, p.world(), p.x(), p.y(), p.z(), p.yaw(), p.pitch(), Optional.empty())), () -> missing.add(ref));
        }
        return result;
    }

    private static void parseStations(Map<?, ?> parent, String key, TransitMode mode, LocationRegistry registry,
                                      List<Station> stations, List<String> warnings) {
        var section = (mode == TransitMode.TRAIN ? "train." : "taxi.") + key;
        var seen = new LinkedHashSet<String>();
        var missing = new ArrayList<String>();
        int index = 0;
        for (var entry : list(parent, key, section, warnings)) {
            index++;
            var where = section + "[" + index + "]";
            if (entry instanceof Map<?, ?> map && Boolean.FALSE.equals(map.get("open"))) {
                continue; // 아직 열지 않은 곳
            }
            var station = station(entry, mode, where, text(parent.get("island")), registry, missing, warnings);
            if (station.isEmpty()) {
                continue;
            }
            if (!seen.add(station.get().id())) {
                warnings.add(where + ": 중복 항목 " + station.get().id());
                continue;
            }
            stations.add(station.get());
        }
        if (!missing.isEmpty()) {
            warnings.add(section + ": " + seen.size() + "곳을 씁니다" + unregistered(missing));
        }
    }

    /**
     * 항목은 지점 ID 문자열이거나 {@code {ref, name, island, side, open}} 맵이다. 섬을 적지 않으면 {@code island}, 그것도 비었으면 월드의
     * 논리 이름을 쓴다. 풀 수 없으면 경고하고 비어 있다. 좌표를 아직 등록하지 않은
     * 지점은 경고 대신 {@code missing}에 모은다.
     */
    private static Optional<Station> station(Object entry, TransitMode mode, String where, String island, LocationRegistry registry,
                                             List<String> missing, List<String> warnings) {
        String ref;
        String name = "";
        String sideText = "";
        if (entry instanceof Map<?, ?> map) {
            ref = text(map.get("ref"));
            name = text(map.get("name"));
            island = mode != TransitMode.BUS && map.containsKey("island") ? text(map.get("island")) : island;
            sideText = text(map.get("side"));
            if (ref.isEmpty()) {
                warnings.add(where + ": ref(locations.yml 지점 id)가 필요합니다");
                return Optional.empty();
            }
        } else {
            ref = text(entry);
            if (ref.isEmpty()) {
                warnings.add(where + ": 지점 id가 비어 있습니다");
                return Optional.empty();
            }
        }
        Optional<Point> point = registry.point(ref);
        if (point.isEmpty()) {
            if (registry.zone(ref).isPresent()) {
                warnings.add(where + ": " + registry.refProblem(ref, true));
            } else {
                missing.add(ref);
            }
            return Optional.empty();
        }
        Optional<Station.Side> side = Optional.empty();
        if (!sideText.isEmpty()) {
            side = Station.Side.of(sideText);
            if (side.isEmpty() || mode != TransitMode.TRAIN) {
                warnings.add(where + ": side는 기차역(train)에만 city 또는 countryside로 적습니다 (" + sideText + ")");
                return Optional.empty();
            }
        }
        var p = point.get();
        var id = TransitNetwork.key(p.id());
        return Optional.of(new Station(id, mode, name.isEmpty() ? id : name,
                island.isEmpty() ? registry.logicalWorld(p.world()) : island, p.world(), p.x(), p.y(), p.z(), p.yaw(), p.pitch(), side));
    }

    // --- 값 읽기 ---

    static Map<?, ?> section(Map<?, ?> parent, String key, List<String> warnings) {
        var value = parent.get(key);
        if (value == null) {
            return Map.of();
        }
        if (value instanceof Map<?, ?> map) {
            return map;
        }
        warnings.add(key + ": 섹션 형식이 아닙니다 (무시)");
        return Map.of();
    }

    static List<?> list(Map<?, ?> section, String key, String where, List<String> warnings) {
        var value = section.get(key);
        if (value == null) {
            return List.of();
        }
        if (value instanceof List<?> list) {
            return list;
        }
        warnings.add(where + ": 목록이어야 합니다 (무시)");
        return List.of();
    }

    static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    static Double decimal(Object value) {
        try {
            var parsed = new BigDecimal(String.valueOf(value).trim()).doubleValue();
            return Double.isFinite(parsed) ? parsed : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Long wholeNumber(Object value) {
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            return ((Number) value).longValue();
        }
        try {
            return new BigDecimal(String.valueOf(value).trim()).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }
}
