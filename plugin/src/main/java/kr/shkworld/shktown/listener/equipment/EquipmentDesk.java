package kr.shkworld.shktown.listener.equipment;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.equipment.EquipOption;
import kr.shkworld.shktown.core.equipment.EquipmentRules;
import kr.shkworld.shktown.core.equipment.EquipmentRules.Result;
import kr.shkworld.shktown.core.equipment.EquipmentState;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.equipment.EquipmentItems.Gear;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.equipment.EquipmentService.Held;
import kr.shkworld.shktown.service.equipment.EquipmentTooltip;
import kr.shkworld.shktown.service.repair.RepairPaymentService;
import kr.shkworld.shktown.service.repair.RepairPaymentService.ItemUntouchedException;
import kr.shkworld.shktown.service.repair.RepairPaymentService.Settlement;
import kr.shkworld.shktown.service.repair.RepairPaymentService.Start;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * 장비 하나를 골라 바꾸는 화면 (equipment.md 1.3·1.5·1.6): 의류·악세사리 수리와 인첸트 제거(수리 스테이션), 부활권·인첸트·개조서 사용(아이템을 들고
 * 우클릭). 모두 장비 선택 → 확인 → 확정이고, 확정할 때 장비가 확인한 그대로인지 다시 본다.
 *
 * <p>수리와 인첸트 제거만 돈이 든다. 도구 수리({@link kr.shkworld.shktown.listener.repair.RepairStation})와 같은 영수증 결제를 써서 출금이
 * 확인된 뒤에만 장비를 바꾸고, 장비가 달라졌으면 환불한다. 나머지는 같은 틱 안에서 아이템을 쓰고 장비를 바꾼다.
 */
public final class EquipmentDesk implements Listener {
    private static final int SELECT_SIZE = 54;
    private static final int CONFIRM_SIZE = 27;
    private static final int BACK = 11;
    private static final int GEAR = 13;
    private static final int CONFIRM = 15;
    private static final int TO_REPAIR = 21;
    private static final int TO_REMOVE = 23;

    private enum Mode {
        REPAIR, REMOVE, REVIVE, ENCHANT, MOD;

        /** 수리 스테이션에서 돈을 내는 일. */
        boolean paid() {
            return this == REPAIR || this == REMOVE;
        }

        String key() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /**
     * 무엇을 하는가.
     *
     * @param item   쓰는 아이템 ID (부활권·인첸트·개조서), 수리면 null
     * @param option 인첸트·개조서 ID, 아니면 null
     */
    private record Work(Mode mode, String item, String option) {}

    /** 확인 화면에 보여 준 값. 확정할 때 달라졌으면 다시 보여 준다. */
    private record Quote(UUID uid, EquipmentState state, long fee, double success) {}

    /** 이 창은 안내를 자기 제목으로 보여 준다 ({@code MenuNotice}가 건너뛴다). */
    public static boolean owns(InventoryHolder holder) {
        return holder instanceof Menu;
    }

    private static final class Menu implements InventoryHolder {
        private final Work work;
        /** 선택 화면: 칸 → 장비 번호 */
        private final Map<Integer, UUID> choices = new HashMap<>();
        /** 확인 화면이면 값이 있다 */
        private Quote quote;
        private Inventory inventory;

