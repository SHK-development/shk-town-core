package kr.shkworld.shktown.core.shop;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 119 창고에 돌려넣다가 실패해 플레이어에게 되돌려 줘야 하는데 그 순간 접속해 있지 않은 물품 (MEDICAL-REQ-013 반환).
 * 인벤토리에서 이미 뺀 물품이 증발하지 않게 접속할 때 다시 지급한다. 메모리에만 있으므로 서버가 그 사이 꺼지면 사라진다:
 * 그때를 위해 같은 내용을 로그(SEVERE)에도 남긴다 (수동 복구용). 메인 스레드에서만 쓴다.
 */
public final class UndeliveredItems {
    /** 아이템 ID와 개수. */
    public record Entry(String itemId, int count) {
        public Entry {
            if (itemId == null || itemId.isBlank() || count < 1) {
                throw new IllegalArgumentException("아이템과 개수가 올바르지 않습니다: " + itemId + " x" + count);
            }
        }
    }

    private final Map<UUID, List<Entry>> owed = new HashMap<>();

    public void add(UUID player, String itemId, int count) {
        owed.computeIfAbsent(player, ignored -> new ArrayList<>()).add(new Entry(itemId, count));
    }

    /** 이 플레이어에게 돌려줄 물품을 모두 꺼낸다 (한 번 꺼내면 비워지므로 두 번 지급되지 않는다). */
    public List<Entry> drain(UUID player) {
        var entries = owed.remove(player);
        return entries == null ? List.of() : List.copyOf(entries);
    }

    public boolean owes(UUID player) {
        return owed.containsKey(player);
    }
}
