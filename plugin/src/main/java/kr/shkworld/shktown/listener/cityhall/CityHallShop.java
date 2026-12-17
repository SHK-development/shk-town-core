package kr.shkworld.shktown.listener.cityhall;

import kr.shkworld.shktown.config.cityhall.CityHallShopSettings;
import kr.shkworld.shktown.core.cityhall.CityHallCatalog;
import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.treasury.DeficitAlerts;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.cityhall.CityHallStockStorage;
import kr.shkworld.shktown.service.civil.CivilService;
import kr.shkworld.shktown.service.cityhall.CityHallPurchases;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 시청 업무용 물품 상점 (CITYHALL-REQ-013·014·018·019). 두 명령으로 이루어진다.
 * <ul>
 *   <li>{@code /시청주문 <상품> [수량]} → {@code /시청주문 확인}: 근무 중이고 주문 직급인 직원이 시청 공금으로 주문한다
 *       ({@link CityHallPurchases}: 공금 차감과 창고 입고가 한 트랜잭션). 직원 지갑에서는 돈이 나가지 않는다.</li>
 *   <li>{@code /시청창고}: 근무 중인 시청 직원이 재고를 꺼낸다. 재고는 DB의 수량이라 상자·호퍼로 샐 길이 없고, 꺼낸 물품은
 *       공무직 설정({@code own-inventory-only}·{@code off-duty-items})에 따라 본인 인벤토리에만 있고 퇴근하면 없어진다.</li>
 * </ul>
 * 택시권 사용 흐름(CITYHALL-REQ-016)은 보류라 여기에 없다 (구매·보관·꺼내기만).
 */
public final class CityHallShop implements Listener {
    private final JavaPlugin plugin;
    private final Messages messages;
    private final ServiceGate gate;
    private final CityHallShopSettings settings;
    private final CivilService civil;
    private final PlayerTasks tasks;
    private final CityHallPurchases purchases;
    private final CityHallStockStorage stock;
    private final DeficitAlerts alerts;
    private final String fundAccount;
    private final Map<UUID, Pending> pending = new HashMap<>();

    /** 확인을 기다리는 주문. 한 번 확인되거나 취소되면 사라진다. */
    private record Pending(CityHallCatalog.Quote quote, String name, long expiresAt) {}