        private Menu(Work work) {
            this.work = work;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final EquipmentService equipment;
    private final ServiceGate gate;
    private final RepairPaymentService payments;
    private final PlayerTasks tasks;
    private final String currency;
    private final Predicate<UUID> premium;
    private final BuffLookup buffs;
    /** 결제 중인 플레이어와 그 화면. 끝날 때까지 두 번째 확정, 화면 닫기, 버리기를 막는다. */
    private final Map<UUID, Menu> processing = new ConcurrentHashMap<>();

    /** @param payments 영수증 결제. 쓸 수 없으면 null이고 수리만 막힌다 */
    public EquipmentDesk(JavaPlugin plugin, Messages messages, EquipmentService equipment, ServiceGate gate,
                         RepairPaymentService payments, PlayerTasks tasks, String currency, Predicate<UUID> premium,
                         BuffLookup buffs) {
        this.plugin = plugin;
        this.messages = messages;
        this.equipment = equipment;
        this.gate = gate;
        this.payments = payments;
        this.tasks = tasks;
        this.currency = currency;
        this.premium = premium;
        this.buffs = buffs;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** 의류·악세사리 수리를 연다. 수리 스테이션 화면이 거리와 운영 여부를 확인한 뒤 부른다. */
    public void openRepair(Player player) {
        select(player, new Work(Mode.REPAIR, null, null));
    }

    // ---------------------------------------------------------------- 아이템 사용

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if ((event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK)
                || event.useItemInHand() == Event.Result.DENY || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        var work = work(CustomItems.id(event.getItem()));
        if (work == null) {
            return;
        }
        event.setCancelled(true);
        select(event.getPlayer(), work);
    }

    private Work work(String item) {
        if (item == null) {
            return null;
        }
        var config = equipment.config();
        if (item.equals(config.reviveItem())) {
            return new Work(Mode.REVIVE, item, null);
        }
        for (var enchant : config.enchants().values()) {
            if (item.equals(enchant.item())) {
                return new Work(Mode.ENCHANT, item, enchant.id());
            }
        }
        for (var mod : config.mods().values()) {
            if (item.equals(mod.item())) {
                return new Work(Mode.MOD, item, mod.id());
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 선택 화면

    private void select(Player player, Work work) {
        select(player, work, null);
    }

    /** @param notice 제목에 보일 결과나 실패 이유. 창이 열려 있으면 채팅을 읽을 수 없어 제목으로 알린다. 없으면 null */
    private void select(Player player, Work work, Component notice) {
        var menu = new Menu(work);
        menu.inventory = plugin.getServer().createInventory(menu, SELECT_SIZE, notice == null
                ? messages.get("equipment-desk.select." + work.mode().key()) : messages.get("equipment-desk.title-notice.select", "text", notice));
        int shown = 0;
        for (var held : equipment.held(player)) {
            if (shown >= SELECT_SIZE || !listed(work, held.gear())) {
                continue;
            }
            var refusal = work.mode() == Mode.REPAIR && held.gear().state().enchant() != null ? null : refusal(work, held.gear());
            if (refusal == null) {
                menu.choices.put(shown, held.gear().uid());
            }
            var lines = new ArrayList<Component>();
            if (held.worn() != null) {
                lines.add(messages.get("equipment-desk.worn"));
            }
            lines.add(messages.get(refusal == null ? "equipment-desk.choose" : refusal));
            menu.inventory.setItem(shown++, icon(held.item(), lines));
        }
        if (shown == 0) {
            menu.inventory.setItem(22, button(Material.BARRIER, messages.get("equipment-desk.nothing"), null));
        }
        player.openInventory(menu.inventory);
    }

    /** 목록에 보일 장비. 부활은 파괴된 장비만, 나머지는 파괴되지 않은 장비만 본다. */
    private static boolean listed(Work work, Gear gear) {
        return (work.mode() == Mode.REVIVE) == gear.broken()
                && (work.mode() != Mode.REPAIR || gear.state().repairable() || gear.state().enchant() != null);
    }

    /** 이 일을 할 수 없는 장비면 이유 문구의 키, 할 수 있으면 null. */
    private String refusal(Work work, Gear gear) {
        var state = gear.state();
        if (!gear.type().durable() || (work.mode() == Mode.REVIVE) != state.broken()) {
            return "equipment-desk.refuse-changed";
        }
        return switch (work.mode()) {
            case REPAIR -> state.repairable() ? null : "equipment-desk.refuse-full";
            case REMOVE -> state.enchant() != null ? null : "equipment-desk.refuse-no-enchant";
            case REVIVE -> state.revivable() ? null : "equipment-desk.refuse-dead";
            case ENCHANT -> {
                var enchant = equipment.config().enchants().get(work.option());
                yield enchant == null ? "equipment-desk.refuse-changed"
                        : enchant.category() != gear.type().category() ? "equipment-desk.refuse-category"
                        : state.enchant() != null ? "equipment-desk.refuse-enchanted" : null;
            }
            case MOD -> {
                var mod = equipment.config().mods().get(work.option());
                yield mod == null ? "equipment-desk.refuse-changed"
                        : mod.slots().stream().noneMatch(gear.type().slots()::contains) ? "equipment-desk.refuse-slot" : null;
            }
        };
    }

    // ---------------------------------------------------------------- 확인 화면

    private Quote quote(Player player, Work work, Gear gear) {
        if (!work.mode().paid()) {
            return new Quote(gear.uid(), gear.state(), 0, 100);
        }
        var service = equipment.config().services().get(gear.type().category());
        return new Quote(gear.uid(), gear.state(), service.fee(premium.test(player.getUniqueId())),
                service.successRate(buffs.total(player.getUniqueId(), BuffEffect.SUCCESS_REPAIR)));
    }

    private void confirmPage(Player player, Work work, UUID uid) {
        confirmPage(player, work, uid, null);
    }

    private void confirmPage(Player player, Work work, UUID uid, Component notice) {
        var held = equipment.held(player, uid).orElse(null);
        if (held != null && work.mode() == Mode.REPAIR && !held.gear().state().repairable() && held.gear().state().enchant() != null) {
            work = new Work(Mode.REMOVE, null, null); // 내구도가 가득한 장비는 인첸트 제거만 할 수 있다
        }
        if (held == null || refusal(work, held.gear()) != null) {
            messages.send(player, "equipment-desk.changed");
            select(player, start(work), notice("changed"));
            return;
        }
        var gear = held.gear();
        var menu = new Menu(work);
        menu.quote = quote(player, work, gear);
        menu.inventory = plugin.getServer().createInventory(menu, CONFIRM_SIZE, notice == null
                ? messages.get("equipment-desk.confirm." + work.mode().key())
                : messages.get("equipment-desk.title-notice." + (work.mode().paid() ? "paid" : "use"), "text", notice));
        menu.inventory.setItem(GEAR, icon(held.item(), effect(work, gear, menu.quote)));
        menu.inventory.setItem(BACK, button(Material.ARROW, messages.get("equipment-desk.back"), null));
        menu.inventory.setItem(CONFIRM, button(Material.EMERALD, messages.get("equipment-desk.do-" + work.mode().key(),
                "fee", menu.quote.fee()), null));
        if (work.mode().paid()) {
            menu.inventory.setItem(TO_REPAIR, tab(Material.ANVIL, Mode.REPAIR, work.mode(), gear));
            menu.inventory.setItem(TO_REMOVE, tab(Material.GRINDSTONE, Mode.REMOVE, work.mode(), gear));
        }
        player.openInventory(menu.inventory);
    }

    private ItemStack tab(Material material, Mode mode, Mode current, Gear gear) {
        var refusal = refusal(new Work(mode, null, null), gear);
        return button(material, messages.get("equipment-desk.tab-" + mode.key()),
                messages.get(mode == current ? "equipment-desk.tab-current" : refusal == null ? "equipment-desk.tab-switch" : refusal));
    }

    /** 확정하면 일어나는 일. 표시한 확률로 그대로 판정한다 (EQUIP-REQ-045). */
    private List<Component> effect(Work work, Gear gear, Quote quote) {
        var state = gear.state();
        var service = equipment.config().services().get(gear.type().category());
        var lines = new ArrayList<Component>();
        lines.add(Component.empty());
        switch (work.mode()) {
            case REPAIR -> lines.add(messages.get("equipment-desk.effect-repair", "now", state.durability(), "next", state.durability() + 1));
            case REMOVE -> lines.add(messages.get("equipment-desk.effect-remove"));
            case REVIVE -> lines.add(messages.get("equipment-desk.effect-revive", "max", state.max(), "next", state.revived().max()));
            case ENCHANT -> lines.add(messages.get("equipment-desk.effect-enchant", "name",
                    equipment.config().enchants().get(work.option()).name()));
            case MOD -> lines.add(messages.get(state.mod() == null ? "equipment-desk.effect-mod" : "equipment-desk.effect-mod-replace",
                    "name", equipment.config().mods().get(work.option()).name()));
        }
        if (work.mode().paid()) {
            lines.add(messages.get("equipment-desk.odds", "success", EquipmentTooltip.number(quote.success()),
                    "wear", EquipmentTooltip.number(service.wearRate())));
            if (state.durability() == 1) {
                lines.add(messages.get("equipment-desk.odds-last"));
            }
        }
        return lines;
    }

    private static ItemStack icon(ItemStack item, List<Component> more) {
        var icon = item.clone();
        icon.editMeta(meta -> {
            var lore = meta.lore() == null ? new ArrayList<Component>() : new ArrayList<>(meta.lore());
            more.forEach(line -> lore.add(line.decoration(TextDecoration.ITALIC, false)));
            meta.lore(lore);
        });
        return icon;
    }

    private static ItemStack button(Material material, Component name, Component line) {
        var item = new ItemStack(material);
        item.editMeta(meta -> {
            meta.displayName(name.decoration(TextDecoration.ITALIC, false));
            if (line != null) {
                meta.lore(List.of(line.decoration(TextDecoration.ITALIC, false)));
            }
        });
        return item;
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
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != menu.inventory
                || processing.containsKey(player.getUniqueId())) {
            return;
        }
        int slot = event.getRawSlot();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == menu) {
                click(player, menu, slot);
            }
        });
    }

    private void click(Player player, Menu menu, int slot) {
        if (menu.quote == null) {
            var uid = menu.choices.get(slot);
            if (uid != null) {
                confirmPage(player, menu.work, uid);
            }
            return;
        }
        switch (slot) {
            case BACK -> select(player, start(menu.work));
            case TO_REPAIR, TO_REMOVE -> {
                var mode = slot == TO_REPAIR ? Mode.REPAIR : Mode.REMOVE;
                var next = new Work(mode, null, null);
                var held = equipment.held(player, menu.quote.uid()).orElse(null);
                if (menu.work.mode().paid() && mode != menu.work.mode() && held != null && refusal(next, held.gear()) == null) {
                    confirmPage(player, next, menu.quote.uid());
                }
            }
            case CONFIRM -> confirm(player, menu);
            default -> { }
        }
    }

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
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            again(player, menu, "closed");
            return;
        }
        var held = verified(player, menu);
        if (held == null || !menu.quote.equals(quote(player, menu.work, held.gear()))) {
            // 장비·프리미엄·버프가 화면을 연 뒤 바뀌었다: 새 값을 보여 주고 다시 확인받는다
            messages.send(player, "equipment-desk.changed");
            again(player, menu, "changed");
            return;
        }
        if (menu.work.mode().paid()) {
            charge(player, menu);
        } else {
            spend(player, menu, held);
        }
    }

