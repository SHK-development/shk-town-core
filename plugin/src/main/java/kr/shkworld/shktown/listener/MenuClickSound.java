package kr.shkworld.shktown.listener;

import kr.shkworld.shktown.core.common.Preference;
import kr.shkworld.shktown.core.common.Preferences;
import kr.shkworld.shktown.listener.gm.GmReadOnlyView;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * 우리 상자 메뉴의 버튼을 누르면 Glyphwork 화면과 같은 클릭 소리를 낸다 (개발자 요청 2026-12-23). 버튼은 메뉴가 클릭을 취소한 칸이다.
 * 아이템을 옮기는 칸, 빈칸과 유리판(배경·상태 표시), 보기만 하는 GM 창에서는 내지 않는다. 효과음 설정을 끄면 조용하다.
 */
public final class MenuClickSound implements Listener {
    private static final String OWN_PACKAGE = "kr.shkworld.shktown.";
    private static final float VOLUME = 0.5f;

    private final Preferences preferences;

    public MenuClickSound(Preferences preferences) {
        this.preferences = preferences;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClick(InventoryClickEvent event) {
        var top = event.getView().getTopInventory();
        if (event.isCancelled() && event.getRawSlot() >= 0 && event.getRawSlot() < top.getSize() && ownMenu(top.getHolder(false))
                && button(event.getCurrentItem()) && event.getWhoClicked() instanceof Player player
                && preferences.enabled(player.getUniqueId(), Preference.SFX)) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, SoundCategory.MASTER, VOLUME, 1f);
        }
    }

    static boolean ownMenu(InventoryHolder holder) {
        return holder != null && !(holder instanceof GmReadOnlyView.Holder)
                && holder.getClass().getName().startsWith(OWN_PACKAGE);
    }

    private static boolean button(ItemStack item) {
        return item != null && !item.isEmpty() && !item.getType().name().endsWith("GLASS_PANE");
    }
}
