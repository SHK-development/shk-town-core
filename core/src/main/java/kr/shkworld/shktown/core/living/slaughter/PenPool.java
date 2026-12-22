package kr.shkworld.shktown.core.living.slaughter;

import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.Pen;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 사전 제작 우리 배정 (SLAUGHTER-DEC-002). 메인 스레드에서만 쓴다. 입장 DB 처리 <b>전에</b> 우리를 예약하고,
 * 입장이 실패하거나 세션이 끝나면 반납한다. 한 플레이어는 우리 하나만 가진다.
 */
public final class PenPool {
    private List<Pen> pens;
    private final Map<String, UUID> occupied = new HashMap<>();

    public PenPool(List<Pen> pens) {
        this.pens = List.copyOf(pens);
    }

    /**
     * 우리 목록을 바꾼다 (skinning.yml 다시 읽기). 진행 중인 세션은 입장 때 받은 우리를 끝까지 쓰고, 같은 ID의 우리는 그 세션이
     * 끝날 때까지 비지 않은 것으로 남는다.
     */
    public void replace(List<Pen> pens) {
        this.pens = List.copyOf(pens);
    }

    /** 해당 동물의 빈 우리를 예약한다. 이미 우리를 가진 플레이어이거나 빈 우리가 없으면 empty. */
    public Optional<Pen> reserve(String animal, UUID player) {
        if (occupied.containsValue(player)) {
            return Optional.empty();
        }
        for (var pen : pens) {
            if (pen.animal().equals(animal) && !occupied.containsKey(pen.id())) {
                occupied.put(pen.id(), player);
                return Optional.of(pen);
            }
        }
        return Optional.empty();
    }

    /** 그 플레이어가 가진 우리만 반납한다 (다른 세션이 다시 받은 우리를 잘못 풀지 않도록). */
    public void release(Pen pen, UUID player) {
        occupied.remove(pen.id(), player);
    }

    public boolean has(String animal) {
        return pens.stream().anyMatch(pen -> pen.animal().equals(animal));
    }

    public int free(String animal) {
        return (int) pens.stream().filter(pen -> pen.animal().equals(animal) && !occupied.containsKey(pen.id())).count();
    }
}
