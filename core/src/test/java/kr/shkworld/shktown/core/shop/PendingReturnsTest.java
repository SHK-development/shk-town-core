package kr.shkworld.shktown.core.shop;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 반환에 실패한 물품 (MEDICAL-REQ-013, QA L2 D2): 창고 쪽으로 다시 넣을 몫으로 한 번씩만 꺼내지고, 실패하면 되돌아온다. */
class PendingReturnsTest {
    @Test
    void entriesAreDrainedExactlyOnce() {
        var pending = new PendingReturns();
        var player = UUID.randomUUID();
        pending.add(player, "shktown:civil_aed", 2);
        pending.add(UUID.randomUUID(), "shktown:civil_aed", 1);
        assertFalse(pending.isEmpty());

        var first = pending.drain();
        assertEquals(2, first.size());
        assertEquals(3, first.stream().mapToInt(PendingReturns.Entry::count).sum());
        assertTrue(pending.drain().isEmpty(), "두 번 반영(복제)되지 않는다");
        assertTrue(pending.isEmpty());
    }

    @Test
    void failedEntriesAreRestoredForTheNextTry() {
        var pending = new PendingReturns();
        pending.add(UUID.randomUUID(), "shktown:civil_aed", 1);
        var drained = pending.drain();
        pending.add(UUID.randomUUID(), "shktown:civil_aed", 4); // 그 사이 생긴 새 실패
        pending.restore(drained);
        assertEquals(5, pending.drain().stream().mapToInt(PendingReturns.Entry::count).sum(), "잃어버리지 않는다");
    }

    @Test
    void invalidEntriesAreRejected() {
        var pending = new PendingReturns();
        assertThrows(IllegalArgumentException.class, () -> pending.add(UUID.randomUUID(), "shktown:civil_aed", 0));
        assertThrows(IllegalArgumentException.class, () -> pending.add(UUID.randomUUID(), " ", 1));
        assertThrows(IllegalArgumentException.class, () -> pending.add(null, "shktown:civil_aed", 1));
    }

    @Test
    void wornItemsKeepTheirOwnDataOneEntryEach() {
        // 목적: 닳은 물품(결정 ⑨)은 상태 바이트를 그대로 들고 있다가 돌려준다. 빈 데이터는 받지 않는다.
        var pending = new PendingReturns();
        var data = new byte[] {1, 2, 3};
        pending.addWorn(UUID.randomUUID(), "shktown:civil_aed", data);
        var drained = pending.drain();
        assertEquals(1, drained.size());
        assertTrue(drained.get(0).isWorn());
        assertArrayEquals(data, drained.get(0).worn());
        assertThrows(IllegalArgumentException.class, () -> pending.addWorn(UUID.randomUUID(), "shktown:civil_aed", new byte[0]));
    }
}
