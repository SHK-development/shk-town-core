package kr.shkworld.shktown.listener.civil;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.inventory.ItemStack;

import java.util.Collection;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 기절한 동안 도난품을 버리거나 다른 보관함으로 옮겨 압수를 피하지 못하게 한다 (CIVIL-REQ-032). 압수하는 도난품만 막고 다른 아이템은
 * 그대로 둔다. 무방비이거나 체포된 동안에는 {@link RestraintListener}가 모든 물건을 막는다.
 */
public final class StolenGoodsGuard implements Listener {
    private final Predicate<UUID> fainted;
    private final Supplier<? extends Collection<String>> stolen;
    private final Messages messages;

    /** @param stolen 체포할 때 없애는 도난품 (police.tools.handcuff.confiscate) */
    public StolenGoodsGuard(Predicate<UUID> fainted, Supplier<? extends Collection<String>> stolen, Messages messages) {
        this.fainted = fainted;
        this.stolen = stolen;
        this.messages = messages;
    }

    /** 기절하는 순간 열려 있던 보관함이나 상점 창을 닫는다. 도난품이 없으면 그대로 둔다. */
    public void downed(Player player) {
        var top = player.getOpenInventory().getTopInventory().getType();
        if (fainted.test(player.getUniqueId()) && top != InventoryType.CRAFTING && top != InventoryType.CREATIVE && carries(player)) {
            player.closeInventory();
        }
    }

    /** 기절한 동안 넘기지 못하는 도난품인가. */
    public boolean keeps(Player player, ItemStack item) {
        return fainted.test(player.getUniqueId()) && stolen(item);
    }

    private boolean carries(Player player) {
        return stolen(player.getOpenInventory().getCursor())
                || stolen.get().stream().anyMatch(id -> CustomItems.count(player, id) > 0);
    }

    /** 체포할 때 없애는 도난품인가. */
    public boolean stolen(ItemStack item) {
        return item != null && !item.isEmpty() && stolen.get().contains(CustomItems.id(item));
    }

    private void tell(Player player) {
        player.sendActionBar(messages.get("civil.tools.stolen-kept"));
    }

    /** 가방에 되돌릴 자리가 없는 물건은 {@link kr.shkworld.shktown.listener.item.ItemSafetyListener}가 가방의 일반 물건과 바꿔 넣는다. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        var player = event.getPlayer();
        if (keeps(player, event.getItemDrop().getItemStack())) {
            event.setCancelled(true);
            tell(player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !fainted.test(player.getUniqueId())) {
            return;
        }
        var inventory = player.getInventory();
        if (stolen(event.getCurrentItem()) || stolen(event.getCursor())
                || event.getClick() == ClickType.NUMBER_KEY && stolen(inventory.getItem(event.getHotbarButton()))
                || event.getClick() == ClickType.SWAP_OFFHAND && stolen(inventory.getItemInOffHand())) {
            event.setCancelled(true);
            tell(player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && fainted.test(player.getUniqueId()) && stolen(event.getOldCursor())) {
            event.setCancelled(true);
            tell(player);
        }
    }
}
