package kr.shkworld.shktown.listener.equipment;

import java.util.List;
import java.util.stream.IntStream;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 인첸트와 개조를 시험할 옷을 무료로 주는 창 (ENCH-REQ-004). 의류 목록이 정해지면 없앤다. */
public final class TestWearMenu implements Listener {
    private static final List<String> WEAR = List.of("shktown:test_wear_head", "shktown:test_wear_outer", "shktown:test_wear_top",
            "shktown:test_wear_legs", "shktown:test_wear_feet", "shktown:test_wear_hands", "shktown:test_wear_waist",
            "shktown:test_wear_back", "shktown:test_wear_mouth");
    private static final int FIRST = 9;
    private static final int ALL = 22;

    private static final class Menu implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;

    public TestWearMenu(JavaPlugin plugin, Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void open(Player player) {
        var menu = new Menu();
        menu.inventory = plugin.getServer().createInventory(menu, 27, messages.get("test-wear.title"));
        for (int i = 0; i < WEAR.size(); i++) {
            menu.inventory.setItem(FIRST + i, GearBench.described(CustomItems.create(WEAR.get(i), 1), List.of(messages.get("test-wear.take"))));
        }
        menu.inventory.setItem(ALL, EquipmentMenu.icon("shktown:equip_blank", Material.CHEST, messages.get("test-wear.all"), List.of()));
        player.openInventory(menu.inventory);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Menu) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Menu menu)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != menu.inventory
                || !(event.isLeftClick() || event.isRightClick())) {
            return;
        }
        int slot = event.getSlot();
        List<String> picked = slot == ALL ? WEAR : IntStream.range(0, WEAR.size()).filter(i -> slot == FIRST + i).mapToObj(WEAR::get).toList();
        plugin.getServer().getScheduler().runTask(plugin, () -> give(player, picked));
    }

    private void give(Player player, List<String> ids) {
        if (!player.isOnline() || ids.isEmpty()) {
            return;
        }
        var items = ids.stream().map(id -> CustomItems.create(id, 1)).toArray(ItemStack[]::new);
        if (!CustomItems.canReceive(player, items)) {
            messages.show(player, messages.get("test-wear.no-space"));
            return;
        }
        for (var item : items) {
            CustomItems.give(player, item);
        }
    }
}
