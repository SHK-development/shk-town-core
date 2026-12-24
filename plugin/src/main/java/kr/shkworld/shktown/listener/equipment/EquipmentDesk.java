package kr.shkworld.shktown.listener.equipment;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.equipment.EquipmentRules;
import kr.shkworld.shktown.core.equipment.EquipmentRules.Result;
import kr.shkworld.shktown.core.equipment.EquipmentState;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.OwnNotice;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.equipment.EquipmentItems.Gear;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.equipment.EquipmentService.Held;
import kr.shkworld.shktown.service.equipment.EquipmentTooltip;
import kr.shkworld.shktown.service.equipment.GearTray;
import kr.shkworld.shktown.service.equipment.GearTray.Spot;
import kr.shkworld.shktown.service.repair.RepairPaymentService.ItemUntouchedException;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * 장비 하나를 골라 바꾸는 화면 (equipment.md 1.3·1.5·1.6): 의류·악세사리 수리와 인첸트 제거(수리 스테이션), 부활권 사용(아이템을 들고
 * 우클릭). 인첸트와 개조를 붙이는 창은 {@link GearBench}다. 모두 장비 선택 → 확인 → 확정이고, 확정할 때 장비가 확인한 그대로인지 다시 본다.
 *
 * <p>수리와 인첸트 제거만 돈이 든다. 도구 수리({@link kr.shkworld.shktown.listener.repair.RepairStation})와 같은 영수증 결제를 써서 출금이
 * 확인된 뒤에만 장비를 바꾸고, 장비가 달라졌으면 환불한다. 부활은 같은 틱 안에서 부활권을 쓰고 장비를 바꾼다.
 */
public final class EquipmentDesk implements Listener {
    private static final int SELECT_SIZE = 54;
    private static final int CONFIRM_SIZE = 27;
    private static final int BACK = 11;
    private static final int GEAR = 13;
    private static final int CONFIRM = 15;
    private static final int TO_REPAIR = 21;
    private static final int TICKET = 22;
    private static final int TO_REMOVE = 23;

    private enum Mode {
        REPAIR, REMOVE, REVIVE;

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
     * @param item 부활에 쓰는 아이템 ID. 수리 스테이션이면 null
     */
    private record Work(Mode mode, String item) {}

    /**
     * 확인 화면에 보여 준 값. 확정할 때 달라졌으면 다시 보여 준다.
     *
     * @param ticket 올려 둔 보호권의 아이템 ID, 없으면 빈 글. 최대 내구도 감소를 실제로 막았을 때만 1장을 쓴다 (ENCH-REQ-030)
     */
    private record Quote(UUID uid, EquipmentState state, long fee, double success, String ticket) {}

    /** 이 창은 안내를 자기 제목으로 보여 준다 ({@code MenuNotice}가 건너뛴다). */
    public static boolean owns(InventoryHolder holder) {
        return holder instanceof Menu;
    }

    private static final class Menu implements InventoryHolder, OwnNotice {
        private final Work work;
        /** 선택 화면: 칸 → 장비 번호 */
        private final Map<Integer, UUID> choices = new HashMap<>();
        /** 확인 화면이면 값이 있다 */
        private Quote quote;
        private Inventory inventory;
        private final int noticedAt;

        private Menu(Work work, Component notice) {
            this.work = work;
            this.noticedAt = notice == null ? -1 : Bukkit.getCurrentTick();
        }