    /** 확인 화면을 지금 값으로 다시 열고 이유를 제목에 보여 준다. 이 일을 더 할 수 없는 장비면 선택 화면으로 돌아간다. */
    private void again(Player player, Menu menu, String notice) {
        confirmPage(player, menu.work, menu.quote.uid(), notice(notice));
    }

    private Component notice(String key, Object... values) {
        return messages.get("equipment-desk.notice." + key, values);
    }

    /** 장비를 고르는 첫 화면. 수리와 인첸트 제거는 같은 화면에서 시작한다. */
    private static Work start(Work work) {
        return work.mode().paid() ? new Work(Mode.REPAIR, null, null) : work;
    }

    /** 확인한 그대로인 장비, 달라졌으면 null. */
    private Held verified(Player player, Menu menu) {
        return equipment.held(player, menu.quote.uid())
                .filter(held -> held.gear().state().equals(menu.quote.state()) && refusal(menu.work, held.gear()) == null)
                .orElse(null);
    }

    /** 부활권·인첸트·개조서: 아이템 1개를 쓰고 바로 바꾼다. */
    private void spend(Player player, Menu menu, Held held) {
        var work = menu.work;
        if (CustomItems.count(player, work.item()) < 1) {
            messages.send(player, "equipment-desk.no-item");
            player.closeInventory();
            return;
        }
        var state = held.gear().state();
        var random = ThreadLocalRandom.current();
        var next = switch (work.mode()) {
            case REVIVE -> state.revived();
            case ENCHANT -> state.enchanted(equipment.config().enchants().get(work.option()).roll(random));
            case MOD -> state.modified(equipment.config().mods().get(work.option()).roll(random));
            default -> throw new IllegalStateException(work.mode().name());
        };
        CustomItems.take(player, Map.of(work.item(), 1));
        equipment.apply(player, held, next);
        player.saveData();
        log(player, work, held.gear(), next, "아이템 " + work.item());
        messages.send(player, "equipment-desk.done-" + work.mode().key(), "item", held.item().effectiveName(), "max", next.max(),
                "option", describe(work.mode() == Mode.ENCHANT ? next.enchant() : work.mode() == Mode.MOD ? next.mod() : null));
        player.closeInventory();
    }

