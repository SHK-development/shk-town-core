package kr.shkworld.shktown.core.shop;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * 창고에 돌려넣다가 DB 반영에 실패한 물품 (MEDICAL-REQ-013 반환, QA L2 D2 2026-12-18). 플레이어는 이미 인벤토리에서 뺐으므로
 * 플레이어에게 되돌리지 않고 <b>창고 쪽으로 다시 넣을 몫</b>으로 들고 있다가, 다음 창고 열기·반환 트랜잭션에서 함께 재고에 더한다.
 * 플레이어에게 되돌리면 가방이 찼을 때 발밑에 떨어져 다른 사람이 줍거나(MEDICAL-REQ-014 위반), 접속할 때 퇴근 상태로
 * [의료] 물품을 받게 된다(MEDICAL-REQ-015 취지와 어긋남). 메모리에만 있으므로 서버가 그 사이 꺼지면 사라진다: 그때를 위해
 * 같은 내용을 로그(SEVERE)에도 남긴다 (수동 복구용). 메인 스레드에서만 쓴다.
 */
public final class PendingReturns {
    /**
     * 누가 돌려넣던 물품인지(로그·복구용)와 아이템 ID, 개수. {@code worn}이 있으면 닳은 물품 하나를 직렬화한 바이트이고
     * (개발자 결정 ⑨: 닳은 물품은 상태째 보관), 그때 개수는 1이다.
     */
    public record Entry(UUID player, String itemId, int count, byte[] worn) {
        public Entry {
            if (player == null || itemId == null || itemId.isBlank() || count < 1
                    || (worn != null && (count != 1 || worn.length == 0))) {
                throw new IllegalArgumentException("반환 물품이 올바르지 않습니다: " + player + " " + itemId + " x" + count);
            }
        }

        public boolean isWorn() {
            return worn != null;
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    public void add(UUID player, String itemId, int count) {
        entries.add(new Entry(player, itemId, count, null));
    }

    /** 닳은 물품 하나를 다시 넣을 몫으로 둔다. */
    public void addWorn(UUID player, String itemId, byte[] item) {
        entries.add(new Entry(player, itemId, 1, item));
    }

    /** 다시 넣을 물품을 모두 꺼낸다. 꺼낸 뒤 반영에 실패하면 {@link #restore}로 되돌린다 (그 사이 두 번 꺼내지 않는다). */
    public List<Entry> drain() {
        var drained = List.copyOf(entries);
        entries.clear();
        return drained;
    }

    /** {@link #drain}으로 꺼냈지만 반영하지 못한 물품을 다시 둔다. */
    public void restore(Collection<Entry> failed) {
        entries.addAll(failed);
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }
}
