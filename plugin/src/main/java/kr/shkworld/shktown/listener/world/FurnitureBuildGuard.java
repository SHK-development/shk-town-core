package kr.shkworld.shktown.listener.world;

import net.momirealms.craftengine.bukkit.api.event.FurnitureAttemptPlaceEvent;
import net.momirealms.craftengine.bukkit.api.event.FurnitureBreakEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * 월드 보호의 CraftEngine 가구 부분. 가구는 엔티티라 블록 이벤트로 오지 않는다. 규칙은 {@link WorldBuildGuard}와 같다.
 * CraftEngine 클래스를 쓰므로 CraftEngine이 켜져 있을 때만 등록한다. 가구 우클릭(앉기 등)은 막지 않는다.
 */
public final class FurnitureBuildGuard implements Listener {
    private final WorldBuildGuard guard;

    public FurnitureBuildGuard(WorldBuildGuard guard) {
        this.guard = guard;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlace(FurnitureAttemptPlaceEvent event) {
        if (guard.denied(event.getPlayer(), event.location())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBreak(FurnitureBreakEvent event) {
        if (guard.denied(event.getPlayer(), event.location())) {
            event.setCancelled(true);
        }
    }
}