    private Component describe(EquipOption option) {
        return option == null ? Component.empty() : equipment.tooltip().buffs(option.buffs());
    }

    private void log(Player player, Work work, Gear gear, EquipmentState next, String note) {
        plugin.getLogger().info("[장비] " + work.mode() + " player=" + player.getUniqueId() + ", item=" + gear.type().itemId() + ", uid="
                + gear.uid() + ", " + gear.state() + " → " + next + ", " + note);
    }

    private void charge(Player player, Menu menu) {
        var id = player.getUniqueId();
        if (payments == null || !payments.paymentsAvailable() || currency.isEmpty()) {
            messages.send(player, "repair.unavailable");
            again(player, menu, "unavailable");
            return;
        }
        if (tasks.busy(id) || processing.putIfAbsent(id, menu) != null) {
            messages.send(player, "repair.busy");
            if (!processing.containsKey(id)) { // 결제 중인 화면은 바꾸지 않는다
                again(player, menu, "busy");
            }
            return;
        }
        var held = verified(player, menu);
        if (held == null) {
            processing.remove(id);
            messages.send(player, "equipment-desk.changed");
            again(player, menu, "changed");
            return;
        }
        var service = equipment.config().services().get(held.gear().type().category());
        var request = new RepairPaymentService.Request(id, "equipment-" + menu.work.mode().key(), held.gear().type().itemId(),
                menu.quote.state().durability(), BigDecimal.valueOf(menu.quote.fee()), currency, service.treasury());
        try {
            tasks.run(player, connection -> payments.start(connection, request), start -> {
                if (start instanceof Start.Started started) {
                    settle(player, menu, service, started);
                } else {
                    messages.send(player, "repair.busy");
                    finish(player, menu, notice("busy"));
                }
            }, () -> {
                messages.send(player, "repair.unavailable");
                finish(player, menu, notice("unavailable"));
            });
        } catch (RuntimeException e) {
            processing.remove(id);
            throw e;
        }
    }

