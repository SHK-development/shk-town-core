package kr.shkworld.shktown.core.navigation;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * 내비가 지금 어디를 가리킬지 고른다 (Bukkit 없음). 목적지와 같은 월드에 있으면 목적지, 다른 월드에 있으면 그 월드에서
 * 가장 가까운 섬 간 이동 승강장(기차·택시, 버스 제외 POL-104), 승강장도 없으면 안내할 곳이 없다 (POL-102). 정류장 도착은 최종 도착이 아니므로 안내는 끝나지 않는다.
 */
public final class NavGuide {
    private NavGuide() {
    }

    /** 안내 지점 하나 (목적지 또는 정류장). */
    public record Waypoint(String name, double x, double y, double z) {
        public double distanceSquared(double px, double py, double pz) {
            double dx = x - px;
            double dy = y - py;
            double dz = z - pz;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    /** DESTINATION은 같은 월드의 목적지, STATION은 다른 월드라서 대신 가리키는 정류장, NONE은 가리킬 곳이 없는 경우. */
    public enum Kind {
        DESTINATION, STATION, NONE
    }

    public record Target(Kind kind, Optional<Waypoint> point) {
    }

    /**
     * @param station 플레이어가 있는 월드에서 섬 간 이동이 되는 가장 가까운 승강장(기차역·택시 승강장). 다른 월드일 때만 부른다 (교통이 꺼져 있으면 비어 있어도 된다).
     */
    public static Target target(String playerWorld, NavDestination destination, Supplier<Optional<Waypoint>> station) {
        if (playerWorld.equals(destination.world())) {
            return new Target(Kind.DESTINATION, Optional.of(
                    new Waypoint(destination.name(), destination.x(), destination.y(), destination.z())));
        }
        var stop = station.get();
        return new Target(stop.isPresent() ? Kind.STATION : Kind.NONE, stop);
    }
}
