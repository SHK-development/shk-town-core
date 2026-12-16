package kr.shkworld.shktown.core.navigation;

/**
 * 내비 목적지 하나 (navigation.yml 한 항목).
 *
 * @param id  ASCII 고유 ID (명령 {@code /내비 <ID>})
 * @param sub 세부 분류 (없으면 빈 문자열)
 */
public record NavDestination(String id, String name, NavCategory category, String sub, String world,
                             double x, double y, double z) {
    /** 같은 월드에서의 수평 거리 제곱이 아니라 3차원 직선 거리 제곱. */
    public double distanceSquared(double px, double py, double pz) {
        double dx = x - px;
        double dy = y - py;
        double dz = z - pz;
        return dx * dx + dy * dy + dz * dz;
    }
}
