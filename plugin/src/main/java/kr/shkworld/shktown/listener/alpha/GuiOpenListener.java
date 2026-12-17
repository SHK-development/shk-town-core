package kr.shkworld.shktown.listener.alpha;

import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 프로젝트 인벤토리 GUI를 열면 {@code gui_open}으로 기록한다 (alpha-data.md ADATA-REQ-003). 메뉴마다 고치지 않고 한 곳에서 본다:
 * 이 플러그인의 클래스가 만든 {@code InventoryHolder}만 대상이고(바닐라 상자 등 외부 인벤토리는 제외), GUI ID는 그 홀더를
 * 가진 최상위 클래스 이름이다 (예: {@code WorkbenchMenu}). 클래스 이름을 바꾸면 ID도 바뀌므로 분석 때 함께 본다.
 * Glyphwork 대화상자 메뉴는 인벤토리가 아니라서 {@code /shkui open}에서 따로 기록한다.
 */
public final class GuiOpenListener implements Listener {
    static final String KIND = "gui_open";

    private final ClassLoader pluginLoader;
    private final PlayEvents events;

    public GuiOpenListener(JavaPlugin plugin, PlayEvents events) {
        this.pluginLoader = plugin.getClass().getClassLoader();
        this.events = events;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        // 스냅샷을 만들지 않는다: 바닐라 블록 컨테이너의 홀더를 읽을 때 상태 복사가 일어나지 않게
        var holder = event.getInventory().getHolder(false);
        if (holder != null && holder.getClass().getClassLoader() == pluginLoader) {
            events.record(player, KIND, guiId(holder.getClass()));
        }
    }

    /** 최상위 클래스의 이름 (중첩 클래스 {@code PersonalVault$Session}이면 {@code PersonalVault}). */
    static String guiId(Class<?> holderClass) {
        var top = holderClass;
        while (top.getEnclosingClass() != null) {
            top = top.getEnclosingClass();
        }
        return top.getSimpleName();
    }
}
