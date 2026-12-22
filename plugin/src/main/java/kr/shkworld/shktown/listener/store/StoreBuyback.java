package kr.shkworld.shktown.listener.store;

import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.item.Untradable;
import net.kyori.adventure.text.format.TextDecoration;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Material;
import org.bukkit.block.Container;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * 편의점 매입: 개당 1원 (편의시설 기획서). 아이템은 화면으로 옮기지 않는다. 내 인벤토리에서 고른 칸을 확인 버튼으로
 * 판매하며, 고른 뒤 내용이 바뀌면 팔지 않는다. 거래 불가 아이템과 {@code store.sell-excluded}는 매입하지 않는다.
 *
 * <p>{@code /shkstore sell <플레이어>}는 콘솔·운영진 전용이다 (편의점 NPC가 실행).
 */
public final class StoreBuyback implements Listener, CommandExecutor {
    public static final String ADMIN = "shktown.store.admin";
    private static final int CONFIRM_SLOT = 4;
    /** 기본 매입가: 개당 1원 (편의점 기획). config.yml store.price-per-item */
    public static final long DEFAULT_PRICE_PER_ITEM = 1;

    private static final class Menu implements InventoryHolder {
        private Inventory inventory;
        private int slot = -1;
        private ItemStack selected;
        /** 고를 때 보여 준 개당 가격. */
        private long price;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private Set<String> excluded;
    /** CraftEngine 아이템 ID, 없으면 빈 문자열. */
    private final Function<ItemStack, String> customId;
    private final ServiceGate gate;
    private final Messages messages;

    private long pricePerItem;

    public StoreBuyback(JavaPlugin plugin, List<String> excluded, Function<ItemStack, String> customId,
                        ServiceGate gate, Messages messages, long pricePerItem) {
        checkPrice(pricePerItem);
        this.plugin = plugin;
        this.pricePerItem = pricePerItem;
        // 도축 입장권도 기존 편의점 매입 기획(개당 1원)을 따른다. 입장권 전용 매입 금지는 두지 않는다 (POLICIES-POL-071).
        // 운영에서 빼야 하면 store.sell-excluded에 아이템 ID를 넣는다.
        this.excluded = Set.copyOf(excluded);
        this.customId = customId;
        this.gate = gate;
        this.messages = messages;
    }

    /** @throws IllegalArgumentException 매입가가 허용 범위를 벗어나면 */
    public static void checkPrice(long pricePerItem) {
        if (pricePerItem < 0 || pricePerItem > 1_000_000) {
            throw new IllegalArgumentException("store.price-per-item은 0~1,000,000원이어야 합니다: " + pricePerItem);
        }
    }

