package kr.shkworld.shktown.core.location;

/**
 * locations.yml의 구역 (LOC-REQ-003): 직육면체, 양 끝 포함. min ≤ max로 정규화돼 있다.
 * {@code world}는 실제 Bukkit 월드 이름이다.
 *
 * @param kind 용도 (fishing·mining·woodcutting·farming·slaughter·cityhall 등 소문자 단어)
 */
public record Zone(String id, String kind, String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                   String note) {
    public Zone {
        int x0 = Math.min(minX, maxX), x1 = Math.max(minX, maxX);
        int y0 = Math.min(minY, maxY), y1 = Math.max(minY, maxY);
        int z0 = Math.min(minZ, maxZ), z1 = Math.max(minZ, maxZ);
        minX = x0;
        maxX = x1;
        minY = y0;
        maxY = y1;
        minZ = z0;
        maxZ = z1;
    }

    public boolean contains(String world, int x, int y, int z) {
        return this.world.equals(world) && x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }
}
