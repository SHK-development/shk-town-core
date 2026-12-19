package kr.shkworld.shktown.listener.alpha;

import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.util.Optional;

/**
 * 프로젝트 GUI를 열면 {@code gui_open}으로 기록한다 (alpha-data.md ADATA-REQ-003). 메뉴마다 고치지 않고 한 곳에서 본다.
 * <ul>
 *   <li>이 플러그인의 클래스가 만든 {@code InventoryHolder}: GUI ID는 그 홀더를 가진 최상위 클래스 이름이다
 *       (예: {@code WorkbenchMenu}). 바닐라 상자 등 외부 인벤토리는 제외한다. 클래스 이름을 바꾸면 ID도 바뀌므로 분석 때 함께 본다.</li>
 *   <li>DeluxeMenus 메뉴(NPC의 {@code dm open}·{@code /dm open}으로 열리는 shk_* 메뉴): GUI ID는 {@code dm:<메뉴 이름>}이다.
 *       DeluxeMenus는 컴파일 의존성이 아니라서 홀더의 {@code getMenuName()}을 리플렉션으로 읽는다. 읽지 못하면 기록하지 않는다.</li>
 * </ul>
 * Glyphwork 대화상자 메뉴는 인벤토리가 아니라서 {@code /shkui open}에서 따로 기록한다.
 */
public final class GuiOpenListener implements Listener {
    static final String KIND = "gui_open";
    static final String DELUXE_HOLDER = "com.extendedclip.deluxemenus.menu.MenuHolder";
    static final String DELUXE_PREFIX = "dm:";

    private final ClassLoader pluginLoader;
    private final PlayEvents events;
    /** DeluxeMenus 홀더의 getMenuName (처음 만나는 홀더 클래스에서 한 번 찾는다). 메인 스레드에서만 쓴다. */
    private Method deluxeMenuName;

    public GuiOpenListener(JavaPlugin plugin, PlayEvents events) {
        this(plugin.getClass().getClassLoader(), events);
    }

    GuiOpenListener(ClassLoader pluginLoader, PlayEvents events) {
        this.pluginLoader = pluginLoader;
        this.events = events;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        // 스냅샷을 만들지 않는다: 바닐라 블록 컨테이너의 홀더를 읽을 때 상태 복사가 일어나지 않게
        var holder = event.getInventory().getHolder(false);
        if (holder == null) {
            return;
        }
        if (holder.getClass().getClassLoader() == pluginLoader) {
            events.record(player, KIND, guiId(holder.getClass()));
        } else {
            deluxeMenuId(holder).ifPresent(id -> events.record(player, KIND, id));
        }
    }

    /** DeluxeMenus 홀더이면 {@code dm:<메뉴 이름>}. 다른 홀더이거나 이름을 읽지 못하면 비어 있다. */
    Optional<String> deluxeMenuId(InventoryHolder holder) {
        if (!DELUXE_HOLDER.equals(holder.getClass().getName())) {
            return Optional.empty();
        }
        try {
            if (deluxeMenuName == null) {
                deluxeMenuName = holder.getClass().getMethod("getMenuName");
            }
            return Optional.ofNullable(deluxeMenuName.invoke(holder)).map(Object::toString)
                    .filter(name -> !name.isBlank()).map(name -> DELUXE_PREFIX + name);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return Optional.empty(); // DeluxeMenus가 바뀌어 이름을 읽을 수 없다: 기록만 건너뛴다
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