    private void settle(Player player, Menu menu, EquipmentRules.Service service, Start.Started started) {
        var id = player.getUniqueId();
        var outcome = new AtomicReference<Applied>();
        var settlement = payments.settle(started, new RepairPaymentService.Delivery() {
            @Override
            public boolean online() {
                return player.isOnline();
            }

            @Override
            public String apply() {
                outcome.set(applyPaid(player, menu, service, started.txId()));
                return outcome.get().result().name();
            }
        });
        var notice = switch (settlement) {
            case Settlement.Applied ignored -> report(player, menu, outcome.get());
            case Settlement.Cancel ignored -> {
                messages.send(player, "repair.cancelled", "fee", menu.quote.fee());
                yield notice("cancelled");
            }
            case Settlement.Refund refund -> {
                plugin.getLogger().warning("[장비] 장비를 바꾸지 못해 비용을 환불합니다: player=" + id
                        + ", tx=" + started.txId() + ", reason=" + refund.reason());
                yield null; // 환불 결과를 보고 정한다
            }
            case Settlement.Hold hold -> {
                messages.send(player, "repair.held");
                plugin.getLogger().severe("[장비] 결제 보류(운영진 확인 필요): player=" + id + ", tx=" + started.txId() + ", reason="
                        + hold.reason() + ", fee=" + menu.quote.fee() + ", note=" + hold.note());
                yield notice("held");
            }
        };
        tasks.run(id, connection -> payments.record(connection, started, settlement), result -> {
            if (settlement instanceof Settlement.Refund) {
                boolean refunded = result == RepairPaymentService.Result.REFUNDED;
                messages.show(player, refunded ? messages.get("repair.refunded", "fee", menu.quote.fee()) : messages.get("repair.held"));
                finish(player, menu, notice(refunded ? "refunded" : "held"));
            } else {
                finish(player, menu, notice);
            }
        }, () -> {
            plugin.getLogger().severe("[장비] 결과 기록 실패(거래 점검 필요): player=" + id + ", tx=" + started.txId() + ", settlement=" + settlement);
            messages.send(player, "repair.record-failed");
            finish(player, menu, notice("record-failed"));
        });
    }