    /**
     * @throws IllegalArgumentException 공무직 설정과 맞지 않을 때 ({@link CityHallShopSettings#problems})
     */
    public CityHallShop(JavaPlugin plugin, Messages messages, ServiceGate gate, CityHallShopSettings settings,
                        CivilService civil, PlayerTasks tasks, CityHallPurchases purchases, CityHallStockStorage stock,
                        DeficitAlerts alerts) {
        this.plugin = plugin;
        this.messages = messages;
        this.gate = gate;
        this.settings = settings;
        this.civil = civil;
        this.tasks = tasks;
        this.purchases = purchases;
        this.stock = stock;
        this.alerts = alerts;
        CivilRules rules = civil.rules();
        var problems = settings.problems(rules);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", problems));
        }
        this.fundAccount = rules.agency(settings.agency()).orElseThrow().duty().orElseThrow().fundAccount();
    }

    public void enable() {
        var order = Objects.requireNonNull(plugin.getCommand("시청주문"), "plugin.yml에 없는 명령: 시청주문");
        order.setExecutor(new OrderCommand());
        order.setTabCompleter(orderTabs());
        Objects.requireNonNull(plugin.getCommand("시청창고"), "plugin.yml에 없는 명령: 시청창고")
                .setExecutor(new StorageCommand());
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    private TabCompleter orderTabs() {
        return (sender, command, alias, args) -> {
            if (args.length != 1) {
                return List.of();
            }
            var names = new ArrayList<String>();
            settings.catalog().products().forEach(product -> names.add(product.key()));
            names.add("확인");
            names.add("취소");
            names.removeIf(name -> !name.startsWith(args[0]));
            return names;
        };
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pending.remove(event.getPlayer().getUniqueId());
    }

    private boolean mayOrder(Player player) {
        return civil.session(player.getUniqueId())
                .map(session -> CityHallCatalog.mayOrder(session.agency().id(), session.working(), session.rank().code(),
                        settings.agency(), settings.orderers()))
                .orElse(false);
    }

    /** 플레이어 전용·운영 여부·종료 준비 점검. 통과하면 true. */
    private boolean ready(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("common.player-only"));
            return false;
        }
        if (!settings.enabled()) {
            player.sendMessage(messages.get("cityhall.shop-disabled"));
            return false;
        }
        if (!gate.accepting()) {
            player.sendMessage(gate.refusal());
            return false;
        }
        return true;
    }

    // ---- 주문 ----

    private final class OrderCommand implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!ready(sender)) {
                return true;
            }
            var player = (Player) sender;
            if (!mayOrder(player)) {
                pending.remove(player.getUniqueId());
                player.sendMessage(messages.get("cityhall.shop-orderer-only"));
                return true;
            }
            if (args.length == 0) {
                list(player);
            } else if (args[0].equals("취소")) {
                pending.remove(player.getUniqueId());
                player.sendMessage(messages.get("cityhall.shop-cancelled"));
            } else if (args[0].equals("확인")) {
                confirm(player);
            } else {
                quote(player, args);
            }
            return true;
        }
    }

    private void list(Player player) {
        player.sendMessage(messages.get("cityhall.shop-header"));
        for (var product : settings.catalog().products()) {
            player.sendMessage(messages.get("cityhall.shop-line", "name", product.name(), "product", product.key(),
                    "price", product.price()));
        }
        player.sendMessage(messages.get("cityhall.shop-usage"));
    }

    private void quote(Player player, String[] args) {
        int quantity = 1;
        if (args.length >= 2) {
            try {
                quantity = Integer.parseInt(args[1]);
            } catch (NumberFormatException notANumber) {
                quantity = 0; // 아래에서 수량 오류로 안내한다
            }
        }
        switch (settings.catalog().quote(args[0], quantity)) {
            case CityHallCatalog.Result.UnknownProduct unknown ->
                    player.sendMessage(messages.get("cityhall.shop-unknown", "product", unknown.key()));
            case CityHallCatalog.Result.BadQuantity bad ->
                    player.sendMessage(messages.get("cityhall.shop-bad-quantity", "max", bad.max()));
            case CityHallCatalog.Result.Quoted quoted -> {
                var name = settings.catalog().find(args[0]).orElseThrow().name();
                pending.put(player.getUniqueId(), new Pending(quoted.quote(), name,
                        System.currentTimeMillis() + settings.confirmSeconds() * 1000L));
                player.sendMessage(messages.get("cityhall.shop-quote", "name", name, "quantity", quoted.quote().quantity(),
                        "total", quoted.quote().total(), "seconds", settings.confirmSeconds()));
            }
        }
    }

    private void confirm(Player player) {
        var id = player.getUniqueId();
        // 먼저 지워서 연타해도 한 번만 처리한다
        var order = pending.remove(id);
        if (order == null || order.expiresAt() < System.currentTimeMillis()) {
            player.sendMessage(messages.get("cityhall.shop-nothing-pending"));
            return;
        }
        if (tasks.busy(id)) {
            pending.put(id, order);
            player.sendMessage(messages.get("common.busy"));
            return;
        }
        var orderId = UUID.randomUUID();
        var note = "시청 물품 주문: " + order.name() + " x" + order.quote().quantity() + " (주문자 " + player.getName() + ")";
        long total = order.quote().total();
        tasks.run(id, connection -> purchases.purchase(connection, fundAccount, id, orderId, order.quote(), note,
                        System.currentTimeMillis()),
                result -> {
                    switch (result.status()) {
                        case PURCHASED -> {
                            alerts.changed(fundAccount, result.balanceAfter(), -total);
                            plugin.getLogger().info("[시청 물품] 주문 " + orderId + ": " + note + ", 금액 " + total
                                    + ", 공금 잔액 " + result.balanceAfter());
                            if (player.isOnline()) {
                                player.sendMessage(messages.get("cityhall.shop-ordered", "name", order.name(),
                                        "quantity", order.quote().quantity(), "total", total,
                                        "balance", result.balanceAfter()));
                            }
                        }
                        case NO_ACCOUNT -> tell(player, "cityhall.shop-no-account");
                        case DUPLICATE -> tell(player, "cityhall.shop-duplicate");
                    }
                },
                () -> {
                    plugin.getLogger().warning("[시청 물품] 주문 처리 실패(롤백됨): " + note);
                    tell(player, "cityhall.shop-failed");
                });
    }

    private void tell(Player player, String key) {
        if (player.isOnline()) {
            player.sendMessage(messages.get(key));
        }
    }

    // ---- 창고 ----

    private final class StorageCommand implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!ready(sender)) {
                return true;
            }
            var player = (Player) sender;
            if (!civil.working(player, settings.agency())) {
                player.sendMessage(messages.get("cityhall.storage-staff-only"));
                return true;
            }
            if (tasks.busy(player.getUniqueId())) {
                player.sendMessage(messages.get("common.busy"));
                return true;
            }
            tasks.run(player, stock::all, quantities -> {
                if (player.isOnline() && civil.working(player, settings.agency())) {
                    open(player, quantities);
                }
            }, () -> tell(player, "cityhall.storage-failed"));
            return true;
        }
    }

    private void open(Player player, Map<String, Long> quantities) {
        var menu = new Menu();
        var itemIds = new ArrayList<>(settings.catalog().itemIds());
        menu.items = itemIds;
        int size = Math.max(9, (itemIds.size() + 8) / 9 * 9);
        menu.inventory = plugin.getServer().createInventory(menu, size, messages.get("cityhall.storage-title"));
        for (int slot = 0; slot < itemIds.size(); slot++) {
            menu.inventory.setItem(slot, icon(itemIds.get(slot), quantities.getOrDefault(itemIds.get(slot), 0L)));
        }
        player.openInventory(menu.inventory);
        player.sendMessage(messages.get("cityhall.storage-notice"));
    }

    private String itemName(String itemId) {
        return settings.catalog().singles().stream()
                .filter(single -> single.parts().get(0).itemId().equals(itemId))
                .map(CityHallCatalog.Product::name).findFirst().orElse(itemId);
    }

    /** 창고 화면의 칸. CraftEngine 아이템을 화면에 올리지 않고 바닐라 아이콘에 재고만 적는다. */
    private ItemStack icon(String itemId, long quantity) {
        var material = Material.matchMaterial(settings.icons().getOrDefault(itemId, CityHallShopSettings.DEFAULT_ICON));
        var item = new ItemStack(material == null ? Material.PAPER : material);
        item.editMeta(meta -> {
            meta.displayName(Component.text(itemName(itemId)).decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    messages.get("cityhall.storage-stock", "count", quantity).decoration(TextDecoration.ITALIC, false),
                    messages.get("cityhall.storage-hint", "amount", settings.takeAmount())
                            .decoration(TextDecoration.ITALIC, false)));
            meta.addItemFlags(org.bukkit.inventory.ItemFlag.values());
        });
        return item;
    }

    private static final class Menu implements InventoryHolder {
        private List<String> items = List.of();
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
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
        event.setCancelled(true); // 화면에 있는 것은 표시용이고, 가방 아이템을 올리는 조작도 모두 막는다
        int slot = event.getRawSlot();
        if (!(event.getWhoClicked() instanceof Player player) || slot < 0 || slot >= menu.items.size()
                || !(event.getClick() == org.bukkit.event.inventory.ClickType.LEFT
                || event.getClick() == org.bukkit.event.inventory.ClickType.SHIFT_LEFT)) {
            return;
        }
        if (!civil.working(player, settings.agency())) {
            player.closeInventory();
            player.sendMessage(messages.get("cityhall.storage-staff-only"));
            return;
        }
        if (!gate.accepting()) {
            player.sendMessage(gate.refusal());
            return;
        }
        if (tasks.busy(player.getUniqueId())) {
            return; // 이전 꺼내기가 끝나기 전의 연타는 무시한다
        }
        int amount = event.getClick() == org.bukkit.event.inventory.ClickType.SHIFT_LEFT ? settings.takeAmount() : 1;
        take(player, menu, slot, amount);
    }

    private record Taken(int count, long remaining) {}

    /** 재고에서 {@code amount}(재고가 모자라면 있는 만큼)를 줄이고 가방에 지급한다. 지급하지 못하면 재고를 되돌린다. */
    private void take(Player player, Menu menu, int slot, int amount) {
        var itemId = menu.items.get(slot);
        var name = itemName(itemId);
        // 가방 자리는 DB를 건드리기 전에 확인한다 (1개 기준: 자리가 없으면 아예 시작하지 않는다)
        ItemStack sample;
        try {
            sample = CustomItems.create(itemId, 1);
        } catch (RuntimeException unregistered) {
            plugin.getLogger().warning("[시청 물품] CraftEngine 아이템이 없습니다: " + itemId);
            player.sendMessage(messages.get("cityhall.storage-item-missing", "name", name));
            return;
        }
        if (!CustomItems.canReceive(player, sample)) {
            player.sendMessage(messages.get("cityhall.storage-no-space"));
            return;
        }
        tasks.run(player, connection -> {
            for (int attempt = 0; attempt < 3; attempt++) {
                long now = System.currentTimeMillis();
                long have = stock.quantity(connection, itemId);
                int count = (int) Math.min(amount, have);
                if (count < 1) {
                    return new Taken(0, 0);
                }
                if (stock.take(connection, itemId, count, now)) {
                    return new Taken(count, have - count);
                }
            }
            return new Taken(0, stock.quantity(connection, itemId)); // 동시에 꺼내는 사람이 계속 이겼다: 다시 눌러 달라고 안내
        }, taken -> handOver(player, menu, slot, itemId, name, taken),
                () -> tell(player, "cityhall.storage-failed"));
    }

    /** 메인 스레드: 재고를 줄인 뒤 실제로 지급한다. 줄인 재고는 꼭 지급하거나 되돌린다. */
    private void handOver(Player player, Menu menu, int slot, String itemId, String name, Taken taken) {
        if (taken.count() < 1) {
            player.sendMessage(messages.get(taken.remaining() < 1 ? "cityhall.storage-empty" : "cityhall.storage-failed"));
            refresh(player, menu, slot, itemId, taken.remaining());
            return;
        }
        ItemStack goods = null;
        try {
            goods = CustomItems.create(itemId, taken.count());
        } catch (RuntimeException unregistered) {
            plugin.getLogger().warning("[시청 물품] CraftEngine 아이템을 만들지 못했습니다: " + itemId);
        }
        // 그사이 퇴근·접속 종료·가방 변화가 있으면 지급하지 않고 되돌린다 (퇴근한 사람에게 업무 물품이 남지 않게)
        if (goods == null || !player.isOnline() || !civil.working(player, settings.agency())
                || !CustomItems.canReceive(player, goods)) {
            restore(player.getUniqueId(), itemId, taken.count(), player.getName());
            if (player.isOnline()) {
                player.sendMessage(messages.get(goods == null ? "cityhall.storage-item-missing" : "cityhall.storage-no-space",
                        "name", name));
                refresh(player, menu, slot, itemId, taken.remaining() + taken.count());
            }
            return;
        }
        CustomItems.give(player, goods);
        plugin.getLogger().info("[시청 물품] " + player.getName() + " 님이 시청 창고에서 " + itemId + " x" + taken.count()
                + "을(를) 꺼냈습니다 (남은 재고 " + taken.remaining() + ").");
        player.sendMessage(messages.get("cityhall.storage-taken", "name", name, "count", taken.count()));
        refresh(player, menu, slot, itemId, taken.remaining());
    }

    private void refresh(Player player, Menu menu, int slot, String itemId, long remaining) {
        if (player.getOpenInventory().getTopInventory().getHolder() == menu) {
            menu.inventory.setItem(slot, icon(itemId, remaining));
        }
    }

    /** 꺼냈지만 지급하지 못한 수량을 창고에 되돌린다. 되돌리기까지 실패하면 수량을 로그에 남긴다 (수동 복구용). */
    private void restore(UUID who, String itemId, int count, String name) {
        tasks.run(who,
                connection -> {
                    stock.add(connection, itemId, count, System.currentTimeMillis());
                    return count;
                },
                restored -> plugin.getLogger().info("[시청 물품] " + name + " 님에게 지급하지 못해 재고를 되돌렸습니다: "
                        + itemId + " x" + restored),
                () -> plugin.getLogger().severe("[시청 물품] 재고 복구 실패 - 수동 복구 필요: " + itemId + " x" + count
                        + " (" + name + " 님에게 지급하지 못함)"));
    }
}
