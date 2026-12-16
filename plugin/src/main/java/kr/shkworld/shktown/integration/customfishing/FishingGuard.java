package kr.shkworld.shktown.integration.customfishing;

import kr.shkworld.shktown.message.Messages;
import net.momirealms.customfishing.api.event.FishingResultEvent;
import net.momirealms.customfishing.api.event.RodCastEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 낚시 모듈이 켜지기 전·실패했을 때 CustomFishing 보상이 우회 지급되지 않게 막는다 (FISHING-REQ-012). 모듈과 독립적으로
 * Core 시작 초기에 등록하며 기본은 비활성(fail-closed)이다. 모듈 초기화가 모두 성공한 뒤에만 {@link #activate()}된다.
 * Core 전체가 꺼진 경우는 다루지 않는다 (OPERATIONS-DEC-003).
 */
public final class FishingGuard implements Listener {
    private final Messages messages;
    private volatile boolean active;

    private FishingGuard(Messages messages) {
        this.messages = messages;
    }

    public static FishingGuard register(JavaPlugin plugin, Messages messages) {
        var guard = new FishingGuard(messages);
        plugin.getServer().getPluginManager().registerEvents(guard, plugin);
        return guard;
    }

    public void activate() {
        active = true;
    }

    public boolean active() {
        return active;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCast(RodCastEvent event) {
        if (!active) {
            event.setCancelled(true);
            // RodCastEvent만 취소하면 CustomFishing이 손을 떼고 바닐라 낚시가 진행된다 (fishing.md 2.3).
            event.getBukkitPlayerFishEvent().setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("living.fishing.guard-inactive"));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onResult(FishingResultEvent event) {
        if (!active && event.getResult() == FishingResultEvent.Result.SUCCESS) {
            event.setCancelled(true);
        }
    }
}
