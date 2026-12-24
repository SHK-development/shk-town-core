package kr.shkworld.shktown.listener.item;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import kr.shkworld.shktown.config.item.LootBoxConfig;
import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.bank.LedgerHook;
import kr.shkworld.shktown.service.item.Untradable;
import net.kyori.adventure.text.format.TextDecoration;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.NamespacedKey;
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
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 벌목·채광·낚시 상자를 우클릭으로 연다 (life-box.md). 나온 것은 바로 가방에 넣고, 창은 무엇이 나왔는지 보여 주기만 한다:
 * 그 상자에서 나올 수 있는 것이 흐르다가 뽑힌 것에서 멈춘다. 지급이 먼저라 창을 닫거나 접속이 끊겨도 잃는 것이 없다.
 * 돈은 거래할 수 없는 현금 아이템으로 나오고, 우클릭하면 적힌 금액이 소지금으로 들어간다 (개발자 결정 2026-12-24).
 */
public final class LootBoxes implements Listener {
    private static final int CENTER = 13;
    /** 돌림판이 흐르는 칸: {@link #CENTER}의 왼쪽과 오른쪽 */
    private static final int REEL_FROM = 10;
    private static final int REEL_TO = 16;
    /** 한 칸 흐를 때마다 기다리는 틱. 점점 느려지며 모두 더하면 2.6초다. */
    private static final int[] REEL_STEPS = {1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 4, 5, 6, 7, 10};
    /** 현금 아이템. 금액은 {@link #CASH}에 적는다. */
    private static final String CASH_ITEM = "shktown:loot_box_money";
    private static final NamespacedKey CASH = new NamespacedKey("shktown", "loot_cash");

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
        if (CASH_ITEM.equals(id)) {
            event.setCancelled(true);
            takeCash(event.getPlayer(), event.getItem());
            return;
        }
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
        var shown = picture(prize);
        useOne(player);
        CustomItems.give(player, shown);
        guard.opened(player);
        player.saveData();
        plugin.getLogger().info("[상자] player=" + player.getUniqueId() + ", box=" + id + " → "
                + (prize.item() == null ? prize.money() + "원" : prize.item() + " x" + prize.amount()));
        show(player, id, box, shown);
    }

    private static void useOne(Player player) {
        var hand = player.getInventory().getItemInMainHand();
        player.getInventory().setItemInMainHand(hand.getAmount() == 1 ? null : hand.asQuantity(hand.getAmount() - 1));
    }

    /** 손에 든 현금 한 장을 소지금으로 바꾼다. 입금된 뒤에만 없앤다 (D-005 F: 물품이 사라지는 쪽보다 남는 쪽). */
    private void takeCash(Player player, ItemStack held) {
        var money = held.getPersistentDataContainer().get(CASH, PersistentDataType.LONG);
        if (money == null || money <= 0) {
            return; // 상자에서 나온 것이 아니다
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        if (!deposit(player, CASH_ITEM, money)) {
            player.sendActionBar(messages.get("loot-box.cash-failed"));
            return;
        }
        useOne(player);
        player.saveData();
        plugin.getLogger().info("[상자] player=" + player.getUniqueId() + ", 현금 " + money + "원 사용");
        var economy = plugin.getServer().getServicesManager().load(Economy.class);
        player.sendActionBar(messages.get("loot-box.cash-taken", "money", Won.format(money), "balance",
                Won.format((long) Math.floor(economy.getBalance(player)))));
    }

    private boolean deposit(Player player, String box, long money) {
        var economy = plugin.getServer().getServicesManager().load(Economy.class);
        if (economy == null) {
            return false;
        }
        return LedgerHook.of(plugin).move(player.getUniqueId(), LedgerKind.LOOT_BOX, money, null, CustomItems.displayName(box), () -> {
            var response = economy.depositPlayer(player, money);
            if (!response.transactionSuccess()) {
                plugin.getLogger().warning("[상자] 입금 실패, 현금은 그대로: player=" + player.getUniqueId() + ", money=" + money + ", " + response.errorMessage);
            }
            return response.transactionSuccess();
        });
    }

    private ItemStack cash(long money) {
        var cash = CustomItems.create(CASH_ITEM, 1);
        cash.editMeta(meta -> {
            meta.getPersistentDataContainer().set(CASH, PersistentDataType.LONG, money);
            meta.displayName(messages.get("loot-box.cash-name", "money", Won.format(money)).decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(messages.get("loot-box.cash-use").decoration(TextDecoration.ITALIC, false)));
        });
        return Untradable.mark(cash);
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

    private void show(Player player, String id, LootBoxConfig.Box box, ItemStack prize) {
        var menu = new Menu(new Inventory[1]);
        menu.inventory[0] = plugin.getServer().createInventory(menu, 27, messages.get("loot-box.title", "box", CustomItems.displayName(id)));
        var strip = new ArrayList<ItemStack>();
        for (int i = 0; i <= REEL_STEPS.length - 1 + REEL_TO - REEL_FROM; i++) {
            strip.add(picture(box.table().roll(ThreadLocalRandom.current())));
        }
        strip.set(REEL_STEPS.length - 1 + CENTER - REEL_FROM, prize.clone());
        draw(menu.inventory[0], strip, 0);
        player.openInventory(menu.inventory[0]);
        spin(player, menu, strip, 0);
    }

    /** 지나가는 그림도 실제 확률로 뽑는다: 귀한 물품이 실제보다 자주 스쳐 가지 않는다. */
    private ItemStack picture(LootBoxConfig.Prize prize) {
        return prize.item() == null ? cash(prize.money()) : CustomItems.create(prize.item(), prize.amount());
    }

    private static void draw(Inventory inventory, List<ItemStack> strip, int step) {
        for (int slot = REEL_FROM; slot <= REEL_TO; slot++) {
            inventory.setItem(slot, strip.get(step + slot - REEL_FROM));
        }
    }

    /** 다음 칸으로 흐르고, 마지막에는 뽑힌 것만 남긴다. 창을 닫으면 멈춘다. */
    private void spin(Player player, Menu menu, List<ItemStack> strip, int step) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            var inventory = menu.inventory[0];
            if (player.getOpenInventory().getTopInventory().getHolder(false) != menu) {
                return;
            }
            if (step + 1 < REEL_STEPS.length) {
                draw(inventory, strip, step + 1);
                spin(player, menu, strip, step + 1);
                return;
            }
            for (int slot = REEL_FROM; slot <= REEL_TO; slot++) {
                if (slot != CENTER) {
                    inventory.setItem(slot, null);
                }
            }
        }, REEL_STEPS[step]);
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
