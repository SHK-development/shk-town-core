package kr.shkworld.shktown.integration.placeholder;

import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 구매 가능 표지 캐시의 가방 상태 요약: 빈 칸 수가 바뀌면 값이 바뀐다 (가방을 비우면 즉시 다시 계산). */
class ShopPlaceholdersBagTest {
    @Test
    void emptySlotCountIsPartOfTheBagState() {
        assertEquals(36L << 32, BagState.of(new ItemStack[36]));
        assertEquals(0L, BagState.of(new ItemStack[0]));
        assertEquals(35L << 32, BagState.of(new ItemStack[35]));
    }
}
