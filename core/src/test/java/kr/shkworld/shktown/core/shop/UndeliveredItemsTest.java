package kr.shkworld.shktown.core.shop;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 반환 실패 때 접속 중이 아니던 플레이어의 물품 (MEDICAL-REQ-013): 접속할 때 한 번만 돌려준다. */
class UndeliveredItemsTest {
    @Test
    void ownedItemsAreHandedBackExactlyOnce() {
        var owed = new UndeliveredItems();
        var player = UUID.randomUUID();
        owed.add(player, "shktown:civil_aed", 2);
        owed.add(player, "shktown:civil_aed", 1);
        assertTrue(owed.owes(player));

        var first = owed.drain(player);
        assertEquals(2, first.size());
        assertEquals(3, first.stream().mapToInt(UndeliveredItems.Entry::count).sum());
        assertTrue(owed.drain(player).isEmpty(), "두 번 지급(복제)되지 않는다");
        assertFalse(owed.owes(player));
    }

    @Test
    void itemsAreKeptPerPlayer() {
        var owed = new UndeliveredItems();
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        owed.add(a, "shktown:civil_aed", 1);
        assertTrue(owed.drain(b).isEmpty());
        assertEquals(1, owed.drain(a).size());
    }

    @Test
    void invalidEntriesAreRejected() {
        var owed = new UndeliveredItems();
        assertThrows(IllegalArgumentException.class, () -> owed.add(UUID.randomUUID(), "shktown:civil_aed", 0));
        assertThrows(IllegalArgumentException.class, () -> owed.add(UUID.randomUUID(), " ", 1));
    }
}
