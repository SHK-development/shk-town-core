package kr.shkworld.shktown.listener.shop;

import org.bukkit.event.inventory.ClickType;

/**
 * 기관 창고 화면(위쪽 창)과 플레이어 인벤토리(아래쪽 창)의 클릭을 창고 동작으로 해석한다. 화면의 모든 클릭은 취소되고 (표시용 아이콘),
 * 아래 동작만 직접 처리하므로 바닐라의 아이템 이동이 창고 화면 안으로 들어가는 길이 없다.
 * <ul>
 *   <li>재고 칸: 클릭 1개, Shift+클릭 정해진 수량 꺼내기.</li>
 *   <li>반환(허용된 창고만): 아래쪽 인벤토리에서 Shift+클릭하거나, 커서에 든 물품을 위쪽 창 아무 칸에 클릭한다.</li>
 * </ul>
 */
final class StorageClicks {
    enum Action { IGNORE, TAKE_ONE, TAKE_STACK, RETURN_CURSOR, RETURN_CLICKED }

    private StorageClicks() {}

    /**
     * @param topClicked   위쪽(창고) 창을 눌렀는가
     * @param stockSlot    누른 칸이 재고 칸인가 (위쪽 창일 때)
     * @param hasCursor    커서에 물품이 있는가
     * @param hasClicked   누른 칸에 물품이 있는가
     * @param allowReturn  이 창고가 반환을 받는가
     */
    static Action decide(boolean topClicked, boolean stockSlot, ClickType click, boolean hasCursor, boolean hasClicked,
                         boolean allowReturn) {
        if (topClicked) {
            if (hasCursor) {
                return allowReturn && (click == ClickType.LEFT || click == ClickType.RIGHT)
                        ? Action.RETURN_CURSOR : Action.IGNORE;
            }
            if (!stockSlot) {
                return Action.IGNORE;
            }
            return switch (click) {
                case LEFT -> Action.TAKE_ONE;
                case SHIFT_LEFT -> Action.TAKE_STACK;
                default -> Action.IGNORE;
            };
        }
        return allowReturn && click == ClickType.SHIFT_LEFT && hasClicked ? Action.RETURN_CLICKED : Action.IGNORE;
    }
}
