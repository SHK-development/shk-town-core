package kr.shkworld.shktown.listener.equipment;

import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.function.Predicate;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseArmorEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 유저끼리 싸우는 동안에는 옷을 갈아입을 수 없다: 장비창을 열지 못하고, 열려 있던 창은 닫고, 갑옷 칸도 바꾸지 못한다. 죽거나 퇴근해서
 * 벗겨지는 처리는 클릭이 아니라 막히지 않는다.
 */
public final class CombatGear implements Listener {
    /** 소지품 화면의 갑옷 칸. */
    private static final int FIRST_ARMOR = 5;
    private static final int LAST_ARMOR = 8;

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Predicate<Player> fighting;

    public CombatGear(JavaPlugin plugin, Messages messages, Predicate<Player> fighting) {
        this.plugin = plugin;
        this.messages = messages;
        this.fighting = fighting;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** 전투 중이면 알리고 true. */
    public boolean refuses(Player player) {
        if (!fighting.test(player)) {
            return false;
        }
        var text = messages.get("equipment-combat.refused");
        player.sendActionBar(text);
        if (player.getOpenInventory().getTopInventory().getType() != InventoryType.CRAFTING) {
            messages.show(player, text); // 폰이나 메뉴를 보고 있으면 그 창의 제목으로 보인다
        }
        return true;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        var victim = event.getEntity() instanceof Player player ? player : null;
        var attacker = event.getDamageSource().getCausingEntity() instanceof Player player ? player : null;
        if (victim != null && attacker != null && !victim.equals(attacker)) {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                close(victim);
                close(attacker);
            });
        }
    }

    private void close(Player player) {
        var holder = player.getOpenInventory().getTopInventory().getHolder(false);
        if ((EquipmentMenu.owns(holder) || LookMenu.owns(holder)) && fighting.test(player)) {
            player.closeInventory();
            player.sendActionBar(messages.get("equipment-combat.refused"));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && event.getView().getType() == InventoryType.CRAFTING
                && (event.getSlotType() == InventoryType.SlotType.ARMOR || event.isShiftClick() && wearable(event.getCurrentItem()))
                && refuses(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && event.getView().getType() == InventoryType.CRAFTING
                && event.getRawSlots().stream().anyMatch(slot -> slot >= FIRST_ARMOR && slot <= LAST_ARMOR) && refuses(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction().isRightClick() && wearable(event.getItem()) && refuses(event.getPlayer())) {
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDispense(BlockDispenseArmorEvent event) {
        if (event.getTargetEntity() instanceof Player player && fighting.test(player)) {
            event.setCancelled(true);
        }
    }

    private static boolean wearable(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return false;
        }
        var equippable = item.getData(DataComponentTypes.EQUIPPABLE);
        return equippable != null && equippable.slot().isArmor();
    }
}
