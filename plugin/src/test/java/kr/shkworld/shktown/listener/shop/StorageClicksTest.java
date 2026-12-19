package kr.shkworld.shktown.listener.shop;

import org.bukkit.event.inventory.ClickType;
import org.junit.jupiter.api.Test;

import static kr.shkworld.shktown.listener.shop.StorageClicks.Action.IGNORE;
import static kr.shkworld.shktown.listener.shop.StorageClicks.Action.RETURN_CLICKED;
import static kr.shkworld.shktown.listener.shop.StorageClicks.Action.RETURN_CURSOR;
import static kr.shkworld.shktown.listener.shop.StorageClicks.Action.TAKE_ONE;
import static kr.shkworld.shktown.listener.shop.StorageClicks.Action.TAKE_STACK;
import static kr.shkworld.shktown.listener.shop.StorageClicks.decide;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 창고 화면 클릭 해석 (MEDICAL-REQ-013·014). 화면의 모든 클릭은 취소되므로 여기서 허용한 동작만 일어난다. 반환은 허용된 창고에서만,
 * 인벤토리 Shift+클릭과 커서 클릭 두 경로만 있고 그 밖의 키(숫자키·더블클릭·드롭 등)는 아무 일도 하지 않는다.
 */
class StorageClicksTest {
    @Test
    void stockSlotClicksTakeOneOrAStack() {
        assertEquals(TAKE_ONE, decide(true, true, ClickType.LEFT, false, true, true));
        assertEquals(TAKE_STACK, decide(true, true, ClickType.SHIFT_LEFT, false, true, false));
        assertEquals(IGNORE, decide(true, true, ClickType.RIGHT, false, true, true));
        assertEquals(IGNORE, decide(true, false, ClickType.LEFT, false, false, true), "재고 칸이 아닌 빈 칸");
    }

    @Test
    void returnsOnlyWorkWhenTheWarehouseAllowsThem() {
        assertEquals(RETURN_CLICKED, decide(false, false, ClickType.SHIFT_LEFT, false, true, true));
        assertEquals(IGNORE, decide(false, false, ClickType.SHIFT_LEFT, false, true, false), "시청 창고는 반환 없음");
        assertEquals(RETURN_CURSOR, decide(true, true, ClickType.LEFT, true, false, true));
        assertEquals(IGNORE, decide(true, true, ClickType.LEFT, true, false, false), "반환 불가 창고에서 커서 물품은 아무 일도 없다");
    }

    @Test
    void otherClickKindsNeverMoveItems() {
        for (var click : new ClickType[] {ClickType.NUMBER_KEY, ClickType.DOUBLE_CLICK, ClickType.DROP,
                ClickType.CONTROL_DROP, ClickType.MIDDLE, ClickType.SWAP_OFFHAND, ClickType.SHIFT_RIGHT}) {
            assertEquals(IGNORE, decide(false, false, click, false, true, true), click + " 아래 창");
            assertEquals(IGNORE, decide(true, true, click, false, true, true), click + " 재고 칸");
            assertEquals(IGNORE, decide(true, true, click, true, true, true), click + " 커서 물품");
        }
    }

    /**
     * L4 D9: 재고 칸에 물품 그림이 올라가도 그 칸을 누르면 꺼내기만 일어난다. 반환은 커서에 든 물품이나 아래 창 칸에서만
     * 판정하므로, 칸의 그림이 무엇이든 반환 대상으로 잡히지 않는다.
     */
    @Test
    void aStockSlotPictureIsNeverTreatedAsAReturn() {
        for (var click : ClickType.values()) {
            var action = decide(true, true, click, false, true, true);
            assertTrue(action != RETURN_CLICKED && action != RETURN_CURSOR, click + " 재고 칸 → " + action);
        }
    }

    @Test
    void anEmptyInventorySlotDoesNothing() {
        assertEquals(IGNORE, decide(false, false, ClickType.SHIFT_LEFT, false, false, true));
    }
}
