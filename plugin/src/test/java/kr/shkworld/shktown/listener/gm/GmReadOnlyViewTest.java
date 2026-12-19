package kr.shkworld.shktown.listener.gm;

import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GM 보관함 화면은 읽기 전용이다: 클릭과 드래그는 모두 취소되고, 칸 수는 내용을 다 담는다. */
class GmReadOnlyViewTest {
    private final GmReadOnlyView view = new GmReadOnlyView(null, null, null, null, null, null);

    private static Inventory inventory(Object holder) {
        return (Inventory) Proxy.newProxyInstance(Inventory.class.getClassLoader(), new Class<?>[]{Inventory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHolder" -> holder;
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static InventoryView viewOf(Inventory top) {
        return (InventoryView) Proxy.newProxyInstance(InventoryView.class.getClassLoader(),
                new Class<?>[]{InventoryView.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getTopInventory" -> top;
                    case "convertSlot" -> args[0];
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static InventoryClickEvent click(Inventory top) {
        return new InventoryClickEvent(viewOf(top), InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT,
                InventoryAction.PICKUP_ALL);
    }

    @Test
    void clickOnGmViewIsCancelled() {
        var event = click(inventory(new GmReadOnlyView.Holder()));

        view.onClick(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void clickOnOtherInventoryIsLeftAlone() {
        var event = click(inventory(null));

        view.onClick(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void onlyGmHolderIsReadOnly() {
        assertTrue(GmReadOnlyView.readOnly(inventory(new GmReadOnlyView.Holder())));
        assertFalse(GmReadOnlyView.readOnly(inventory(null)));
        assertFalse(GmReadOnlyView.readOnly(null));
    }

    @Test
    void sizeKeepsDeclaredSizeAndFitsLastItem() {
        var empty = new ItemStack[54];
        assertEquals(9, GmReadOnlyView.sizeFor(0, empty));
        assertEquals(27, GmReadOnlyView.sizeFor(27, empty));
        assertEquals(54, GmReadOnlyView.sizeFor(99, empty));
    }
}
