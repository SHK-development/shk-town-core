package kr.shkworld.shktown.listener.repair;

import kr.shkworld.shktown.config.location.LocationRefs;
import kr.shkworld.shktown.config.repair.RepairSettings;
import kr.shkworld.shktown.config.repair.RepairSettings.Facility;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.repair.RepairOutcome;
import kr.shkworld.shktown.core.repair.RepairQuote;
import kr.shkworld.shktown.core.repair.RepairResolution;
import kr.shkworld.shktown.core.repair.RepairTier;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.treasury.DeficitAlerts;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.repair.RepairBudget;
import kr.shkworld.shktown.service.repair.RepairItems;
import kr.shkworld.shktown.service.repair.RepairItems.Gear;
import kr.shkworld.shktown.service.repair.RepairPaymentService;
import kr.shkworld.shktown.service.repair.RepairPaymentService.ItemUntouchedException;
import kr.shkworld.shktown.service.repair.RepairPaymentService.Settlement;
import kr.shkworld.shktown.service.repair.RepairPaymentService.Start;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 수리 화면 (repair.md): 수리상인·수리 스테이션·기관 수리 NPC가 {@code /shkrepair open <시설> <플레이어>}로 연다.
 * 장비 선택 → 확인(내구도·구간·누적 성공·요금·확률) → 결제 → 결과 반영의 순서이고, 확정 시점에 장비·보호권·잔액을
 * 다시 확인한 뒤 결제와 난수를 각각 한 번만 처리한다 (REPAIR-REQ-012/035).
 *
 * <ul>
 *   <li>일반 시설: 플레이어 지갑에서 영수증 결제 ({@link RepairPaymentService}). 출금이 확인된 뒤에만 장비를 바꾼다.</li>
 *   <li>기관 NPC([임시] R-1~R-6): 그 기관 예산에서 차감 ({@link RepairBudget}), 장비 반영에 실패하면 되돌린다.</li>
 * </ul>
 *
 * 화면이 열려 있는 동안 모든 인벤토리 클릭을 막고, 처리 중에는 같은 플레이어의 두 번째 확정을 받지 않는다.
 */
public final class RepairStation implements Listener, CommandExecutor {
    public static final String ADMIN = "shktown.repair.admin";

    private static final int CONFIRM_BACK = 11;
    private static final int CONFIRM_GEAR = 13;
    private static final int CONFIRM_OK = 15;
    private static final int CONFIRM_PROTECT = 22;
    private static final int SELECT_SIZE = 54;
    /** 의류·악세사리 수리로 가는 단추 (수리 스테이션만) */
    private static final int SELECT_WEARABLES = 49;
    private static final String WEARABLES_FACILITY = "station";

    private enum Page { SELECT, CONFIRM }

    /** 확인 화면을 연 시점의 장비 상태. 확정 때 같은 상태인지 다시 본다. */
    private record Target(int slot, String customId, long durability, long max, long count) {
        boolean matches(Gear gear) {
            return gear.customId().equals(customId) && gear.durability() == durability && gear.max() == max
                    && gear.count() == count;
        }
    }

    private static final class Menu implements InventoryHolder {
        private final Page page;
        private final Facility facility;
        /** 선택 화면: 메뉴 칸 → 인벤토리 칸 */
        private final Map<Integer, Integer> choices = new HashMap<>();
        private Target target;
        private boolean protect;
        private Inventory inventory;

