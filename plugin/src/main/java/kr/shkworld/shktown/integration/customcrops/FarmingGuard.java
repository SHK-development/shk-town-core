package kr.shkworld.shktown.integration.customcrops;

import kr.shkworld.shktown.message.Messages;
import net.momirealms.customcrops.api.event.BoneMealUseEvent;
import net.momirealms.customcrops.api.event.CropBreakEvent;
import net.momirealms.customcrops.api.event.CropPlantEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 농사가 켜지기 전·실패했을 때 CustomCrops 심기·수확·뼛가루를 막는다 (FARMING-REQ-012, 낚시 FishingGuard와 같은 원칙).
 * Core 시작 초기에 등록하며 기본은 비활성(fail-closed)이다. 농사 초기화가 모두 성공한 뒤에만 {@link #activate()}된다.
 */
public final class FarmingGuard implements Listener {
    private final Messages messages;
    private volatile boolean active;

    private FarmingGuard(Messages messages) {
        this.messages = messages;
    }

    public static FarmingGuard register(JavaPlugin plugin, Messages messages) {
        var guard = new FarmingGuard(messages);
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
    public void onPlant(CropPlantEvent event) {
        if (!active) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("living.farming.guard-inactive"));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(CropBreakEvent event) {
        if (!active) {
            event.setCancelled(true);
            if (event.entityBreaker() instanceof Player player) {
                player.sendActionBar(messages.get("living.farming.guard-inactive"));
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBoneMeal(BoneMealUseEvent event) {
        if (!active) {
            event.setCancelled(true);
        }
    }
}
