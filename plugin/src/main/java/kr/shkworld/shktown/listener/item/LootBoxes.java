package kr.shkworld.shktown.listener.item;

import java.util.concurrent.ThreadLocalRandom;
import kr.shkworld.shktown.config.item.LootBoxConfig;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 벌목·채광 상자와 낚시 보따리를 우클릭으로 연다. 나온 물품은 바로 가방에 넣고, 창은 무엇이 나왔는지 보여 주기만 한다. */
public final class LootBoxes implements Listener {
    private static final int CENTER = 13;

    private record Menu(Inventory[] inventory) implements InventoryHolder {
        @Override
        public Inventory getInventory() {
            return inventory[0];
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final ServiceGate gate;
    private final OpenGuard guard;
    private LootBoxConfig config;

    public LootBoxes(JavaPlugin plugin, Messages messages, ServiceGate gate, OpenGuard guard, LootBoxConfig config) {
        this.plugin = plugin;
        this.messages = messages;
        this.gate = gate;
        this.guard = guard;
        this.config = config;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void reload(LootBoxConfig next) {
        config = next;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (!event.getAction().isRightClick() || event.useItemInHand() == Event.Result.DENY || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        var id = CustomItems.id(event.getItem());
        var box = config.boxes().get(id);
        if (box == null) {
            return;
        }
        event.setCancelled(true);
        var player = event.getPlayer();
        if (guard.justOpened(player)) {
            return;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        open(player, id, box);
    }

    private void open(Player player, String id, LootBoxConfig.Box box) {
        var prizes = box.open(ThreadLocalRandom.current());
        var items = prizes.entrySet().stream().map(prize -> CustomItems.create(prize.getKey(), prize.getValue())).toArray(ItemStack[]::new);
        // 뽑은 결과와 상관없이 같은 기준으로 거절해야 자리를 채워 두고 좋은 결과만 고를 수 없다
        if (freeSlots(player) < box.draws()) {
            player.sendActionBar(messages.get("loot-box.no-space"));
            return;
        }
        var hand = player.getInventory().getItemInMainHand();
        player.getInventory().setItemInMainHand(hand.getAmount() == 1 ? null : hand.asQuantity(hand.getAmount() - 1));
        for (var item : items) {
            CustomItems.give(player, item);
        }
        guard.opened(player);
        player.saveData();
        plugin.getLogger().info("[상자] player=" + player.getUniqueId() + ", box=" + id + " → " + prizes);
        show(player, id, items);
    }

    private static int freeSlots(Player player) {
        int free = 0;
        for (var item : player.getInventory().getStorageContents()) {
            if (item == null || item.isEmpty()) {
                free++;
            }
        }
        return free;
    }

    private void show(Player player, String id, ItemStack[] items) {
        var menu = new Menu(new Inventory[1]);
        menu.inventory[0] = plugin.getServer().createInventory(menu, 27, messages.get("loot-box.title", "box", CustomItems.displayName(id)));
        int first = CENTER - (items.length - 1) / 2;
        for (int i = 0; i < items.length; i++) {
            menu.inventory[0].setItem(first + i, items[i].clone());
        }
        player.openInventory(menu.inventory[0]);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Menu) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Menu) {
            event.setCancelled(true);
        }
    }
}