        Menu(Page page, Facility facility) {
            this.page = page;
            this.facility = facility;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final ServiceGate gate;
    private RepairSettings settings;
    private final RepairPaymentService payments;
    private final RepairBudget budget;
    private final DeficitAlerts alerts;
    private final PlayerTasks tasks;
    private LocationRefs locations;
    private final String currency;
    /**
     * 확정을 처리하는 중인 플레이어와 그 화면. 결제가 끝날 때까지 두 번째 확정을 받지 않고, 화면을 닫으면 다시 열며,
     * 장비를 버리거나 보조 손으로 옮기는 것을 막는다. 그래도 바뀐 장비(피격으로 줄어든 내구도 등)는 반영 직전 검증이 환불로 처리한다.
     */
    private final Map<UUID, Menu> processing = new ConcurrentHashMap<>();
    /** 의류·악세사리 수리 화면을 여는 일. 장비 기능이 없으면 null */
    private Consumer<Player> wearables;

    public RepairStation(JavaPlugin plugin, Messages messages, ServiceGate gate, RepairSettings settings,
                         RepairPaymentService payments, RepairBudget budget, DeficitAlerts alerts, PlayerTasks tasks,
                         LocationRefs locations, String currency) {
        this.plugin = plugin;
        this.messages = messages;
        this.gate = gate;
        this.settings = settings;
        this.payments = payments;
        this.budget = budget;
        this.alerts = alerts;
        this.tasks = tasks;
        this.locations = locations;
        this.currency = currency;
    }

    /** 수리 스테이션에서 의류·악세사리 수리로 갈 수 있게 한다. 도구와 규칙이 달라 화면을 나눈다 (equipment.md 2장). */
    public void wearables(Consumer<Player> open) {
        wearables = open;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Objects.requireNonNull(plugin.getCommand("shkrepair"), "plugin.yml에 없는 명령: shkrepair").setExecutor(this);
        report();
    }

    /** 다시 읽은 repair.yml과 시설 위치로 바꾼다. 이미 열린 화면은 보여 준 견적으로 끝난다. */
    public void reload(RepairSettings settings, LocationRefs locations) {
        this.settings = settings;
        this.locations = locations;
        report();
    }

    private void report() {
        if (settings.statBonusRequested()) {
            plugin.getLogger().warning("[수리] stat-bonus.enabled가 켜져 있지만 repair_3 성공률 보너스는 기획 결정(G-6) 전이라 적용하지 않습니다.");
        }
        plugin.getLogger().info("[수리] " + (settings.enabled() ? "켜짐" : "꺼짐(repair.yml enabled: false)") + ", 시설 "
                + settings.facilities().keySet() + ", 수리보호권 " + (settings.protectionEnabled() ? "켜짐" : "꺼짐")
                + ", 일반 시설 결제 " + (payments == null ? "불가(MeowEco 확인 필요)" : "가능"));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(ADMIN)) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }
        if (args.length != 3 || !args[0].equalsIgnoreCase("open")) {
            return false;
        }
        var facility = settings.facilities().get(args[1].toLowerCase(Locale.ROOT));
        if (facility == null) {
            sender.sendMessage("알 수 없는 수리 시설입니다: " + args[1] + " (" + String.join(", ", settings.facilities().keySet()) + ")");
            return true;
        }
        var player = plugin.getServer().getPlayerExact(args[2]);
        if (player == null) {
            sender.sendMessage("접속 중인 플레이어가 아닙니다: " + args[2]);
        } else if (!settings.enabled()) {
            messages.send(player, "repair.disabled");
        } else if (!gate.accepting()) {
            messages.show(player, gate.refusal());
        } else if (!near(player, facility)) {
            messages.send(player, "repair.too-far");
        } else {
            openSelect(player, facility);
        }
        return true;
    }

