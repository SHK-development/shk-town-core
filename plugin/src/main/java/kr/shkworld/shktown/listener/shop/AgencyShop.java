package kr.shkworld.shktown.listener.shop;

import kr.shkworld.shktown.command.npc.NpcDeals;
import kr.shkworld.shktown.config.shop.ShopSettings;
import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.shop.ShopCatalog;
import kr.shkworld.shktown.core.shop.PendingReturns;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.treasury.DeficitAlerts;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.shop.AgencyStockStorage;
import kr.shkworld.shktown.service.civil.CivilService;
import kr.shkworld.shktown.service.repair.RepairItems;
import kr.shkworld.shktown.service.shop.ShopPurchases;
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
 * 기관 업무용 물품 상점 (시청 CITYHALL-REQ-013·014·018·019, 119 MEDICAL-REQ-013·014·016). 시청과 119가 같이 쓰고, 기관마다 다른
 * 점은 {@link Profile}과 {@link ShopSettings}가 정한다. 두 명령으로 이루어진다.
 * <ul>
 *   <li>주문 명령 {@code <상품> [수량]} → {@code 확인}: 근무 중이고 주문 직급인 직원이 기관 공금으로 주문한다
 *       ({@link ShopPurchases}: 공금 차감과 창고 입고가 한 트랜잭션). 직원 지갑에서는 돈이 나가지 않는다.</li>
 *   <li>창고 명령(NPC로만 연다): 근무 중인 직원이 재고를 꺼낸다. 재고는 DB의 수량이라 상자·호퍼로 샐 길이 없고, 꺼낸 물품은 공무직
 *       설정({@code own-inventory-only}·{@code off-duty-items})에 따라 본인 인벤토리에만 있고 퇴근하면 없어진다.
 *       {@link ShopSettings#allowReturn()}이면 창고에 등록된 물품을 인벤토리에서 창고로 돌려넣을 수도 있다 (119).</li>
 * </ul>
 * <p>직원이 쓰다 돌려넣은 닳은 물품(제복·AED 등 내구도 장비)은 개수가 아니라 아이템째 보관해 같은 내구도로 다시 나간다 (개발자
 * 결정 ⑨, 2026-12-18, {@link AgencyStockStorage}). 꺼낼 때는 닳은 것을 먼저 준다 [임시: 순서는 확정 전].
 *
 * 화면은 표시용 아이콘이고 모든 클릭을 취소한다 ({@link StorageClicks}). 물품이 위쪽 창(화면)에 들어가는 바닐라 이동을 열지 않으므로
 * 화면을 닫을 때 사라지거나 복제되는 길이 없고, [의료] 물품의 다른 창고 차단({@code ItemSafetyListener} ③)은 그대로다.
 *
 * <p><b>반환의 증발·복제 방지</b> (MEDICAL-REQ-013): 순서는 <i>① 메인 스레드에서 인벤토리의 물품을 뺀다 → ② DB 재고를 늘린다(한
 * 트랜잭션) → ③ 실패하면 그 물품을 {@link PendingReturns}에 두고 다음 창고 열기·반환 트랜잭션에서 다시 재고에 더한다</i>다.
 * 반대로 DB를 먼저 늘리면 인벤토리에서 빼지 못했을 때 재고만 늘어난 복제 물품이 생기고, 그것을 되돌리려 해도 이미 누가 꺼갔으면
 * 되돌릴 수 없다. ③에서 플레이어에게 되돌려 주지 않는 이유 (QA L2 D2, 2026-12-18): 가방이 차 있으면 발밑에 떨어져 다른 사람이 주울 수
 * 있고(REQ-014), 접속할 때 주면 퇴근 상태로 [의료] 물품을 갖게 된다. 본인은 반환하려던 것이므로 창고로 들어가는 것이 뜻에 맞다.
 * 남는 한계: ②의 커밋 응답이 유실돼 예외가 났지만 실제로는 커밋된 경우 재고가 두 번 늘어난다 (연결 단절이 커밋 직후 일어나는 극히 드문
 * 경우). {@link PendingReturns}는 메모리에만 있어 반영 전에 서버가 꺼지면 사라지므로 SEVERE 로그에도 남긴다.
 */
public final class AgencyShop implements Listener {
    /**
     * 기관마다 다른 점. 문구는 messages.yml의 {@code <messageKey>.<이름>}이다.
     *
     * @param logTag        로그 머리말
     * @param requireActive 창고를 쓰는 직원이 AFK가 아니어야 하는가 (기관장 제외)
     */
    public record Profile(String messageKey, String logTag, String orderCommand, String storageCommand,
                          boolean requireActive) {
        /** 시청: {@code /시청주문}, {@code /시청창고} (CITYHALL-REQ-014). */
        public static final Profile CITY_HALL = new Profile("cityhall", "[시청 물품]", "시청주문", "시청창고", false);
        /** 119: [임시] 명령 이름 (MEDICAL-REQ-013). 출근한 구급대원은 AFK가 아니어야 한다. */
        public static final Profile MEDICAL = new Profile("medical-store", "[119 창고]", "119주문", "119창고", true);

        String key(String name) {
            return messageKey + "." + name;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final ServiceGate gate;
    private final Profile profile;
    private volatile ShopSettings settings;
    private final CivilService civil;
    private final PlayerTasks tasks;
    private final ShopPurchases purchases;
    private final AgencyStockStorage stock;
    private final DeficitAlerts alerts;
    private final NpcDeals npc;
    private final String fundAccount;
    private final Map<UUID, Pending> pending = new HashMap<>();
    private final PendingReturns pendingReturns = new PendingReturns();
    /** 칸 그림을 만들지 못해 경고한 아이템 ID (메인 스레드 전용). */
    private final java.util.Set<String> missingLooks = new java.util.HashSet<>();

    /** 확인을 기다리는 주문. 한 번 확인되거나 취소되면 사라진다. */
    private record Pending(ShopCatalog.Quote quote, String name, long expiresAt) {}

    /**
     * @throws IllegalArgumentException 공무직 설정과 맞지 않을 때 ({@link ShopSettings#problems})
     */
    public AgencyShop(JavaPlugin plugin, Messages messages, ServiceGate gate, Profile profile, ShopSettings settings,
                      CivilService civil, PlayerTasks tasks, ShopPurchases purchases, AgencyStockStorage stock,
                      DeficitAlerts alerts, NpcDeals npc) {
        this.plugin = plugin;
        this.messages = messages;
        this.gate = gate;
        this.profile = profile;
        this.settings = settings;
        this.civil = civil;
        this.tasks = tasks;
        this.purchases = purchases;
        this.stock = stock;
        this.alerts = alerts;
        this.npc = npc;
        CivilRules rules = civil.rules();
        var problems = settings.problems(rules);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", problems));
        }
        this.fundAccount = rules.agency(settings.agency()).orElseThrow().duty().orElseThrow().fundAccount();
    }

    /** @throws IllegalArgumentException 공무직 설정과 맞지 않거나 기관이 바뀌었을 때 (기관이 바뀌면 공금 계정과 재고가 달라진다) */
    public void checkReload(ShopSettings next) {
        if (!next.agency().equals(settings.agency())) {
            throw new IllegalArgumentException(profile.logTag() + " 상점 기관은 재시작해야 바꿀 수 있습니다: " + next.agency());
        }
        check(next, civil.rules());
    }

    /** 공무직 규칙을 바꿔도 지금 상점 설정이 맞는지 본다. 맞지 않으면 예외. */
    public void checkRules(CivilRules next) {
        check(settings, next);
    }

    private void check(ShopSettings shop, CivilRules rules) {
        var problems = shop.problems(rules);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(profile.logTag() + " 상점: " + String.join("; ", problems));
        }
    }

    /** 상품·가격·권한을 바꾼다. 확인을 기다리던 주문은 옛 가격이라 취소한다. 메인 스레드. */
    public void reload(ShopSettings next) {
        settings = next;
        pending.clear();
    }

    public void enable() {
        var order = Objects.requireNonNull(plugin.getCommand(profile.orderCommand()),
                "plugin.yml에 없는 명령: " + profile.orderCommand());
        order.setExecutor(new OrderCommand());
        order.setTabCompleter(orderTabs());
        Objects.requireNonNull(plugin.getCommand(profile.storageCommand()),
                "plugin.yml에 없는 명령: " + profile.storageCommand()).setExecutor(new StorageCommand());
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    private Component text(String name, Object... placeholders) {
        return messages.get(profile.key(name), placeholders);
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
                .map(session -> ShopCatalog.mayOrder(session.agency().id(), session.working(), session.rank().code(),
                        settings.agency(), settings.orderers()))
                .orElse(false);
    }

    /** 창고를 열고 꺼내고 돌려넣을 수 있는가 ({@link ShopCatalog#mayUse}). */
    private boolean mayUse(Player player) {
        return civil.session(player.getUniqueId())
                .map(session -> ShopCatalog.mayUse(session.agency().id(), session.working(), session.head(),
                        session.afk(), settings.agency(), profile.requireActive()))
                .orElse(false);
    }

    /** 플레이어 전용·운영 여부·종료 준비 점검. 통과하면 true. */
    private boolean ready(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return false;
        }
        if (!settings.enabled()) {
            messages.show(player, text("shop-disabled"));
            return false;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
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
                messages.show(player, text("shop-orderer-only"));
                return true;
            }
            if (args.length == 0) {
                list(player);
            } else if (args[0].equals("취소")) {
                pending.remove(player.getUniqueId());
                messages.show(player, text("shop-cancelled"));
            } else if (args[0].equals("확인")) {
                confirm(player);
            } else {
                quote(player, args);
            }
            return true;
        }
    }

    private void list(Player player) {
        player.sendMessage(text("shop-header"));
        for (var product : settings.catalog().products()) {
            player.sendMessage(text("shop-line", "name", product.name(), "product", product.key(), "price", Won.format(product.price())));
        }
        player.sendMessage(text("shop-usage"));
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
            case ShopCatalog.Result.UnknownProduct unknown ->
                    messages.show(player, text("shop-unknown", "product", unknown.key()));
            case ShopCatalog.Result.BadQuantity bad -> messages.show(player, text("shop-bad-quantity", "max", bad.max()));
            case ShopCatalog.Result.Quoted quoted -> {
                var name = settings.catalog().find(args[0]).orElseThrow().name();
                pending.put(player.getUniqueId(), new Pending(quoted.quote(), name,
                        System.currentTimeMillis() + settings.confirmSeconds() * 1000L));
                messages.show(player, text("shop-quote", "name", name, "quantity", quoted.quote().quantity(),
                        "total", Won.format(quoted.quote().total()), "seconds", settings.confirmSeconds()));
            }
        }
    }

    private void confirm(Player player) {
        var id = player.getUniqueId();
        // 먼저 지워서 연타해도 한 번만 처리한다
        var order = pending.remove(id);
        if (order == null || order.expiresAt() < System.currentTimeMillis()) {
            messages.show(player, text("shop-nothing-pending"));
            return;
        }
        if (tasks.busy(id)) {
            pending.put(id, order);
            messages.send(player, "common.busy");
            return;
        }
        var orderId = UUID.randomUUID();
        var note = profile.logTag() + " 주문: " + order.name() + " x" + order.quote().quantity() + " (주문자 "
                + player.getName() + ")";
        long total = order.quote().total();
        tasks.run(id, connection -> purchases.purchase(connection, fundAccount, id, orderId, order.quote(), note,
                        System.currentTimeMillis()),
                result -> {
                    switch (result.status()) {
                        case PURCHASED -> {
                            alerts.changed(fundAccount, result.balanceAfter(), -total);
                            plugin.getLogger().info(profile.logTag() + " 주문 " + orderId + ": " + note + ", 금액 " + total
                                    + ", 공금 잔액 " + result.balanceAfter());
                            if (player.isOnline()) {
                                messages.show(player, text("shop-ordered", "name", order.name(),
                                        "quantity", order.quote().quantity(), "total", Won.format(total),
                                        "balance", Won.format(result.balanceAfter())));
                            }
                        }
                        case NO_ACCOUNT -> tell(player, "shop-no-account");
                        case DUPLICATE -> tell(player, "shop-duplicate");
                    }
                },
                () -> {
                    plugin.getLogger().warning(profile.logTag() + " 주문 처리 실패(롤백됨): " + note);
                    tell(player, "shop-failed");
                });
    }

    private void tell(Player player, String name) {
        if (player.isOnline()) {
            messages.show(player, text(name));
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
            if (npc.refuses(player)) {
                return true;
            }
            if (!mayUse(player)) {
                messages.show(player, text("storage-staff-only"));
                return true;
            }
            if (tasks.busy(player.getUniqueId())) {
                messages.send(player, "common.busy");
                return true;
            }
            var retry = pendingReturns.drain();
            tasks.run(player, connection -> JdbcTransaction.run(connection, c -> {
                deposit(c, retry);
                return stock.totals(c);
            }), quantities -> {
                logPendingReturnsAdded(retry);
                if (player.isOnline() && mayUse(player)) {
                    open(player, quantities);
                }
            }, () -> {
                pendingReturns.restore(retry);
                tell(player, "storage-failed");
            });
            return true;
        }
    }

    private void open(Player player, Map<String, Long> quantities) {
        var menu = new Menu(this);
        var itemIds = new ArrayList<>(settings.catalog().itemIds());
        menu.items = itemIds;
        int size = Math.max(9, (itemIds.size() + 8) / 9 * 9);
        menu.inventory = plugin.getServer().createInventory(menu, size, text("storage-title"));
        for (int slot = 0; slot < itemIds.size(); slot++) {
            menu.inventory.setItem(slot, icon(itemIds.get(slot), quantities.getOrDefault(itemIds.get(slot), 0L)));
        }
        player.openInventory(menu.inventory);
        messages.show(player, text("storage-notice"));
    }

    private String itemName(String itemId) {
        return settings.catalog().singles().stream()
                .filter(single -> single.parts().get(0).itemId().equals(itemId))
                .map(ShopCatalog.Product::name).findFirst().orElse(itemId);
    }

    /** 창고 화면의 칸: 물품 그림({@link #look})에 창고 이름·재고·안내를 적는다. */
    private ItemStack icon(String itemId, long quantity) {
        var item = look(itemId);
        item.editMeta(meta -> {
            meta.displayName(Component.text(itemName(itemId)).decoration(TextDecoration.ITALIC, false));
            var lore = new ArrayList<Component>();
            lore.add(text("storage-stock", "count", quantity).decoration(TextDecoration.ITALIC, false));
            lore.add(text("storage-hint", "amount", settings.takeAmount()).decoration(TextDecoration.ITALIC, false));
            if (settings.allowReturn()) {
                lore.add(text("storage-return-hint").decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            meta.addItemFlags(org.bukkit.inventory.ItemFlag.values());
        });
        return item;
    }

    /**
     * 칸에 보일 물품 그림 (L4 D9: 바닐라 아이콘이라 실물과 달랐다). CraftEngine 아이템의 모델·툴팁 모양·염색만 옮긴 새 아이템을 만든다.
     * CraftEngine 아이템 자체(식별자 포함)는 화면에 올리지 않는다: 어떤 경로로 화면 밖으로 나와도 반환·사용 대상 물품으로 잡히지 않게.
     * CraftEngine 아이템이 없거나 모델이 없으면 설정 아이콘({@code icon})을 쓴다.
     */
    private ItemStack look(String itemId) {
        ItemStack source;
        try {
            source = CustomItems.create(itemId, 1);
        } catch (RuntimeException e) {
            if (missingLooks.add(itemId)) { // 창고를 열 때마다 반복하지 않도록 아이템마다 한 번만
                plugin.getLogger().warning(profile.logTag() + " 창고 칸 그림을 만들지 못해 설정 아이콘을 씁니다: " + itemId
                        + " (" + e.getMessage() + ")");
            }
            source = null;
        }
        var from = source == null ? null : source.getItemMeta();
        if (from == null || !from.hasItemModel()) {
            var material = Material.matchMaterial(settings.icons().getOrDefault(itemId, ShopSettings.DEFAULT_ICON));
            return new ItemStack(material == null ? Material.PAPER : material);
        }
        var item = new ItemStack(source.getType());
        item.editMeta(meta -> {
            meta.setItemModel(from.getItemModel());
            if (from.hasTooltipStyle()) {
                meta.setTooltipStyle(from.getTooltipStyle());
            }
            if (from instanceof org.bukkit.inventory.meta.LeatherArmorMeta dyed
                    && meta instanceof org.bukkit.inventory.meta.LeatherArmorMeta target) {
                target.setColor(dyed.getColor());
            }
        });
        return item;
    }

    /**
     * 창고 화면. 시청과 119가 이 클래스를 같이 쓰므로 어느 상점의 화면인지({@code owner})로 클릭을 나눈다: 나누지 않으면 두 상점의
     * 리스너가 모두 같은 화면을 처리해 다른 기관의 판정으로 창이 닫힌다 (QA L2 D1, 2026-12-18).
     */
    private static final class Menu implements InventoryHolder {
        private final AgencyShop owner;
        private List<String> items = List.of();
        private Inventory inventory;

        private Menu(AgencyShop owner) {
            this.owner = owner;
        }


        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu menu && menu.owner == this) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        var top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Menu menu) || menu.owner != this) {
            return;
        }
        event.setCancelled(true); // 화면에 있는 것은 표시용이다. 모든 조작은 아래에서 직접 처리하고 바닐라 이동은 하지 않는다
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int rawSlot = event.getRawSlot();
        boolean topClicked = rawSlot >= 0 && rawSlot < top.getSize();
        var cursor = event.getCursor();
        var clicked = event.getCurrentItem();
        var action = StorageClicks.decide(topClicked, topClicked && rawSlot < menu.items.size(), event.getClick(),
                !cursor.isEmpty(), clicked != null && !clicked.isEmpty(), settings.allowReturn());
        if (action == StorageClicks.Action.IGNORE) {
            return;
        }
        if (!mayUse(player)) {
            player.closeInventory();
            messages.show(player, text("storage-staff-only"));
            return;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        if (tasks.busy(player.getUniqueId())) {
            return; // 이전 꺼내기·반환이 끝나기 전의 연타는 무시한다
        }
        switch (action) {
            case TAKE_ONE -> take(player, menu, rawSlot, 1);
            case TAKE_STACK -> take(player, menu, rawSlot, settings.takeAmount());
            case RETURN_CURSOR -> giveToStock(player, menu, cursor, () -> player.setItemOnCursor(null));
            case RETURN_CLICKED -> {
                var inventory = Objects.requireNonNull(event.getClickedInventory());
                int slot = event.getSlot();
                giveToStock(player, menu, clicked, () -> inventory.setItem(slot, null));
            }
            case IGNORE -> { }
        }
    }

    /** 꺼낸 물품: 새 물품 {@code fresh}개와 닳은 물품({@code worn}, 하나씩 직렬화), 꺼낸 뒤 남은 전체 재고. */
    private record Taken(int fresh, List<byte[]> worn, long remaining) {
        int count() {
            return fresh + worn.size();
        }

        /** 지급하지 못했을 때 창고에 되돌릴 몫. */
        List<PendingReturns.Entry> asReturns(UUID who, String itemId) {
            var entries = new ArrayList<PendingReturns.Entry>();
            for (var item : worn) {
                entries.add(new PendingReturns.Entry(who, itemId, 1, item));
            }
            if (fresh > 0) {
                entries.add(new PendingReturns.Entry(who, itemId, fresh, null));
            }
            return entries;
        }
    }

    /**
     * 재고에서 {@code amount}(재고가 모자라면 있는 만큼)를 줄이고 가방에 지급한다. 지급하지 못하면 재고를 되돌린다. 닳은 물품을 먼저
     * 꺼내고 모자란 만큼 새 물품을 꺼낸다 [임시: 결정 ⑨의 꺼내기 순서는 확정 전, 2026-12-18].
     */
    private void take(Player player, Menu menu, int slot, int amount) {
        var itemId = menu.items.get(slot);
        var name = itemName(itemId);
        // 가방 자리는 DB를 건드리기 전에 확인한다 (1개 기준: 자리가 없으면 아예 시작하지 않는다)
        ItemStack sample;
        try {
            sample = CustomItems.create(itemId, 1);
        } catch (RuntimeException unregistered) {
            plugin.getLogger().warning(profile.logTag() + " CraftEngine 아이템이 없습니다: " + itemId);
            messages.show(player, text("storage-item-missing", "name", name));
            return;
        }
        if (!CustomItems.canReceive(player, sample)) {
            messages.show(player, text("storage-no-space"));
            return;
        }
        // 한 트랜잭션: 닳은 물품 줄(먼저) → 새 물품 수량 줄 순서로 잠근다. 반환·복구도 같은 순서로 쓴다 (교착 방지, deposit 참고)
        tasks.run(player, connection -> JdbcTransaction.run(connection, c -> {
                    long now = System.currentTimeMillis();
                    var worn = stock.takeWorn(c, itemId, amount);
                    int fresh = (int) Math.min(amount - worn.size(), stock.lockQuantity(c, itemId));
                    if (fresh > 0 && !stock.take(c, itemId, fresh, now)) {
                        throw new java.sql.SQLException("잠근 재고를 줄이지 못했습니다: " + itemId); // 잠갔으므로 일어나지 않아야 한다
                    }
                    return new Taken(Math.max(0, fresh), worn, stock.total(c, itemId));
                }), taken -> handOver(player, menu, slot, itemId, name, taken),
                () -> tell(player, "storage-failed"));
    }

    /** 메인 스레드: 재고를 줄인 뒤 실제로 지급한다. 줄인 재고는 꼭 지급하거나 되돌린다. */
    private void handOver(Player player, Menu menu, int slot, String itemId, String name, Taken taken) {
        if (taken.count() < 1) {
            messages.show(player, text(taken.remaining() < 1 ? "storage-empty" : "storage-failed"));
            refresh(player, menu, slot, itemId, taken.remaining());
            return;
        }
        var goods = new ArrayList<ItemStack>();
        boolean made = true;
        try {
            if (taken.fresh() > 0) {
                goods.add(CustomItems.create(itemId, taken.fresh()));
            }
        } catch (RuntimeException unregistered) {
            plugin.getLogger().warning(profile.logTag() + " CraftEngine 아이템을 만들지 못했습니다: " + itemId);
            made = false;
        }
        var readable = new ArrayList<byte[]>();
        var unreadable = new ArrayList<byte[]>();
        for (var data : taken.worn()) {
            try {
                goods.add(ItemStack.deserializeBytes(data));
                readable.add(data);
            } catch (RuntimeException broken) {
                plugin.getLogger().severe(profile.logTag() + " 보관한 닳은 물품을 읽지 못해 격리합니다 (item_id "
                        + AgencyStockStorage.quarantineId(itemId) + "): " + itemId + " - " + broken);
                unreadable.add(data);
                made = false;
            }
        }
        // 그사이 퇴근·접속 종료·AFK·가방 변화가 있으면 지급하지 않고 되돌린다 (퇴근한 사람에게 업무 물품이 남지 않게).
        // 읽지 못한 행은 원래 품목으로 되돌리지 않고 격리한다: 되돌리면 같은 품목을 꺼낼 때마다 다시 잡혀 새 물품까지 막는다.
        if (!made || !player.isOnline() || !mayUse(player) || !CustomItems.canReceive(player, goods.toArray(ItemStack[]::new))) {
            restore(player.getUniqueId(), itemId, new Taken(taken.fresh(), readable, taken.remaining()), unreadable,
                    player.getName());
            if (player.isOnline()) {
                messages.show(player, text(made ? "storage-no-space" : "storage-item-missing", "name", name));
                refresh(player, menu, slot, itemId, taken.remaining() + taken.count());
            }
            return;
        }
        for (var item : goods) {
            CustomItems.give(player, item);
        }
        plugin.getLogger().info(profile.logTag() + " " + player.getName() + " 님이 창고에서 " + itemId + " x" + taken.count()
                + (taken.worn().isEmpty() ? "" : " (닳은 물품 " + taken.worn().size() + "개 포함)")
                + "을(를) 꺼냈습니다 (남은 재고 " + taken.remaining() + ").");
        messages.show(player, text("storage-taken", "name", name, "count", taken.count()));
        refresh(player, menu, slot, itemId, taken.remaining());
    }

    private void refresh(Player player, Menu menu, int slot, String itemId, long remaining) {
        if (player.getOpenInventory().getTopInventory().getHolder() == menu) {
            menu.inventory.setItem(slot, icon(itemId, remaining));
        }
    }

    /**
     * 꺼냈지만 지급하지 못한 물품을 창고에 되돌린다. 되돌리기까지 실패하면 반환 실패와 같이 {@link PendingReturns}에 두고
     * 다음 창고 열기·반환 트랜잭션에서 다시 더한다 (그 전에 서버가 꺼지면 SEVERE 로그로 수동 복구).
     */
    private void restore(UUID who, String itemId, Taken taken, List<byte[]> unreadable, String name) {
        var entries = taken.asReturns(who, itemId);
        for (var data : unreadable) {
            entries.add(new PendingReturns.Entry(who, AgencyStockStorage.quarantineId(itemId), 1, data));
        }
        tasks.run(who,
                connection -> JdbcTransaction.run(connection, c -> {
                    deposit(c, entries);
                    return taken.count();
                }),
                restored -> plugin.getLogger().info(profile.logTag() + " " + name + " 님에게 지급하지 못해 재고를 되돌렸습니다: "
                        + itemId + " x" + restored + (unreadable.isEmpty() ? "" : " (읽지 못한 " + unreadable.size() + "개는 격리)")),
                () -> {
                    pendingReturns.restore(entries);
                    plugin.getLogger().severe(profile.logTag() + " 재고 복구 실패, 다음 창고 열기·반환 때 재고에 다시 넣습니다 "
                            + "(그 전에 서버가 꺼지면 수동 복구 필요): " + itemId + " x" + taken.count() + " (" + name
                            + " 님에게 지급하지 못함)");
                });
    }

    // ---- 반환 (본인 인벤토리 → 창고) ----

    /**
     * 클릭한 물품을 창고로 돌려넣는다. 메인 스레드에서 같은 틱에 물품을 인벤토리에서 먼저 빼고({@code removeFromPlayer}) 재고를
     * 늘린다 (클래스 설명의 순서와 근거). 창고에 등록된 물품만 받는다. 닳은 물품은 빼기 전에 하나씩 직렬화해 상태째 보관한다 (결정 ⑨).
     */
    private void giveToStock(Player player, Menu menu, ItemStack stack, Runnable removeFromPlayer) {
        var itemId = CustomItems.id(stack);
        if (!settings.catalog().sells(itemId)) {
            messages.show(player, text("return-not-accepted"));
            return;
        }
        int count = stack.getAmount();
        boolean worn = RepairItems.worn(stack);
        var mine = new ArrayList<PendingReturns.Entry>();
        if (worn) {
            var one = stack.asOne().serializeAsBytes();
            for (int i = 0; i < count; i++) {
                mine.add(new PendingReturns.Entry(player.getUniqueId(), itemId, 1, one));
            }
        } else {
            mine.add(new PendingReturns.Entry(player.getUniqueId(), itemId, count, null));
        }
        removeFromPlayer.run(); // ① 먼저 뺀다: 이 순간부터 이 물품은 이 메서드의 값 mine으로만 존재한다
        plugin.getLogger().info(profile.logTag() + " " + player.getName() + " 님이 " + itemId + " x" + count
                + (worn ? " (닳은 물품)" : "") + "을(를) 창고로 반환합니다.");
        var retry = pendingReturns.drain();
        var all = new ArrayList<>(retry);
        all.addAll(mine);
        tasks.run(player, connection -> JdbcTransaction.run(connection, c -> {
                    deposit(c, all); // ② 재고 증가 (지난번 반영하지 못한 반환과 함께 한 트랜잭션)
                    return stock.total(c, itemId);
                }),
                total -> {
                    logPendingReturnsAdded(retry);
                    plugin.getLogger().info(profile.logTag() + " " + player.getName() + " 님의 반환을 반영했습니다: " + itemId
                            + " x" + count + " (재고 " + total + ").");
                    if (player.isOnline()) {
                        messages.show(player, text("return-done", "name", itemName(itemId), "count", count));
                        int slot = menu.items.indexOf(itemId);
                        if (slot >= 0) {
                            refresh(player, menu, slot, itemId, total);
                        }
                    }
                },
                () -> { // ③ 실패: 재고는 롤백됐다. 뺀 물품은 다음 창고 트랜잭션에서 다시 넣는다
                    pendingReturns.restore(all);
                    plugin.getLogger().severe(profile.logTag() + " 반환 처리 실패(롤백됨), 다음 창고 열기·반환 때 재고에 다시 넣습니다 "
                            + "(그 전에 서버가 꺼지면 수동 복구 필요): " + player.getName() + " (" + player.getUniqueId() + ") "
                            + itemId + " x" + count + (worn ? " (닳은 물품)" : ""));
                    tell(player, "return-failed");
                });
    }

    /**
     * 물품을 창고에 넣는다: 닳은 물품 줄을 먼저 쓰고 새 물품 수량을 나중에 늘린다. 꺼내기({@link #take})와 같은 순서라 서로 상대가
     * 잡은 잠금을 기다리며 맞물리지 않는다.
     */
    private void deposit(java.sql.Connection connection, List<PendingReturns.Entry> entries) throws java.sql.SQLException {
        long now = System.currentTimeMillis();
        for (var entry : entries) {
            if (entry.isWorn()) {
                stock.addWorn(connection, entry.itemId(), entry.worn(), now);
            }
        }
        for (var entry : entries) {
            if (!entry.isWorn()) {
                stock.add(connection, entry.itemId(), entry.count(), now);
            }
        }
    }

    private void logPendingReturnsAdded(List<PendingReturns.Entry> retry) {
        for (var entry : retry) {
            plugin.getLogger().info(profile.logTag() + " 지난번 반영하지 못한 반환을 재고에 넣었습니다: " + entry.player() + " "
                    + entry.itemId() + " x" + entry.count() + (entry.isWorn() ? " (닳은 물품)" : ""));
        }
    }
}