        @Override
        public int noticedAt() {
            return noticedAt;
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
    private final GearPayments payments;
    private final GearTray tray;
    private final Predicate<UUID> premium;
    private final BuffLookup buffs;
    /** 결제 중인 플레이어와 그 화면. 끝날 때까지 두 번째 확정, 화면 닫기, 버리기를 막는다. */
    private final Map<UUID, Menu> processing = new ConcurrentHashMap<>();
    /** 이 화면에서 저 화면으로 바꾸는 중. 이때 닫히는 옛 화면은 올려 둔 보호권을 돌려주지 않는다. */
    private final Set<UUID> switching = new HashSet<>();

    public EquipmentDesk(JavaPlugin plugin, Messages messages, EquipmentService equipment, ServiceGate gate,
                         GearPayments payments, Predicate<UUID> premium, BuffLookup buffs) {
        this.plugin = plugin;
        this.messages = messages;
        this.equipment = equipment;
        this.gate = gate;
        this.payments = payments;
        this.tray = equipment.tray();
        this.premium = premium;
        this.buffs = buffs;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** 의류·악세사리 수리를 연다. 수리 스테이션 화면이 거리와 운영 여부를 확인한 뒤 부른다. */
    public void openRepair(Player player) {
        select(player, new Work(Mode.REPAIR, null));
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
        return item != null && item.equals(equipment.config().reviveItem()) ? new Work(Mode.REVIVE, item) : null;
    }

    // ---------------------------------------------------------------- 선택 화면

    private void select(Player player, Work work) {
        select(player, work, null);
    }

    /** @param notice 제목에 보일 결과나 실패 이유. 창이 열려 있으면 채팅을 읽을 수 없어 제목으로 알린다. 없으면 null */
    private void select(Player player, Work work, Component notice) {
        tray.giveBack(player, Spot.TICKET);
        var menu = new Menu(work, notice);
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
            menu.inventory.setItem(shown++, GearBench.described(held.item(), lines));
        }
        if (shown == 0) {
            menu.inventory.setItem(22, button(Material.BARRIER, messages.get("equipment-desk.nothing"), List.of()));
        }
        show(player, menu);
    }

    private void show(Player player, Menu menu) {
        switching.add(player.getUniqueId());
        try {
            player.openInventory(menu.inventory);
        } finally {
            switching.remove(player.getUniqueId());
        }
        if (player.getOpenInventory().getTopInventory().getHolder(false) != menu) {
            tray.giveBack(player, Spot.TICKET);
        }
    }

    /** 목록에 보일 장비. 부활은 파괴된 장비만, 나머지는 파괴되지 않은 장비만 본다. */
    private static boolean listed(Work work, Gear gear) {
        if (work.mode() == Mode.REVIVE) {
            return gear.broken() && !gear.handheld();
        }
        return !gear.broken() && (work.mode() != Mode.REPAIR || repairable(gear) || gear.state().enchant() != null);
    }

    /** 여기서 수리하는 장비인가. 휴대 장비는 도구 수리에서 고친다. */
    private static boolean repairable(Gear gear) {
        return !gear.handheld() && gear.state().repairable();
    }

    /** 이 일을 할 수 없는 장비면 이유 문구의 키, 할 수 있으면 null. */
    private String refusal(Work work, Gear gear) {
        var state = gear.state();
        if (!gear.type().durable() || (work.mode() == Mode.REVIVE) != state.broken()) {
            return "equipment-desk.refuse-changed";
        }
        return switch (work.mode()) {
            case REPAIR -> gear.handheld() ? "equipment-desk.refuse-tool" : state.repairable() ? null : "equipment-desk.refuse-full";
            case REMOVE -> state.enchant() != null ? null : "equipment-desk.refuse-no-enchant";
            case REVIVE -> state.revivable() ? null : "equipment-desk.refuse-dead";
        };
    }

    // ---------------------------------------------------------------- 확인 화면

    private Quote quote(Player player, Work work, Gear gear) {
        if (!work.mode().paid()) {
            return new Quote(gear.uid(), gear.state(), 0, 100, "");
        }
        var service = equipment.config().services().get(gear.type().category());
        var ticket = tray.get(player, Spot.TICKET);
        return new Quote(gear.uid(), gear.state(), service.fee(premium.test(player.getUniqueId())),
                service.successRate(buffs.total(player.getUniqueId(), BuffEffect.SUCCESS_REPAIR)), ticket == null ? "" : CustomItems.id(ticket));
    }

    /** 이 일에 쓸 수 있는 보호권인가: 수리는 둘 중 하나, 인첸트 제거는 내구도 보호권만 (ENCH-REQ-030). */
    private boolean protects(Work work, String ticket) {
        var items = equipment.options().items();
        return !ticket.isEmpty() && (ticket.equals(items.durabilityProtection())
                || work.mode() == Mode.REPAIR && ticket.equals(items.repairProtection()));
    }

    private void confirmPage(Player player, Work work, UUID uid) {
        confirmPage(player, work, uid, null);
    }

    private void confirmPage(Player player, Work work, UUID uid, Component notice) {
        var held = equipment.held(player, uid).orElse(null);
        if (held != null && work.mode() == Mode.REPAIR && !repairable(held.gear()) && held.gear().state().enchant() != null) {
            work = new Work(Mode.REMOVE, null); // 내구도가 가득한 장비와 휴대 장비는 인첸트 제거만 할 수 있다
        }
        if (held == null || refusal(work, held.gear()) != null) {
            messages.send(player, "equipment-desk.changed");
            select(player, start(work), notice("changed"));
            return;
        }
        var gear = held.gear();
        var ticket = tray.get(player, Spot.TICKET);
        if (ticket != null && !protects(work, CustomItems.id(ticket))) {
            tray.giveBack(player, Spot.TICKET);
        }
        var menu = new Menu(work, notice);
        menu.quote = quote(player, work, gear);
        menu.inventory = plugin.getServer().createInventory(menu, CONFIRM_SIZE, notice == null
                ? messages.get("equipment-desk.confirm." + work.mode().key()
                        + (work.mode().paid() && messages.showsChances() ? "-chance" : ""), "fee", Won.format(menu.quote.fee()),
                        "success", EquipmentTooltip.number(menu.quote.success()))
                : messages.get("equipment-desk.title-notice." + (work.mode().paid() ? "paid" : "use"), "text", notice));
        menu.inventory.setItem(GEAR, held.item().clone());
        menu.inventory.setItem(BACK, EquipmentMenu.icon("shktown:equip_back", Material.ARROW, messages.get("equipment-desk.back"), List.of()));
        menu.inventory.setItem(CONFIRM, EquipmentMenu.icon("shktown:equip_ok", Material.EMERALD, messages.get("equipment-desk.do-" + work.mode().key(),
                "fee", Won.format(menu.quote.fee())), effect(player, work, gear, menu.quote)));
        if (work.mode().paid()) {
            menu.inventory.setItem(TO_REPAIR, tab("shktown:equip_tab_repair", Material.ANVIL, Mode.REPAIR, work.mode(), gear));
            menu.inventory.setItem(TICKET, tray.get(player, Spot.TICKET));
            menu.inventory.setItem(TO_REMOVE, tab("shktown:equip_tab_remove", Material.GRINDSTONE, Mode.REMOVE, work.mode(), gear));
        }
        show(player, menu);
    }

    private ItemStack tab(String id, Material fallback, Mode mode, Mode current, Gear gear) {
        var refusal = refusal(new Work(mode, null), gear);
        return EquipmentMenu.icon(id, fallback, messages.get("equipment-desk.tab-" + mode.key()), List.of(messages.get(mode == current
                ? "equipment-desk.tab-current" : refusal == null ? "equipment-desk.tab-switch" : refusal)));
    }

    /** 확정하면 일어나는 일. 확률을 보이는 설정이면 표시한 그대로 판정한다 (EQUIP-REQ-045). */
    private List<Component> effect(Player player, Work work, Gear gear, Quote quote) {
        var state = gear.state();
        var service = equipment.config().services().get(gear.type().category());
        var lines = new ArrayList<Component>();
        if (work.mode() == Mode.REVIVE) {
            lines.add(messages.get("equipment-desk.effect-revive", "max", state.max(), "next", state.revived().max()));
            return lines;
        }
        if (messages.showsChances()) {
            lines.add(messages.get("equipment-desk.odds-success", "success", EquipmentTooltip.number(quote.success())));
            lines.add(messages.get("equipment-desk.odds-wear", "wear", EquipmentTooltip.number(service.wearRate())));
            lines.add(quote.ticket().isEmpty() ? messages.get("equipment-desk.odds-lost", "lost", equipment.loss(gear))
                    : messages.get("equipment-desk.odds-protected"));
        } else {
            lines.add(EquipmentMenu.risk(messages, gear, equipment.loss(gear), !quote.ticket().isEmpty()));
        }
        var items = equipment.options().items();
        int durability = tickets(player, items.durabilityProtection());
        lines.add(work.mode() == Mode.REMOVE ? messages.get("equipment-desk.held-durability", "durability", durability)
                : messages.get("equipment-desk.held-both", "repair", tickets(player, items.repairProtection()), "durability", durability));
        return lines;
    }

    /** 가진 보호권 수. 올려 둔 것도 센다. */
    private int tickets(Player player, String item) {
        var placed = tray.get(player, Spot.TICKET);
        return CustomItems.count(player, item) + (placed != null && item.equals(CustomItems.id(placed)) ? placed.getAmount() : 0);
    }

    private static ItemStack button(Material material, Component name, List<Component> lines) {
        var item = new ItemStack(material);
        item.editMeta(meta -> {
            meta.displayName(EquipmentMenu.plain(name));
            meta.lore(lines.stream().map(EquipmentMenu::plain).toList());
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
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() == null
                || processing.containsKey(player.getUniqueId())) {
            return;
        }
        boolean own = event.getClickedInventory() != menu.inventory;
        int slot = event.getSlot();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == menu) {
                if (own) {
                    ticket(player, menu, slot);
                } else {
                    click(player, menu, slot);
                }
            }
        });
    }

