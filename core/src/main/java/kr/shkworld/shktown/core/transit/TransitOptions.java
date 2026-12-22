package kr.shkworld.shktown.core.transit;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * 플레이어가 지금 선 자리에서 이용할 수 있는 교통 선택지 (TRANSIT-REQ-055·061·063).
 * Bukkit과 돈에 의존하지 않는다. 플레이어는 정류장·역·승강장 반경({@link TransitConfig#boardRadius}) 안에 있어야 하고,
 * 어느 수단인지는 그 정류장의 종류가 정한다.
 */
public final class TransitOptions {
    private TransitOptions() {
    }

    /** 지금 서 있는 정류장과 그곳까지의 거리(블록). */
    public record Here(Station station, double distance) {
    }

    /** 목적지 하나. 요금이 비어 있으면 요금이 정해지지 않은 것이고, 거리는 같은 섬의 택시에서만 있다. */
    public record Option(Station station, OptionalLong fare, OptionalDouble distance) {
    }

    /**
     * 반경 안에서 가장 가까운 정류장. 거리가 같으면 버스, 기차, 택시 순으로 고른다.
     */
    public static Optional<Here> nearest(TransitConfig config, String world, double x, double y, double z) {
        return nearest(config, world, x, y, z, config.boardRadius() * config.boardRadius());
    }

    /**
     * 반경과 상관없이 그 월드에서 다른 섬으로 가는 수단의 가장 가까운 곳: 기차역, 섬 간 택시를 켰으면 택시 승강장도
     * (내비가 다른 월드 목적지 대신 안내할 곳). 없으면 비어 있다. 거리가 같을 때의 순서는 {@link #nearest}와 같다.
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
            boolean crossesIslands = mode == TransitMode.TRAIN || mode == TransitMode.TAXI && config.taxiRide().interIsland();
            if (!mode.boardable() || crossWorldOnly && !crossesIslands) {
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

    /** 이 정류장에서 고를 수 있는 목적지. 시간표로 도는 버스는 목적지를 고르지 않으므로 들어가지 않는다. */
    public static List<Option> destinations(TransitConfig config, Station from) {
        return switch (from.mode()) {
            case BUS -> bus(config, from);
            case TRAIN -> train(config, from);
            case TAXI -> taxi(config, from);
            case BUILDING -> List.of();
        };
    }

    /** 이 정류장에서 바로 이동하는 노선의 다른 정류장을, 노선 순서대로 (여러 노선에 있으면 먼저 나온 자리에서 한 번만). */
    private static List<Option> bus(TransitConfig config, Station from) {
        var ids = new LinkedHashSet<String>();
        for (var route : config.network().routesServing(from.id())) {
            if (!route.scheduled()) {
                ids.addAll(route.stops());
            }
        }
        ids.remove(from.id());
        var result = new ArrayList<Option>();
        for (var id : ids) {
            config.network().station(TransitMode.BUS, id).filter(station -> station.island().equals(from.island()))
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

    /** 건물, 승강장, 버스 정류장, 기차역 순서로 설정에 적은 차례(노선도 번호순)대로. 다른 섬은 설정으로 켰을 때만 넣는다. */
    private static List<Option> taxi(TransitConfig config, Station from) {
        var network = config.network();
        var result = new ArrayList<Option>();
        for (var mode : List.of(TransitMode.BUILDING, TransitMode.TAXI, TransitMode.BUS, TransitMode.TRAIN)) {
            if (!config.taxiRide().categories().contains(mode.key())) {
                continue;
            }
            for (var station : network.stations(mode)) {
                boolean sameIsland = station.island().equals(from.island());
                if (station.id().equals(from.id()) || !sameIsland && !config.taxiRide().interIsland()) {
                    continue;
                }
                result.add(new Option(station, OptionalLong.of(TaxiFare.fare(config.taxi(), network, from, station)),
                        sameIsland ? OptionalDouble.of(TaxiFare.distance(from, station)) : OptionalDouble.empty()));
            }
        }
        return result;
    }

    private static OptionalLong optional(Optional<Long> fare) {
        return fare.map(OptionalLong::of).orElseGet(OptionalLong::empty);
    }
}
