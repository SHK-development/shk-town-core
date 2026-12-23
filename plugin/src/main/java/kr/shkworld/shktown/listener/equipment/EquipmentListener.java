package kr.shkworld.shktown.listener.equipment;

import io.papermc.paper.event.entity.EntityEquipmentChangedEvent;
import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.EnumSet;

/**
 * 장비창을 거치지 않은 착용(인벤토리 클릭, 우클릭, 숫자키, 발사기, 다른 플러그인)을 바뀐 뒤에 확인한다. 경로마다 이벤트를 막는
 * 대신 결과만 보므로 새 경로가 생겨도 빠지지 않는다.
 */
public final class EquipmentListener implements Listener {
    private final JavaPlugin plugin;
    private final EquipmentService equipment;

    public EquipmentListener(JavaPlugin plugin, EquipmentService equipment) {
        this.plugin = plugin;
        this.equipment = equipment;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        equipment.join(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        equipment.quit(event.getPlayer());
    }

    @EventHandler
    public void onEquipmentChanged(EntityEquipmentChangedEvent event) {
        if (!(event.getEntity() instanceof Player player) || !player.isOnline()) {
            return;
        }
        var changed = EnumSet.noneOf(EquipSlot.class);
        for (var slot : event.getEquipmentChanges().keySet()) {
            var armor = armor(slot);
            if (armor != null) {
                changed.add(armor);
            }
        }
        if (!changed.isEmpty()) {
            equipment.check(player, changed);
        }
    }

    /** 새로 얻은 장비에 설명 줄을 붙인다. 이벤트 안에서 칸을 다시 바꾸지 않도록 다음 틱에 한다. */
    @EventHandler
    public void onSlotChange(PlayerInventorySlotChangeEvent event) {
        if (equipment.config().items().isEmpty() || !equipment.unstamped(event.getNewItemStack())) {
            return;
        }
        var player = event.getPlayer();
        int slot = event.getSlot();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                equipment.stamp(player, slot);
            }
        });
    }

    private static EquipSlot armor(EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> EquipSlot.HEAD;
            case CHEST -> EquipSlot.OUTER;
            case LEGS -> EquipSlot.LEGS;
            case FEET -> EquipSlot.FEET;
            default -> null;
        };
    }
}
