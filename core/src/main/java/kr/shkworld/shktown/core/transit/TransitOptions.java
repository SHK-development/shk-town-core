package kr.shkworld.shktown.core.transit;

import kr.shkworld.shktown.core.navigation.NavIslands;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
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

    /** 목적지 하나. 요금이 비어 있으면 요금이 정해지지 않은 것이다. 거리와 타고 가는 시간은 택시에만 있고, 거리는 같은 섬일 때만 있다. */
    public record Option(Station station, OptionalLong fare, OptionalDouble distance, OptionalInt seconds) {
    }

    /** 반경 안에서 가장 가까운 버스 정류장. 택시는 휴대폰에서 부르고({@link TaxiRules}) 기차는 개찰구에서 탄다. */
    public static Optional<Here> nearest(TransitConfig config, String world, double x, double y, double z) {
        return nearest(config.network().stations(TransitMode.BUS), world, x, y, z, config.boardRadius() * config.boardRadius());
    }

    /**
     * 반경과 상관없이 지금 섬에서 다른 섬으로 가는 수단의 가장 가까운 곳: 기차역, 섬 간 택시를 켰으면 택시 승강장도
     * (내비가 다른 섬 목적지 대신 안내할 곳). 없으면 비어 있다.
     */
    public static Optional<Here> nearestOnIsland(TransitConfig config, NavIslands islands, String world, double x, double y,
                                                 double z) {
        var stations = new ArrayList<>(config.network().stations(TransitMode.TRAIN));
        config.train().ends().stream().map(TrainLine.End::platform).forEach(stations::add);
        if (config.taxi().interIsland()) {
            stations.addAll(config.network().stations(TransitMode.TAXI));
        }
        stations.removeIf(station -> !islands.same(world, x, station.world(), station.x()));
        return nearest(stations, world, x, y, z, Double.POSITIVE_INFINITY);
    }

    private static Optional<Here> nearest(List<Station> stations, String world, double x, double y, double z, double withinSquared) {
        return stations.stream().filter(station -> station.world().equals(world) && distanceSquared(station, x, y, z) <= withinSquared)
                .min(Comparator.comparingDouble(station -> distanceSquared(station, x, y, z)))
                .map(station -> new Here(station, Math.sqrt(distanceSquared(station, x, y, z))));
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
            // 택시 목적지는 부르는 종류마다 다르고(TaxiRules), 기차는 표로 정해진 상대편 역에만 간다
            case TAXI, TRAIN, BUILDING -> List.of();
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
                            OptionalDouble.empty(), OptionalInt.empty())));
        }
        return result;
    }

    private static OptionalLong optional(Optional<Long> fare) {
        return fare.map(OptionalLong::of).orElseGet(OptionalLong::empty);
    }
}
