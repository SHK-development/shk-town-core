package kr.shkworld.shktown.core.transit;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 택시 내부 칸의 배정 (TRANSIT-REQ-089). 부르고 기다리는 동안에도 칸을 차지하며 한 칸에는 한 명만 탄다. 메인 스레드에서만 쓰므로
 * 마지막 칸을 동시에 요청해도 먼저 온 한 명만 받는다.
 */
public final class TaxiSlots {
    /** 배정한 칸. */
    public record Slot(TaxiKind kind, Station cell) {
    }

    private final Map<UUID, Slot> taken = new HashMap<>();

    /** 빈 칸 하나를 차지한다. 이미 차지한 사람이거나 빈 칸이 없으면 비어 있다. */
    public Optional<Slot> take(UUID player, TaxiKind kind, List<Station> cells) {
        if (taken.containsKey(player)) {
            return Optional.empty();
        }
        var free = cells.stream().filter(cell -> !used(kind, cell)).findFirst().map(cell -> new Slot(kind, cell));
        free.ifPresent(slot -> taken.put(player, slot));
        return free;
    }

    public void release(UUID player) {
        taken.remove(player);
    }

    /** 지금 등록된 칸 중 비어 있는 수. */
    public int free(TaxiKind kind, List<Station> cells) {
        return (int) cells.stream().filter(cell -> !used(kind, cell)).count();
    }

    private boolean used(TaxiKind kind, Station cell) {
        return taken.values().stream().anyMatch(slot -> slot.kind() == kind && slot.cell().id().equals(cell.id()));
    }

    public void clear() {
        taken.clear();
    }
}
