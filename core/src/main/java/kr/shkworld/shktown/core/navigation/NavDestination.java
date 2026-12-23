package kr.shkworld.shktown.core.navigation;

import java.util.List;

/**
 * 내비 목적지 하나 (navigation.yml 한 항목).
 *
 * @param id  ASCII 고유 ID (명령 {@code /내비 <ID>})
 * @param sub 세부 분류 (없으면 빈 문자열)
 * @param groups 목록에서 한 줄로 묶이는 이름들. 같은 묶음에서는 가장 가까운 곳만 보인다. 비어 있으면 혼자 한 줄이다
 */
public record NavDestination(String id, String name, NavCategory category, String sub, String world,
                             double x, double y, double z, List<Group> groups) {
    /** 같은 일을 하는 여러 곳의 묶음 (편의점, 01번 버스, 택시 승차장). ID는 {@code /내비 <ID>}로도 쓴다. */
    public record Group(String id, String name) {
    }

    public NavDestination {
        groups = List.copyOf(groups);
    }

    public NavDestination(String id, String name, NavCategory category, String sub, String world,
                          double x, double y, double z) {
        this(id, name, category, sub, world, x, y, z, List.of());
    }

    /** 같은 월드에서의 수평 거리 제곱이 아니라 3차원 직선 거리 제곱. */
    public double distanceSquared(double px, double py, double pz) {
        double dx = x - px;
        double dy = y - py;
        double dz = z - pz;
        return dx * dx + dy * dy + dz * dz;
    }
}
