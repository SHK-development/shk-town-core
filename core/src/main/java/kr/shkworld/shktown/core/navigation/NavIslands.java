package kr.shkworld.shktown.core.navigation;

import java.util.OptionalDouble;

/**
 * 두 위치가 같은 섬인지 본다 (NAV-REQ-006). 월드가 다르면 다른 섬이다. 두 섬이 한 월드에 있으면 x 좌표 경계로 나눈다: 경계보다
 * 작으면 2섬, 경계부터 큰 쪽은 1섬.
 *
 * @param borderX 비어 있으면 월드로만 나눈다
 */
public record NavIslands(OptionalDouble borderX) {
    public static final NavIslands BY_WORLD = new NavIslands(OptionalDouble.empty());

    public boolean same(String world, double x, String otherWorld, double otherX) {
        return world.equals(otherWorld)
                && (borderX.isEmpty() || x < borderX.getAsDouble() == otherX < borderX.getAsDouble());
    }
}
