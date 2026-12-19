package kr.shkworld.shktown.listener.alpha;

import com.extendedclip.deluxemenus.menu.MenuHolder;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GUI ID와 명령 이름 추출 (ADATA-REQ-003·005): 인자는 남기지 않는다. */
class AlphaListenersTest {
    static final class Inner {
        static final class Holder {}
    }

    @Test
    void guiIdIsTheOutermostClassName() {
        assertEquals("AlphaListenersTest", GuiOpenListener.guiId(Inner.Holder.class), "중첩 홀더는 최상위 클래스 이름");
        assertEquals("AlphaListenersTest", GuiOpenListener.guiId(Inner.class));
        assertEquals("String", GuiOpenListener.guiId(String.class));
    }

    /** DeluxeMenus 홀더는 클래스 이름으로 알아보고 메뉴 이름을 {@code dm:} 접두사로 기록한다. */
    @Test
    void deluxeMenusHolderIsRecordedByMenuName() {
        var listener = new GuiOpenListener((ClassLoader) null, null);
        assertEquals("dm:shk_job_board", listener.deluxeMenuId(new MenuHolder("shk_job_board")).orElseThrow());
        assertEquals("dm:shk_atm", listener.deluxeMenuId(new MenuHolder("shk_atm")).orElseThrow(), "두 번째 홀더도 같은 메서드로 읽는다");
        assertTrue(listener.deluxeMenuId(new MenuHolder("  ")).isEmpty(), "이름이 비면 기록하지 않는다");
        assertTrue(listener.deluxeMenuId(new MenuHolder(null)).isEmpty());
        assertTrue(listener.deluxeMenuId(new MenuHolder("essentials_warps")).isEmpty(),
                "shk_ 규칙 밖의 DeluxeMenus 메뉴는 프로젝트 GUI가 아니다 (ADATA-REQ-003)");
    }

    @Test
    void otherForeignHoldersAreIgnored() {
        var listener = new GuiOpenListener((ClassLoader) null, null);
        InventoryHolder chest = new InventoryHolder() {
            @Override
            public Inventory getInventory() {
                return null;
            }
        };
        assertTrue(listener.deluxeMenuId(chest).isEmpty(), "DeluxeMenus가 아닌 외부 홀더는 기록하지 않는다");
    }

    @Test
    void commandLabelDropsSlashArgumentsAndCase() {
        assertEquals("알바", CommandUseListener.label("/알바 퇴근"));
        assertEquals("shkjob", CommandUseListener.label("/SHKJob start seat-1 someone"));
        assertEquals("pay", CommandUseListener.label("/pay"));
        assertEquals("", CommandUseListener.label("/"));
        assertEquals("", CommandUseListener.label("/ x"));
    }
}
