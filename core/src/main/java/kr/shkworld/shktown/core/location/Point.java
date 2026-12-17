package kr.shkworld.shktown.core.location;

import java.util.OptionalInt;

/**
 * locations.yml의 지점 (LOC-REQ-002). {@code world}는 논리 월드 이름을 풀어 얻은 실제 Bukkit 월드 이름이다.
 *
 * @param npcId Citizens NPC ID, 없으면 null
 * @param note  운영자 메모, 없으면 빈 문자열
 */
public record Point(String id, String world, double x, double y, double z, float yaw, float pitch, Integer npcId,
                    String note) {
    public OptionalInt npc() {
        return npcId == null ? OptionalInt.empty() : OptionalInt.of(npcId);
    }

    public double distanceSquared(double otherX, double otherY, double otherZ) {
        double dx = x - otherX, dy = y - otherY, dz = z - otherZ;
        return dx * dx + dy * dy + dz * dz;
    }
}
