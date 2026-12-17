package kr.shkworld.shktown.core.location;

import java.util.Optional;

/** NPC 플러그인(Citizens)이 알려 주는 NPC 위치. Core는 Citizens를 모른다 (LOC-REQ-007). */
@FunctionalInterface
public interface NpcLookup {
    /** 월드 이름은 실제 Bukkit 월드 이름. NPC가 없거나 위치를 알 수 없으면 비어 있다. */
    Optional<Position> position(int npcId);

    record Position(String world, double x, double y, double z) {}
}