    /** 확인 화면에서 가방의 보호권을 누르면 그 칸을 통째로 올린다. */
    private void ticket(Player player, Menu menu, int slot) {
        var item = slot < 36 ? player.getInventory().getItem(slot) : null;
        if (menu.quote == null || !menu.work.mode().paid() || processing.containsKey(player.getUniqueId()) || item == null
                || !protects(menu.work, CustomItems.id(item))) {
            return;
        }
        var before = tray.get(player, Spot.TICKET);
        player.getInventory().setItem(slot, null);
        tray.set(player, Spot.TICKET, item);
        if (before != null) {
            equipment.give(player, before);
        }
        confirmPage(player, menu.work, menu.quote.uid());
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
                var next = new Work(mode, null);
                var held = equipment.held(player, menu.quote.uid()).orElse(null);
                if (menu.work.mode().paid() && mode != menu.work.mode() && held != null && refusal(next, held.gear()) == null) {
                    confirmPage(player, next, menu.quote.uid());
                }
            }
            case TICKET -> {
                if (tray.count(player, Spot.TICKET) > 0) {
                    tray.giveBack(player, Spot.TICKET);
                    confirmPage(player, menu.work, menu.quote.uid());
                }
            }
            case CONFIRM -> confirm(player, menu);
            default -> { }
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder(false) instanceof Menu menu) || !(event.getPlayer() instanceof Player player)
                || switching.contains(player.getUniqueId())) {
            return;
        }
        if (event.getReason() != InventoryCloseEvent.Reason.PLAYER || processing.get(player.getUniqueId()) != menu) {
            tray.giveBack(player, Spot.TICKET);
            return;
        }
        // 결제하는 동안에는 닫히지 않는다
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (processing.get(player.getUniqueId()) == menu) {
                show(player, menu);
            } else if (!owns(player.getOpenInventory().getTopInventory().getHolder(false))) {
                tray.giveBack(player, Spot.TICKET); // 다시 열기 전에 결제가 끝났다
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
        return work.mode().paid() ? new Work(Mode.REPAIR, null) : work;
    }

    /** 확인한 그대로인 장비, 달라졌으면 null. */
    private Held verified(Player player, Menu menu) {
        return equipment.held(player, menu.quote.uid())
                .filter(held -> held.gear().state().equals(menu.quote.state()) && refusal(menu.work, held.gear()) == null)
                .orElse(null);
    }

    /** 부활권 1개를 쓰고 바로 되살린다. */
    private void spend(Player player, Menu menu, Held held) {
        var work = menu.work;
        if (CustomItems.count(player, work.item()) < 1) {
            messages.send(player, "equipment-desk.no-item");
            player.closeInventory();
            return;
        }
        var next = held.gear().state().revived();
        CustomItems.take(player, Map.of(work.item(), 1));
        equipment.apply(player, held, next);
        player.saveData();
        log(player, work, held.gear(), next, "아이템 " + work.item());
        messages.send(player, "equipment-desk.done-revive", "item", held.item().effectiveName(), "max", next.max());
        player.closeInventory();
    }

    private void log(Player player, Work work, Gear gear, EquipmentState next, String note) {
        plugin.getLogger().info("[장비] " + work.mode() + " player=" + player.getUniqueId() + ", item=" + gear.type().itemId() + ", uid="
                + gear.uid() + ", " + gear.state() + " → " + next + ", " + note);
    }

    private void charge(Player player, Menu menu) {
        var id = player.getUniqueId();
        if (!payments.available()) {
            messages.send(player, "repair.unavailable");
            again(player, menu, "unavailable");
            return;
        }
        if (payments.busy(player) || processing.putIfAbsent(id, menu) != null) {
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
        var applied = new AtomicReference<Applied>();
        try {
            payments.charge(player, "equipment-" + menu.work.mode().key(), held.gear().type().itemId(),
                    menu.quote.state().durability(), menu.quote.fee(), service.treasury(), txId -> {
                        applied.set(applyPaid(player, menu, service, txId));
                        return applied.get().result().name();
                    }, (outcome, recorded, txId) -> finish(player, menu,
                            paid(player, menu, outcome, recorded, txId, applied.get())));
        } catch (RuntimeException e) {
            processing.remove(id);
            throw e;
        }
    }

    /** 결제 결과를 채팅으로 남기고, 화면 제목에 보일 짧은 결과를 돌려준다. */
    private Component paid(Player player, Menu menu, GearPayments.Outcome outcome, boolean recorded, UUID txId,
                           Applied applied) {
        var notice = switch (outcome) {
            case APPLIED -> report(player, menu, applied);
            case UNAVAILABLE -> told(player, menu, "unavailable");
            case BUSY -> told(player, menu, "busy");
            case CANCELLED -> told(player, menu, "cancelled");
            case REFUNDED -> told(player, menu, "refunded");
            case HELD -> {
                messages.tellPayment(player, txId, "repair.held");
                yield notice("held");
            }
        };
        if (recorded) {
            return notice;
        }
        messages.tellPayment(player, txId, "repair.record-failed");
        return notice("record-failed");
    }

    private Component told(Player player, Menu menu, String key) {
        messages.send(player, switch (key) {
            case "unavailable" -> "repair.unavailable";
            case "busy" -> "repair.busy";
            case "cancelled" -> "repair.cancelled";
            default -> "repair.refunded";
        }, "fee", menu.quote.fee());
        return notice(key);
    }

    /** @param saved 보호권이 최대 내구도 감소를 막았다 */
    private record Applied(Result result, boolean saved, EquipmentState state, Component item) {}

    /** 출금이 확인된 뒤 한 번 판정해 장비에 쓴다. 장비가 달라졌으면 아무것도 바꾸지 않고 환불한다. */
    private Applied applyPaid(Player player, Menu menu, EquipmentRules.Service service, UUID txId) {
        var held = verified(player, menu);
        if (held == null) {
            throw new ItemUntouchedException("장비가 확인 때와 다릅니다");
        }
        var ticket = tray.get(player, Spot.TICKET);
        if (!menu.quote.ticket().equals(ticket == null ? "" : CustomItems.id(ticket))) {
            throw new ItemUntouchedException("보호권이 확인 때와 다릅니다");
        }
        var state = held.gear().state();
        // 화면에 보여 준 성공률로 판정한다: 결제하는 사이 버프가 끝나도 표시와 어긋나지 않는다
        var result = service.roll(menu.quote.success() - service.successRate(), ThreadLocalRandom.current());
        boolean saved = result == Result.WORN && ticket != null;
        var counted = saved ? Result.KEPT : result;
        var next = menu.work.mode() == Mode.REPAIR ? EquipmentRules.repair(state, counted)
                : EquipmentRules.removeEnchant(state, counted, equipment.loss(held.gear()));
        if (saved) {
            tray.set(player, Spot.TICKET, ticket.asQuantity(ticket.getAmount() - 1));
        }
        equipment.apply(player, held, next);
        buffs.spendUse(player.getUniqueId(), BuffEffect.SUCCESS_REPAIR);
        player.saveData();
        log(player, menu.work, held.gear(), next, result + (saved ? "(보호권 " + menu.quote.ticket() + ")" : "") + ", fee=" + menu.quote.fee() + ", tx=" + txId);
        return new Applied(result, saved, next, held.item().effectiveName());
    }

    /** 결과를 채팅으로 남기고, 화면 제목에 보일 짧은 결과를 돌려준다. */
    private Component report(Player player, Menu menu, Applied applied) {
        var key = switch (applied.result()) {
            case SUCCESS -> "done-" + menu.work.mode().key();
            case KEPT -> "failed";
            case WORN -> applied.saved() ? "failed-saved" : applied.state().broken() ? "failed-broken" : "failed-worn";
        };
        int lost = menu.quote.state().max() - applied.state().max();
        messages.send(player, "equipment-desk." + key, "item", applied.item(), "now", applied.state().durability(),
                "max", applied.state().max(), "lost", lost);
        return notice(key, "now", applied.state().durability(), "max", applied.state().max(), "lost", lost);
    }

    /** 결과를 제목에 보여 준다. 같은 일을 더 할 수 있는 장비면 확인 화면에 남고, 아니면 선택 화면으로 돌아간다. */
    private void finish(Player player, Menu menu, Component notice) {
        processing.remove(player.getUniqueId());
        if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder(false) != menu) {
            return;
        }
        var held = equipment.held(player, menu.quote.uid()).orElse(null);
        if (held != null && refusal(menu.work, held.gear()) == null) {
            confirmPage(player, menu.work, menu.quote.uid(), notice);
        } else {
            select(player, start(menu.work), notice);
        }
    }
}