    private record Applied(Result result, EquipmentState state, Component item) {}

    /** 출금이 확인된 뒤 한 번 판정해 장비에 쓴다. 장비가 달라졌으면 아무것도 바꾸지 않고 환불한다. */
    private Applied applyPaid(Player player, Menu menu, EquipmentRules.Service service, UUID txId) {
        var held = verified(player, menu);
        if (held == null) {
            throw new ItemUntouchedException("장비가 확인 때와 다릅니다");
        }
        var state = held.gear().state();
        // 화면에 보여 준 성공률로 판정한다: 결제하는 사이 버프가 끝나도 표시와 어긋나지 않는다
        var result = service.roll(menu.quote.success() - service.successRate(), ThreadLocalRandom.current());
        var next = menu.work.mode() == Mode.REPAIR ? EquipmentRules.repair(state, result) : EquipmentRules.removeEnchant(state, result);
        equipment.apply(player, held, next);
        buffs.spendUse(player.getUniqueId(), BuffEffect.SUCCESS_REPAIR);
        player.saveData();
        log(player, menu.work, held.gear(), next, result + ", fee=" + menu.quote.fee() + ", tx=" + txId);
        return new Applied(result, next, held.item().effectiveName());
    }

    /** 결과를 채팅으로 남기고, 화면 제목에 보일 짧은 결과를 돌려준다. */
    private Component report(Player player, Menu menu, Applied applied) {
        var key = switch (applied.result()) {
            case SUCCESS -> "done-" + menu.work.mode().key();
            case KEPT -> "failed";
            case WORN -> applied.state().broken() ? "failed-broken" : "failed-worn";
        };
        messages.send(player, "equipment-desk." + key, "item", applied.item(), "now", applied.state().durability(),
                "max", applied.state().max());
        return notice(key, "now", applied.state().durability(), "max", applied.state().max());
    }

    private void finish(Player player, Menu menu, Component notice) {
        processing.remove(player.getUniqueId());
        if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == menu) {
            select(player, start(menu.work), notice);
        }
    }
}
