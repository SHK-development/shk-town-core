package kr.shkworld.shktown.integration.customfishing;

import java.util.List;
import java.util.function.Supplier;
import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.core.location.Zone;
import kr.shkworld.shktown.message.Messages;
import net.momirealms.customfishing.api.event.FishingResultEvent;
import net.momirealms.customfishing.api.event.RodCastEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 낚시 모듈이 켜지기 전·실패했을 때 CustomFishing 보상이 우회 지급되지 않게 막는다 (FISHING-REQ-012). 모듈과 독립적으로
 * Core 시작 초기에 등록하며 기본은 비활성(fail-closed)이다. 모듈 초기화가 모두 성공한 뒤에만 {@link #activate()}된다.
 * Core 전체가 꺼진 경우는 다루지 않는다 (OPERATIONS-DEC-003).
 *
 * <p>낚시터(locations.yml의 {@value #ZONE_KIND} 구역) 밖에서 던지는 것도 여기서 막는다 (FISHING-REQ-016). 던지는 사람이 선 자리를 본다.
 */
public final class FishingGuard implements Listener {
    private static final String ZONE_KIND = "fishing";

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<List<Zone>> grounds;
    private volatile boolean active;
    /** 등록한 낚시터가 없다고 콘솔에 알렸다. */
    private boolean told;

    private FishingGuard(JavaPlugin plugin, Messages messages, Supplier<List<Zone>> grounds) {
        this.plugin = plugin;
        this.messages = messages;
        this.grounds = grounds;
    }

    public static FishingGuard register(JavaPlugin plugin, Messages messages, Locations locations) {
        var guard = new FishingGuard(plugin, messages, () -> locations.registry().zones(ZONE_KIND));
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
            refuse(event, "living.fishing.guard-inactive");
        } else if (!onGround(event.getPlayer())) {
            refuse(event, "living.fishing.outside");
        }
    }

    private void refuse(RodCastEvent event, String key) {
        event.setCancelled(true);
        // RodCastEvent만 취소하면 CustomFishing이 손을 떼고 바닐라 낚시가 진행된다 (fishing.md 2.3).
        event.getBukkitPlayerFishEvent().setCancelled(true);
        event.getPlayer().sendActionBar(messages.get(key));
    }

    /** 낚시터를 하나도 등록하지 않았으면 어디서나 던질 수 있다. */
    private boolean onGround(Player player) {
        var zones = grounds.get();
        if (zones.isEmpty()) {
            if (!told) {
                told = true;
                plugin.getLogger().warning("등록한 낚시터가 없어 어디서나 낚시할 수 있습니다. 두 모서리를 찍고 /shkmap setzone fishing_area_1 "
                        + ZONE_KIND + " <사유>로 등록하세요.");
            }
            return true;
        }
        var at = player.getLocation();
        return zones.stream().anyMatch(zone -> zone.contains(at.getWorld().getName(), at.getBlockX(), at.getBlockY(), at.getBlockZ()));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onResult(FishingResultEvent event) {
        if (!active && event.getResult() == FishingResultEvent.Result.SUCCESS) {
            event.setCancelled(true);
        }
    }
}