    /** 시설에 지점(refs)이 정해져 있으면 그 중 한 곳에서 open-distance 안에 있어야 한다. 없으면 거리를 보지 않는다. */
    private boolean near(Player player, Facility facility) {
        if (facility.refs().isEmpty()) {
            return true;
        }
        double limit = settings.openDistance() * settings.openDistance();
        for (var ref : facility.refs().stream().flatMap(each -> locations.all(each).stream()).toList()) {
            var location = locations.location(ref, "repair.yml " + facility.id() + ".refs");
            if (location.isPresent() && location.get().getWorld() == player.getWorld()
                    && location.get().distanceSquared(player.getLocation()) <= limit) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 화면

    private void openSelect(Player player, Facility facility) {
        var menu = new Menu(Page.SELECT, facility);
        menu.inventory = plugin.getServer().createInventory(menu, SELECT_SIZE, messages.get("repair.title-select"));
        var inventory = player.getInventory();
        int shown = 0;
        // 0~35 소지품, 36~39 방어구, 40 보조 손
        for (int slot = 0; slot <= 40 && shown < SELECT_SIZE - 9; slot++) {
            var stack = inventory.getItem(slot);
            var gear = RepairItems.read(stack, settings.equipment()).orElse(null);
            if (gear == null || gear.durability() >= gear.max()) {
                continue;
            }
            var refusal = refusal(facility, gear, stack);
            var lore = new ArrayList<Component>(gearLines(facility, gear));
            if (refusal == null) {
                lore.add(messages.get("repair.gear-fee", "fee", fee(facility, gear)));
                lore.add(messages.get("repair.select-guide"));
                menu.choices.put(shown, slot);
            } else {
                lore.add(refusal);
            }
            menu.inventory.setItem(shown++, icon(stack, lore));
        }
        if (shown == 0) {
            menu.inventory.setItem(22, button(Material.BARRIER, "repair.select-empty"));
        }
        if (wearablesHere(facility)) {
            menu.inventory.setItem(SELECT_WEARABLES, button(Material.LEATHER_CHESTPLATE, "repair.select-wearables"));
        }
        player.openInventory(menu.inventory);
    }

    private boolean wearablesHere(Facility facility) {
        return wearables != null && facility.id().equals(WEARABLES_FACILITY);
    }

    private void openConfirm(Player player, Facility facility, int slot, boolean protect) {
        var stack = player.getInventory().getItem(slot);
        var gear = RepairItems.read(stack, settings.equipment()).orElse(null);
        if (gear == null || gear.durability() >= gear.max() || refusal(facility, gear, stack) != null) {
            messages.send(player, "repair.gear-changed");
            openSelect(player, facility);
            return;
        }
        var menu = new Menu(Page.CONFIRM, facility);
        menu.target = new Target(slot, gear.customId(), gear.durability(), gear.max(), gear.count());
        boolean canProtect = protectionAvailable(facility);
        menu.protect = canProtect && protect;
        var quote = facility.profile().quote(gear.durability(), gear.max(), gear.count(), menu.protect);
        menu.inventory = plugin.getServer().createInventory(menu, 27, messages.get("repair.title-confirm"));

        var lore = new ArrayList<Component>(gearLines(facility, gear));
        lore.add(messages.get("repair.odds-success", "success", percent(quote.successBp())));
        lore.add(messages.get("repair.odds-preserved", "preserved", percent(quote.preservedBp())));
        lore.add(messages.get(menu.protect ? "repair.odds-protected" : "repair.odds-destroy", "destroy",
                percent(quote.destroyBp())));
        lore.add(facility.agency() ? messages.get("repair.payer-agency", "agency", agencyName(facility.id()))
                : messages.get("repair.payer-self"));
        menu.inventory.setItem(CONFIRM_GEAR, icon(stack, lore));
        menu.inventory.setItem(CONFIRM_OK, button(Material.EMERALD, "repair.button-confirm", "fee", quote.fee()));
        menu.inventory.setItem(CONFIRM_BACK, button(Material.ARROW, "repair.button-back"));
        if (canProtect) {
            int held = CustomItems.count(player, settings.protectionItem());
            var toggle = button(menu.protect ? Material.ENCHANTED_BOOK : Material.BOOK,
                    menu.protect ? "repair.protect-on" : "repair.protect-off", "held", held);
            toggle.editMeta(meta -> meta.lore(List.of(messages.get("repair.protect-guide").decoration(TextDecoration.ITALIC, false))));
            menu.inventory.setItem(CONFIRM_PROTECT, toggle);
        }
        player.openInventory(menu.inventory);
    }

    private boolean protectionAvailable(Facility facility) {
        return settings.protectionEnabled() && facility.profile().protectionAllowed();
    }

    /** 이 시설이 받을 수 없는 장비면 그 이유 문구, 받을 수 있으면 null (REPAIR-REQ-003/004/062). */
    private Component refusal(Facility facility, Gear gear, ItemStack stack) {
        if (stack.getAmount() != 1) {
            return messages.get("repair.refuse-stack");
        }
        if (facility.agency()) {
            return facility.id().equals(gear.agency()) ? null
                    : messages.get("repair.refuse-wrong-agency", "agency", agencyName(facility.id()));
        }
        return gear.agency() == null ? null : messages.get("repair.refuse-agency-only");
    }

    private Component agencyName(String id) {
        return messages.get("repair.agency." + id);
    }

    private long fee(Facility facility, Gear gear) {
        return facility.profile().quote(gear.durability(), gear.max(), gear.count(), false).fee();
    }

    private List<Component> gearLines(Facility facility, Gear gear) {
        var profile = facility.profile();
        var tier = RepairTier.of(gear.durability(), gear.max(), profile.greenMin(), profile.yellowMin());
        return List.of(
                messages.get("repair.gear-durability", "current", gear.durability(), "max", gear.max(), "tier",
                        messages.get("repair.tier." + tier.key())),
                messages.get("repair.gear-count", "count", gear.count()));
    }

    private ItemStack icon(ItemStack stack, List<Component> lore) {
        var icon = stack.clone();
        icon.setAmount(1);
        icon.editMeta(meta -> meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList()));
        return icon;
    }

    private ItemStack button(Material material, String key, Object... values) {
        var item = new ItemStack(material);
        item.editMeta(meta -> meta.displayName(messages.get(key, values).decoration(TextDecoration.ITALIC, false)));
        return item;
    }

    /** 만분율(0.01%) → "50" 또는 "24.5" 같은 퍼센트 문자열. */
    static String percent(int basisPoints) {
        var text = String.format(Locale.ROOT, "%.2f", basisPoints / 100.0);
        return text.contains(".") ? text.replaceAll("0+$", "").replaceAll("\\.$", "") : text;
    }

    // ---------------------------------------------------------------- 클릭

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
        // 화면이 열려 있는 동안 소지품도 옮길 수 없다: 확인한 장비와 확정할 장비가 같게 유지된다.
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != menu.inventory
                || processing.containsKey(player.getUniqueId())) {
            return;
        }
        int slot = event.getRawSlot();
        if (menu.page == Page.SELECT) {
            if (slot == SELECT_WEARABLES && wearablesHere(menu.facility)) {
                wearables.accept(player);
                return;
            }
            var inventorySlot = menu.choices.get(slot);
            if (inventorySlot != null) {
                openConfirm(player, menu.facility, inventorySlot, false);
            }
            return;
        }
        switch (slot) {
            case CONFIRM_BACK -> openSelect(player, menu.facility);
            case CONFIRM_PROTECT -> {
                if (protectionAvailable(menu.facility)) {
                    openConfirm(player, menu.facility, menu.target.slot(), !menu.protect);
                }
            }
            case CONFIRM_OK -> confirm(player, menu);
            default -> { }
        }
    }

    /**
     * 결제가 진행 중인데 화면을 닫으면 다음 틱에 같은 화면을 다시 연다 (결제가 끝나면 {@link #afterFinish}가 처리한다).
     * 닫힌 채 장비를 옮기면 반영 직전 검증에서 어긋나 환불·취소되므로 돈이 새지는 않지만, 그 번거로움을 줄인다.
     */
    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof Menu menu) || event.getReason() != InventoryCloseEvent.Reason.PLAYER
                || !(event.getPlayer() instanceof Player player) || processing.get(player.getUniqueId()) != menu) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && processing.get(player.getUniqueId()) == menu
                    && player.getOpenInventory().getTopInventory().getHolder() != menu) {
                player.openInventory(menu.inventory);
            }
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (processing.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        if (processing.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    // ---------------------------------------------------------------- 확정

    private void confirm(Player player, Menu menu) {
        var id = player.getUniqueId();
        if (!settings.enabled()) {
            messages.send(player, "repair.disabled");
            return;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        if (processing.putIfAbsent(id, menu) != null) {
            messages.send(player, "repair.busy");
            return;
        }
        if (tasks.busy(id)) {
            processing.remove(id);
            messages.send(player, "repair.busy");
            return;
        }
        var facility = menu.facility;
        try {
            var check = verify(player, menu);
            if (check == null) {
                processing.remove(id);
                openSelect(player, facility);
                return;
            }
            if (facility.agency()) {
                chargeAgency(player, menu, check);
            } else {
                chargePlayer(player, menu, check);
            }
        } catch (RuntimeException e) {
            processing.remove(id);
            throw e;
        }
    }

    /** 확정 직전 검증: 장비가 확인한 그대로이고, 보호권이 있는지. 어긋나면 사유를 알리고 null. */
    private RepairQuote verify(Player player, Menu menu) {
        var stack = player.getInventory().getItem(menu.target.slot());
        var gear = RepairItems.read(stack, settings.equipment()).orElse(null);
        if (gear == null || !menu.target.matches(gear) || refusal(menu.facility, gear, stack) != null) {
            messages.send(player, "repair.gear-changed");
            return null;
        }
        var quote = menu.facility.profile().quote(gear.durability(), gear.max(), gear.count(),
                menu.protect && protectionAvailable(menu.facility));
        if (quote == null) {
            messages.send(player, "repair.gear-changed");
            return null;
        }
        if (quote.ticketsRequired() > 0 && CustomItems.count(player, settings.protectionItem()) < quote.ticketsRequired()) {
            messages.send(player, "repair.no-ticket");
            return null;
        }
        return quote;
    }

    /**
     * 결과 반영: 장비·보호권을 다시 확인하고 난수를 한 번 굴려 적용한다. 메인 스레드.
     * 확인에서 어긋나면 아무것도 바꾸지 않고 {@link ItemUntouchedException}(환불 대상)을 던진다. 장비를 바꾼 뒤의 실패는 다른
     * 예외이며 돈을 돌려주지 않는다 (보류).
     */
    private Applied applyNow(Player player, Menu menu, RepairQuote quote) {
        var stack = player.getInventory().getItem(menu.target.slot());
        var gear = RepairItems.read(stack, settings.equipment()).orElse(null);
        if (gear == null || !menu.target.matches(gear) || stack.getAmount() != 1) {
            throw new ItemUntouchedException("장비가 확인 때와 다릅니다");
        }
        if (quote.ticketsRequired() > 0 && CustomItems.count(player, settings.protectionItem()) < quote.ticketsRequired()) {
            throw new ItemUntouchedException("수리보호권이 부족합니다");
        }
        var name = stack.effectiveName();
        var outcome = quote.roll(ThreadLocalRandom.current());
        var resolution = RepairResolution.of(outcome, gear.durability(), gear.max(), gear.count());
        // 보호권은 장비를 바꾸기 전에 쓴다: 장비를 바꾼 뒤 차감이 실패하면 보호받은 결과만 남는 무료 보호가 된다 (QA 2026-12-18).
        // 여기서 실패해도 확인 뒤의 실패(보류)로 처리돼 돈을 돌려주지 않는다.
        if (resolution.tickets() > 0) {
            CustomItems.take(player, Map.of(settings.protectionItem(), resolution.tickets()));
        }
        if (resolution.destroyed()) {
            player.getInventory().setItem(menu.target.slot(), null);
        } else {
            RepairItems.apply(stack, resolution);
            player.getInventory().setItem(menu.target.slot(), stack);
        }
        player.saveData();
        plugin.getLogger().info("[수리] player=" + player.getUniqueId() + ", facility=" + menu.facility.id() + ", item="
                + (gear.customId().isEmpty() ? stack.getType() : gear.customId()) + ", durability=" + gear.durability() + "/"
                + gear.max() + ", count=" + gear.count() + ", fee=" + quote.fee() + ", protect=" + quote.protectionUsed()
                + ", outcome=" + outcome);
        return new Applied(outcome, name);
    }

    private record Applied(RepairOutcome outcome, Component item) {}

    private void report(Player player, Applied applied, long fee) {
        var key = switch (applied.outcome()) {
            case SUCCESS -> "repair.result-success";
            case PRESERVED -> "repair.result-preserved";
            case DESTROYED -> "repair.result-destroyed";
            case PROTECTED -> "repair.result-protected";
        };
        messages.send(player, key, "item", applied.item(), "fee", fee);
    }

    private void afterFinish(Player player, Menu menu) {
        processing.remove(player.getUniqueId());
        if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == menu) {
            openSelect(player, menu.facility);
        }
    }

    // 일반 시설: 영수증 결제 → 출금 확인 뒤 반영 → 기록

    private void chargePlayer(Player player, Menu menu, RepairQuote quote) {
        var id = player.getUniqueId();
        if (payments == null || !payments.paymentsAvailable() || currency.isEmpty()) {
            messages.send(player, "repair.unavailable");
            processing.remove(id);
            return;
        }
        var request = new RepairPaymentService.Request(id, menu.facility.id(), menu.target.customId(),
                menu.target.count(), BigDecimal.valueOf(quote.fee()), currency);
        tasks.run(player, connection -> payments.start(connection, request), start -> {
            if (start instanceof Start.Started started) {
                settle(player, menu, quote, started);
            } else {
                messages.send(player, "repair.busy");
                processing.remove(id);
            }
        }, () -> {
            processing.remove(id);
            messages.send(player, "repair.unavailable");
        });
    }

    private void settle(Player player, Menu menu, RepairQuote quote, Start.Started started) {
        var id = player.getUniqueId();
        var applied = new AtomicReference<Applied>();
        var settlement = payments.settle(started, new RepairPaymentService.Delivery() {
            @Override
            public boolean online() {
                return player.isOnline();
            }

            @Override
            public String apply() {
                var result = applyNow(player, menu, quote);
                applied.set(result);
                return result.outcome().name();
            }
        });
        switch (settlement) {
            case Settlement.Applied ignored -> report(player, applied.get(), quote.fee());
            case Settlement.Cancel ignored -> messages.send(player, "repair.cancelled", "fee", quote.fee());
            case Settlement.Refund refund -> {
                // 안내는 환불 결과를 본 뒤에 한다 (QA D-R3: 환불 미확인이면 보류).
                plugin.getLogger().warning("[수리] 장비를 바꾸지 못해 수리비를 환불합니다: player=" + id + ", tx=" + started.txId()
                        + ", reason=" + refund.reason());
            }
            case Settlement.Hold hold -> {
                messages.send(player, "repair.held");
                plugin.getLogger().severe("[수리] 결제 보류(운영진 확인 필요): player=" + id + ", tx=" + started.txId() + ", reason="
                        + hold.reason() + ", fee=" + quote.fee() + ", note=" + hold.note());
            }
        }
        tasks.run(id, connection -> payments.record(connection, started, settlement), result -> {
            if (settlement instanceof Settlement.Refund) {
                messages.show(player, result == RepairPaymentService.Result.REFUNDED
                        ? messages.get("repair.refunded", "fee", quote.fee()) : messages.get("repair.held"));
            }
            afterFinish(player, menu);
        }, () -> {
            plugin.getLogger().severe("[수리] 결과 기록 실패(거래 점검 필요): player=" + id + ", tx=" + started.txId()
                    + ", settlement=" + settlement);
            messages.send(player, "repair.record-failed");
            afterFinish(player, menu);
        });
    }

    // 기관 NPC: 기관 예산 차감 → 반영 → 실패하면 되돌리기

    private void chargeAgency(Player player, Menu menu, RepairQuote quote) {
        var id = player.getUniqueId();
        var account = menu.facility.account();
        var refKey = "repair:" + id + ":" + UUID.randomUUID();
        long fee = quote.fee();
        var note = menu.facility.id() + " " + menu.target.customId() + " " + player.getName();
        tasks.run(player, connection -> budget.charge(connection, account, fee, refKey, note, System.currentTimeMillis()),
                charged -> {
                    if (!charged.charged()) {
                        messages.send(player, charged.result() == RepairBudget.Charge.NO_ACCOUNT
                                ? "repair.agency-no-account" : "repair.agency-failed");
                        afterFinish(player, menu);
                        return;
                    }
                    alerts.changed(account, charged.balanceAfter(), -fee);
                    try {
                        if (!player.isOnline()) {
                            throw new ItemUntouchedException("플레이어가 나갔습니다");
                        }
                        report(player, applyNow(player, menu, quote), fee);
                    } catch (ItemUntouchedException e) {
                        // 장비를 바꾸기 전이라 예산을 되돌려도 안전하다.
                        plugin.getLogger().warning("[수리] 기관 수리 반영 안 됨, 예산을 되돌립니다: " + refKey + " " + e.getMessage());
                        messages.send(player, "repair.agency-failed");
                        undo(id, account, fee, refKey, note);
                    } catch (RuntimeException e) {
                        // 장비를 바꾼 뒤의 실패: 되돌리면 공짜 수리가 되므로 예산은 두고 운영진이 확인한다.
                        plugin.getLogger().log(java.util.logging.Level.SEVERE, "[수리] 기관 수리 반영 중 실패(장비 상태 확인 필요, 예산 미반환): "
                                + refKey + " player=" + id + " fee=" + fee, e);
                        messages.send(player, "repair.record-failed");
                    }
                    afterFinish(player, menu);
                }, () -> {
                    plugin.getLogger().severe("[수리] 기관 예산 차감 결과를 확인하지 못했습니다(장부 확인 필요): " + refKey);
                    messages.send(player, "repair.agency-failed");
                    processing.remove(id);
                });
    }

    private void undo(UUID id, String account, long fee, String refKey, String note) {
        tasks.run(id, connection -> budget.undo(connection, account, fee, refKey, note, System.currentTimeMillis()),
                done -> { }, () -> plugin.getLogger().severe("[수리] 기관 예산 되돌리기 실패, 수동 보정 필요: " + refKey + " " + fee));
    }
}