    /** 다시 읽은 제외 목록·매입가로 바꾼다. 이미 고른 칸은 다시 골라야 팔린다. 메인 스레드. */
    public void reload(List<String> excluded, long pricePerItem) {
        checkPrice(pricePerItem);
        this.excluded = Set.copyOf(excluded);
        this.pricePerItem = pricePerItem;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Objects.requireNonNull(plugin.getCommand("shkstore"), "plugin.yml에 없는 명령: shkstore").setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(ADMIN)) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }
        if (args.length != 2 || !args[0].equalsIgnoreCase("sell")) {
            return false;
        }
        var player = plugin.getServer().getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage("접속 중인 플레이어가 아닙니다: " + args[1]);
        } else {
            open(player);
        }
        return true;
    }

    private void open(Player player) {
        var menu = new Menu();
        menu.inventory = plugin.getServer().createInventory(menu, 9, messages.get("store.sell-title"));
        menu.inventory.setItem(CONFIRM_SLOT, guide());
        player.openInventory(menu.inventory);
    }

    /** 안내 아이템. 매입가는 제목에서 옮겨 툴팁에 보인다 (QA L4-9, 제목 띠 폭). */
    private ItemStack guide() {
        var item = button(Material.PAPER, "store.sell-guide");
        item.editMeta(meta -> meta.lore(java.util.List.of(messages.get("store.sell-price", "price", Won.format(pricePerItem))
                .decoration(TextDecoration.ITALIC, false))));
        return item;
    }

    private ItemStack button(Material material, String key, Object... values) {
        var item = new ItemStack(material);
        item.editMeta(meta -> meta.displayName(messages.get(key, values).decoration(TextDecoration.ITALIC, false)));
        return item;
    }

    private boolean sellable(ItemStack item) {
        if (item == null || item.isEmpty() || Untradable.is(item) || hasContents(item)) {
            return false;
        }
        var id = customId.apply(item);
        // 커스텀 아이템은 ID로만 제외한다: 재질(paper 등)을 제외해도 커스텀 아이템 판매에는 영향이 없다.
        return !excluded.contains(id.isEmpty() ? item.getType().getKey().toString() : id);
    }

    /** 셜커 상자·꾸러미 안의 아이템까지 1원에 사라지지 않게 한다. */
    private static boolean hasContents(ItemStack item) {
        var meta = item.getItemMeta();
        if (meta instanceof BundleMeta bundle) {
            return bundle.hasItems();
        }
        return meta instanceof BlockStateMeta block && block.getBlockState() instanceof Container container
                && !container.getInventory().isEmpty();
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getRawSlot() == CONFIRM_SLOT) {
            sell(player, menu);
        } else if (event.getClickedInventory() == player.getInventory()) {
            select(player, menu, event.getSlot());
        }
    }

    private void select(Player player, Menu menu, int slot) {
        var item = player.getInventory().getItem(slot);
        if (item == null || item.isEmpty()) {
            return;
        }
        if (!sellable(item)) {
            messages.send(player, "store.not-sellable");
            return;
        }
        menu.slot = slot;
        menu.selected = item.clone();
        menu.price = pricePerItem;
        var icon = button(Material.EMERALD, "store.sell-confirm", "count", item.getAmount(),
                "price", Won.format(item.getAmount() * pricePerItem));
        icon.editMeta(meta -> meta.lore(List.of(
                menu.selected.effectiveName().decoration(TextDecoration.ITALIC, false))));
        menu.inventory.setItem(CONFIRM_SLOT, icon);
    }

    /**
     * 지급·회수·저장이 메인 스레드 한 번에 끝난다. 순서는 입금 → 회수(개발자 결정 D-005 F: 아이템 증발 금지). 입금이 실패하면
     * 아무것도 회수하지 않는다. 입금 커밋과 저장 사이 크래시는 복제(ms 창)만 남는다.
     */
    private void sell(Player player, Menu menu) {
        if (menu.slot < 0) {
            return;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        var inventory = player.getInventory();
        var current = inventory.getItem(menu.slot);
        int slot = menu.slot;
        var expected = menu.selected;
        menu.slot = -1;
        menu.inventory.setItem(CONFIRM_SLOT, guide());
        if (!expected.equals(current) || !sellable(current) || menu.price != pricePerItem) {
            messages.send(player, "store.changed");
            return;
        }
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            messages.send(player, "common.not-ready");
            return;
        }
        long price = expected.getAmount() * pricePerItem;
        var ledger = kr.shkworld.shktown.service.bank.LedgerHook.of(plugin);
        var ticket = ledger.begin(player.getUniqueId());
        net.milkbowl.vault.economy.EconomyResponse response;
        try {
            response = registration.getProvider().depositPlayer(player, price);
        } catch (RuntimeException e) {
            ticket.abandon();
            throw e;
        }
        if (!response.transactionSuccess()) {
            ticket.abandon();
            messages.send(player, "store.pay-failed");
            plugin.getLogger().warning("[편의점] 매입 대금 지급 실패, 아이템은 그대로: player=" + player.getUniqueId()
                    + ", price=" + price + ", " + response.errorMessage);
            return;
        }
        ticket.record(kr.shkworld.shktown.core.bank.LedgerKind.STORE_SELL, java.math.BigDecimal.valueOf(price), null, null);
        if (!expected.equals(inventory.getItem(slot))) {
            // 같은 틱이라 일어나지 않아야 한다. 일어나면 입금을 되돌린다
            if (!ledger.move(player.getUniqueId(), kr.shkworld.shktown.core.bank.LedgerKind.STORE_SELL, -price, null, "취소",
                    () -> registration.getProvider().withdrawPlayer(player, price).transactionSuccess())) {
                plugin.getLogger().severe("[편의점] 회수 실패 뒤 입금 되돌리기 실패(수동 확인 필요): player="
                        + player.getUniqueId() + ", price=" + price);
            }
            messages.send(player, "store.changed");
            return;
        }
        inventory.setItem(slot, null);
        player.saveData();
        plugin.getLogger().info("[편의점] 매입: player=" + player.getUniqueId() + ", type=" + expected.getType()
                + ", id=" + customId.apply(expected) + ", count=" + expected.getAmount() + ", price=" + price);
        messages.send(player, "store.sold", "count", expected.getAmount(), "price", Won.format(price));
    }
}
