package kr.shkworld.shktown.core.transit;

import java.util.Optional;

/**
 * 정류장·승강장·역 (TRANSIT-REQ-007). 위치는 locations.yml 지점이고 {@code id}는 그 지점 ID(소문자)다. 도착하면 이
 * 좌표 근처의 안전한 자리로 이동한다. {@code side}는 기차역의 도시/시골 쪽이며 비어 있을 수 있다. 1섬과 2섬이 같은 월드에 있을 수
 * 있으므로 어느 섬인지는 월드 이름이 아니라 {@code island}로 구분한다 (TRANSIT-REQ-067).
 */
public record Station(String id, TransitMode mode, String name, String island, String world, double x, double y, double z, float yaw,
                      float pitch, Optional<Side> side) {
    /** 월드 이름을 섬으로 쓰는 정류장. */
    public Station(String id, TransitMode mode, String name, String world, double x, double y, double z, float yaw,
                   float pitch, Optional<Side> side) {
        this(id, mode, name, world, world, x, y, z, yaw, pitch, side);
    }

    /** 이 지점이 가리키는 블록인가. */
    public boolean isBlock(String world, int x, int y, int z) {
        return this.world.equals(world) && (int) Math.floor(this.x) == x && (int) Math.floor(this.y) == y && (int) Math.floor(this.z) == z;
    }

    public enum Side {
        CITY, COUNTRYSIDE;

        public static Optional<Side> of(String text) {
            if (text == null) {
                return Optional.empty();
            }
            return switch (text.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "city" -> Optional.of(CITY);
                case "countryside" -> Optional.of(COUNTRYSIDE);
                default -> Optional.empty();
            };
        }
    }
}
