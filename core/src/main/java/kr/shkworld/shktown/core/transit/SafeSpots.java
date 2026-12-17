package kr.shkworld.shktown.core.transit;

import java.util.Optional;

/**
 * 도착 좌표 근처의 안전한 자리를 찾는다 (TRANSIT-REQ-040: 막힌 블록·낙하 방지). 같은 x·z 기둥에서 요청한 높이에 가까운
 * 순서(0, +1, -1, +2, -2, ...)로 보고, 발밑이 단단하고 발·머리 칸이 안전하게 빈 첫 자리를 고른다. 없으면 이동하지 않는다.
 */
public final class SafeSpots {
    private SafeSpots() {}

    /** 블록 좌표. 높이는 발이 놓일 칸이다. */
    public record Spot(int x, int y, int z) {}

    public static Optional<Spot> find(Terrain terrain, int x, int y, int z, int range) {
        for (int offset = 0; offset <= range; offset++) {
            if (safe(terrain, x, y + offset, z)) {
                return Optional.of(new Spot(x, y + offset, z));
            }
            if (offset > 0 && safe(terrain, x, y - offset, z)) {
                return Optional.of(new Spot(x, y - offset, z));
            }
        }
        return Optional.empty();
    }

    static boolean safe(Terrain terrain, int x, int y, int z) {
        return terrain.cell(x, y - 1, z) == Terrain.Cell.SOLID
                && terrain.cell(x, y, z) == Terrain.Cell.PASSABLE
                && terrain.cell(x, y + 1, z) == Terrain.Cell.PASSABLE;
    }
}
