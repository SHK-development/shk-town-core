package kr.shkworld.shktown.core.transit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Function;

/**
 * 플레이어가 지금 선 자리에서 이용할 수 있는 교통 선택지 (TRANSIT-DEC-001·002·004·005 임시 결정 2026-12-18).
 * Bukkit과 돈에 의존하지 않는다. 플레이어는 정류장·역·승강장 반경({@link TransitConfig#boardRadius}) 안에 있어야 하고,
 * 어느 수단인지는 그 정류장의 종류가 정한다.
 */
public final class TransitOptions {
    /** 택시 목적지 중 transit.yml에서 읽는 분류. 나머지 분류는 내비 목적지에서 가져온다. */
    private static final Set<String> FROM_TRANSIT = Set.of("taxi", "bus", "train");

    private TransitOptions() {
    }

    /** 지금 서 있는 정류장과 그곳까지의 거리(블록). */
    public record Here(Station station, double distance) {
    }

    /** 목적지 하나. 요금이 비어 있으면 요금이 정해지지 않은 것이고, 거리는 같은 월드의 택시에서만 있다. */
    public record Option(Station station, OptionalLong fare, OptionalDouble distance) {
    }

    /**
     * 반경 안에서 가장 가까운 정류장. 거리가 같으면 버스, 기차, 택시 순으로 고른다.
     */
    public static Optional<Here> nearest(TransitConfig config, String world, double x, double y, double z) {
        return nearest(config, world, x, y, z, config.boardRadius() * config.boardRadius());
    }

    /**
     * 반경과 상관없이 그 월드에서 섬 간 이동이 되는 수단(기차·택시, {@link TransitMode#crossesWorlds})의 가장 가까운 승강장
     * (내비가 다른 월드 목적지 대신 안내할 곳, POL-104로 버스 정류장은 제외). 없으면 비어 있다. 거리가 같을 때의 순서는
     * {@link #nearest}와 같다.
     */
    public static Optional<Here> nearestInWorld(TransitConfig config, String world, double x, double y, double z) {
        return nearest(config, world, x, y, z, Double.POSITIVE_INFINITY, true);
    }

    private static Optional<Here> nearest(TransitConfig config, String world, double x, double y, double z,
                                          double bestSquared) {
        return nearest(config, world, x, y, z, bestSquared, false);
    }

    private static Optional<Here> nearest(TransitConfig config, String world, double x, double y, double z,
                                          double bestSquared, boolean crossWorldOnly) {
        Station best = null;
        boolean found = false;
        for (var mode : TransitMode.values()) {
            if (crossWorldOnly && !mode.crossesWorlds()) {
                continue;
            }
            for (var station : config.network().stations(mode)) {
                if (!station.world().equals(world)) {
                    continue;
                }
                double dx = station.x() - x;
                double dy = station.y() - y;
                double dz = station.z() - z;
                double squared = dx * dx + dy * dy + dz * dz;
                if (squared <= bestSquared && (!found || squared < distanceSquared(best, x, y, z))) {
                    best = station;
                    found = true;
                }
            }
        }
        return found ? Optional.of(new Here(best, Math.sqrt(distanceSquared(best, x, y, z)))) : Optional.empty();
    }

    private static double distanceSquared(Station station, double x, double y, double z) {
        double dx = station.x() - x;
        double dy = station.y() - y;
        double dz = station.z() - z;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * @param extras 택시의 목적지 분류 중 transit.yml에 없는 것(공공기관·납품처 등)을 내비 목적지에서 가져오는 함수. 인자는
     *               가져올 분류 id 집합이다.
     */
    public static List<Option> destinations(TransitConfig config, Station from,
                                            Function<Set<String>, List<Station>> extras) {
        return switch (from.mode()) {
            case BUS -> bus(config, from);
            case TRAIN -> train(config, from);
            case TAXI -> taxi(config, from, extras);
        };
    }

    /**
     * 이 정류장을 지나는 노선의 다른 정류장을, 노선 순서대로 (여러 노선에 있으면 먼저 나온 자리에서 한 번만). 버스는 섬 간
     * 이동을 하지 않으므로(POL-104) 다른 월드의 정류장은 노선에 있어도 목록에 넣지 않는다.
     */
    private static List<Option> bus(TransitConfig config, Station from) {
        var ids = new LinkedHashSet<String>();
        for (var route : config.network().routesServing(from.id())) {
            ids.addAll(route.stops());
        }
        ids.remove(from.id());
        var result = new ArrayList<Option>();
        for (var id : ids) {
            config.network().station(TransitMode.BUS, id).filter(station -> station.world().equals(from.world()))
                    .ifPresent(station -> result.add(new Option(station, optional(config.busFare(from.id(), station.id())),
                            OptionalDouble.empty())));
        }
        return result;
    }

    private static List<Option> train(TransitConfig config, Station from) {
        var fare = config.fare(TransitMode.TRAIN);
        var result = new ArrayList<Option>();
        for (var station : config.network().stations(TransitMode.TRAIN)) {
            if (!station.id().equals(from.id())) {
                result.add(new Option(station, optional(fare), OptionalDouble.empty()));
            }
        }
        return result;
    }

    private static List<Option> taxi(TransitConfig config, Station from, Function<Set<String>, List<Station>> extras) {
        var categories = config.taxiRide().categories();
        var byId = new LinkedHashMap<String, Station>();
        var network = config.network();
        if (categories.contains("taxi")) {
            network.stations(TransitMode.TAXI).forEach(station -> byId.putIfAbsent(station.id(), station));
        }
        if (categories.contains("bus")) {
            network.stations(TransitMode.BUS).forEach(station -> byId.putIfAbsent(station.id(), station));
        }
        if (categories.contains("train")) {
            network.stations(TransitMode.TRAIN).forEach(station -> byId.putIfAbsent(station.id(), station));
        }
        var others = new LinkedHashSet<>(categories);
        others.removeAll(FROM_TRANSIT);
        if (!others.isEmpty()) {
            for (var station : extras.apply(others)) {
                byId.putIfAbsent(TransitNetwork.key(station.id()), station);
            }
        }
        byId.remove(from.id());
        var result = new ArrayList<Option>();
        for (var station : byId.values()) {
            boolean sameWorld = station.world().equals(from.world());
            result.add(new Option(station, OptionalLong.of(TaxiFare.fare(config.taxi(), network, from, station)),
                    sameWorld ? OptionalDouble.of(TaxiFare.distance(from, station)) : OptionalDouble.empty()));
        }
        // 가까운 곳이 먼저, 월드가 다른 곳은 맨 뒤 (id 순)
        result.sort(Comparator.<Option>comparingDouble(option -> option.distance().orElse(Double.MAX_VALUE))
                .thenComparing(option -> option.station().id()));
        return result;
    }

    private static OptionalLong optional(Optional<Long> fare) {
        return fare.map(OptionalLong::of).orElseGet(OptionalLong::empty);
    }
}
