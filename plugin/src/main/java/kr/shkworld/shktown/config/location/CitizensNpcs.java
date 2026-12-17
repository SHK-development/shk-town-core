package kr.shkworld.shktown.config.location;

import kr.shkworld.shktown.core.location.NpcLookup;
import net.citizensnpcs.api.CitizensAPI;

import java.util.Optional;

/**
 * Citizens NPC 위치를 읽는다 (읽기 전용, LOC-REQ-007). Citizens가 켜져 있을 때만 만든다 — 이 클래스를 불러오면
 * Citizens API를 쓴다.
 */
final class CitizensNpcs implements NpcLookup {
    @Override
    public Optional<Position> position(int npcId) {
        var npc = CitizensAPI.getNPCRegistry().getById(npcId);
        if (npc == null) {
            return Optional.empty();
        }
        var location = npc.getStoredLocation();
        if (location == null || location.getWorld() == null) {
            return Optional.empty();
        }
        return Optional.of(new Position(location.getWorld().getName(), location.getX(), location.getY(), location.getZ()));
    }
}
