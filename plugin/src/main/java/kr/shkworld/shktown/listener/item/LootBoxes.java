package kr.shkworld.shktown.listener.item;

import java.util.concurrent.ThreadLocalRandom;
import kr.shkworld.shktown.config.item.LootBoxConfig;
import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.bank.LedgerHook;
import net.kyori.adventure.text.format.TextDecoration;
import net.milkbowl.vault.economy.Economy;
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

/**
 * 벌목·채광·낚시 상자를 우클릭으로 연다 (life-box.md). 나온 물품은 바로 가방에, 돈은 바로 소지금에 넣고, 창은 무엇이
 * 나왔는지 보여 주기만 한다.
 */
public final class LootBoxes implements Listener {
    private static final int CENTER = 13;
    /** 돈이 나왔을 때 창에 보여 주는 그림. 유저에게 주지 않는다. */
    private static final String MONEY_ICON = "shktown:loot_box_money";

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
        // 뽑은 결과와 상관없이 같은 기준으로 거절해야 자리를 채워 두고 좋은 결과만 고를 수 없다
        if (freeSlots(player) < box.slots(item -> CustomItems.create(item, 1).getMaxStackSize())) {
            player.sendActionBar(messages.get("loot-box.no-space"));
            return;
        }
        var prize = box.table().roll(ThreadLocalRandom.current());
        var shown = prize.item() == null ? moneyIcon(prize.money()) : CustomItems.create(prize.item(), prize.amount());
        // 돈은 입금된 뒤에만 상자를 쓴다 (D-005 F: 물품이 사라지는 쪽보다 남는 쪽)
        if (prize.item() == null && !deposit(player, id, prize.money())) {
            player.sendActionBar(messages.get("loot-box.failed"));
            return;
        }
        var hand = player.getInventory().getItemInMainHand();
        player.getInventory().setItemInMainHand(hand.getAmount() == 1 ? null : hand.asQuantity(hand.getAmount() - 1));
        if (prize.item() != null) {
            CustomItems.give(player, shown);
        }
        guard.opened(player);
        player.saveData();
        plugin.getLogger().info("[상자] player=" + player.getUniqueId() + ", box=" + id + " → "
                + (prize.item() == null ? prize.money() + "원" : prize.item() + " x" + prize.amount()));
        show(player, id, shown);
    }

    private boolean deposit(Player player, String box, long money) {
        var economy = plugin.getServer().getServicesManager().load(Economy.class);
        if (economy == null) {
            return false;
        }
        return LedgerHook.of(plugin).move(player.getUniqueId(), LedgerKind.LOOT_BOX, money, null, CustomItems.displayName(box), () -> {
            var response = economy.depositPlayer(player, money);
            if (!response.transactionSuccess()) {
                plugin.getLogger().warning("[상자] 입금 실패, 상자는 그대로: player=" + player.getUniqueId() + ", box=" + box
                        + ", money=" + money + ", " + response.errorMessage);
            }
            return response.transactionSuccess();
        });
    }

    private ItemStack moneyIcon(long money) {
        var icon = CustomItems.create(MONEY_ICON, 1);
        icon.editMeta(meta -> meta.displayName(messages.get("loot-box.money", "money", Won.format(money))
                .decoration(TextDecoration.ITALIC, false)));
        return icon;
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

    private void show(Player player, String id, ItemStack prize) {
        var menu = new Menu(new Inventory[1]);
        menu.inventory[0] = plugin.getServer().createInventory(menu, 27, messages.get("loot-box.title", "box", CustomItems.displayName(id)));
        menu.inventory[0].setItem(CENTER, prize.clone());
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
