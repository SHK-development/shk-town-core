package kr.shkworld.shktown.listener.pawn;

import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.pawn.AppraisalRules;
import kr.shkworld.shktown.core.pawn.AppraisalRules.Verdict;
import kr.shkworld.shktown.core.pawn.PawnRules;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.service.transit.TripFareService;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 감정 화면과 진행 (전당포 기획서 12-18 확정 3.라, 감정 라이센스 기획서 12-18 검토 중 3.다·사). 비닐봉지·소형·중형 도난품 중
 * 1개를 올리고 [감정하기]를 누르면 {@link AppraisalRules#seconds()}초 뒤 한 번 판정한다.
 * <ul>
 *   <li>대리 감정(전당포 메뉴): 누구나. 감정료를 시작할 때 영수증 결제로 받고({@value #TX_TYPE}), 판정이 끝나면 확정,
 *       취소되면 전액 환불한다. 기본 확률만, 경험치 없음.</li>
 *   <li>직접 감정(돋보기 우클릭): 감정 라이센스 장착자. 이용료 없음, 등급 보너스, 경험치. [임시] 기획서 검토 중.</li>
 * </ul>
 * 대상·돋보기는 판정 때까지 인벤토리에 그대로 있다 (시작할 때 빼지 않는다). 그래서 취소는 물품을 건드리지 않고, 진행 중
 * 사망·기절로 물품이 사라지면 판정 전 재확인에서 걸러진다 (중복 반환 없음). 진행 중에는 화면을 열어 둬야 하고 제자리에서만
 * 움직일 수 있다. 화면 닫기·접속 종료·사망·기절·순간이동(체포 등)은 취소다. 피격은 취소가 아니다.
 * 모든 상태는 메인 스레드에서만 바꾼다.
 */
public final class AppraisalSessions implements Listener {
    /** 대리 감정료의 거래 유형 = 장부 종류 = 국고 수입원 이름. */
    public static final String TX_TYPE = "PAWN_APPRAISAL";
    /** 거래 구간 키 (플레이어별 미완료 대리 감정 하나). */
    private static final String FEE_KIND = "pawn-appraisal";
    private static final int TICK_PERIOD = 2;

    /** 화면 칸. */
    private static final int[] TARGET_SLOTS = {10, 11, 12};
    private static final int MAGNIFIER_SLOT = 14;
    private static final int START_SLOT = 16;
    private static final int BACK_SLOT = 26;

    public enum Mode { PROXY, DIRECT }

    /** 직접 감정·대리 감정료에 필요한 기능. 없는 것은 null (그 기능만 막는다). */
    public record Services(TripFareService fees, Supplier<ProfessionalProgressRepository> progress,
                           Supplier<Optional<ProfessionConfig>> license, Predicate<UUID> fainted, String currency) {
        public static final Services NONE = new Services(null, () -> null, Optional::empty, id -> false, "");
    }

    /** 감정 조건 (pawnshop.yml). 화면은 열 때의 조건을 끝까지 쓴다: 보여 준 감정료·확률과 실제가 어긋나지 않는다. */
    public record Terms(PawnRules pawn, AppraisalRules appraisal) {}

    private enum Phase { STARTING, RUNNING }

    private final class Screen implements InventoryHolder {
        private final Mode mode;
        private final Terms terms = AppraisalSessions.this.terms;
        private final Inventory inventory;
        /** 직접 감정의 등급 (화면을 열 때 확인한 것, 표시용). */
        private final ProfessionalGrade grade;
        private String selected;

        Screen(Mode mode, ProfessionalGrade grade) {
            this.mode = mode;
            this.grade = grade;
            this.inventory = plugin.getServer().createInventory(this, 27,
                    messages.get(mode == Mode.PROXY ? "pawnshop.title-appraise" : "appraisal.title"));
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class Session {
        private final Screen screen;
        private final String target;
        private Phase phase = Phase.STARTING;
        /** 비동기 결과(결제·라이센스 확인)를 기다리는 중. 이때의 취소는 결과 콜백이 마무리한다. */
        private boolean awaiting = true;
        private boolean cancelled;
        private String cancelReason;
        /** 진행을 시작한 자리. 이동 잠금이 되돌리는 순간이동을 실제 이동과 구분한다. */
        private Location anchor;
        private TripFareService.Start.Started payment;
        private double bonus;
        private ProfessionalGrade grade;
        private BukkitTask timer;
        private int elapsedTicks;

        Session(Screen screen, String target) {
            this.screen = screen;
            this.target = target;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final ServiceGate gate;
    private final BooleanSupplier enabled;
    private Terms terms;
    /** 아이템을 CraftEngine에서 만들 수 있나 (없는 아이템이 걸린 감정은 끈다). */
    private final Predicate<String> available;
    /** 감정 보상 지급 (현금다발 원금 기록 포함). 지급한 것의 표시 목록을 돌려준다. */
    private final BiFunction<Player, Map<String, Integer>, List<String>> give;
    private BuffLookup buffs = BuffLookup.NONE;
    private final PlayerTasks tasks;
    private final Services services;
    /** 대리 감정 화면의 [뒤로] (전당포 첫 화면). */
    private final Consumer<Player> back;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private kr.shkworld.shktown.service.alpha.PlayEvents events = kr.shkworld.shktown.service.alpha.PlayEvents.NONE;

    /**
     * 알파 플레이 이벤트: {@code appraisal_done}({@code <proxy|direct>:<ok|fail>:<경험치>:<진행 틱>:<대상 아이템>}),
     * {@code appraisal_cancel}({@code <이유>:<proxy|direct>:<진행 틱>}, 진행 중 취소만).
     */
    public void playEvents(kr.shkworld.shktown.service.alpha.PlayEvents events) {
        this.events = events == null ? kr.shkworld.shktown.service.alpha.PlayEvents.NONE : events;
    }

    public AppraisalSessions(JavaPlugin plugin, Messages messages, ServiceGate gate, BooleanSupplier enabled, Terms terms,
                             Predicate<String> available,
                             BiFunction<Player, Map<String, Integer>, List<String>> give, PlayerTasks tasks,
                             Services services, Consumer<Player> back) {
        this.plugin = plugin;
        this.messages = messages;
        this.gate = gate;
        this.enabled = enabled;
        this.terms = terms;
        this.available = available;
        this.give = give;
        this.tasks = tasks;
        this.services = services;
        this.back = back;
    }

    /** 직접 감정에 적용할 버프 (core/buffs.md). 대리 감정에는 쓰지 않는다. */
    public void buffs(BuffLookup buffs) {
        this.buffs = buffs;
    }

    /** 다시 읽은 조건으로 바꾼다. 이미 열린 화면과 진행 중인 감정은 이전 조건으로 끝난다. */
    public void terms(Terms terms) {
        this.terms = terms;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /**
     * 서버 종료: 진행 중 감정을 정리한다. 물품은 건드리지 않는다. 종료 중에는 비동기 작업을 예약할 수 없으므로 대리 감정료를
     * 여기서 환불하지 않는다. 직전에 {@code EconomyBootstrap.recordUnfinishedTransactions()}가 끝나지 않은 거래를 종료 기록에
     * 남기고, 다음 시작 때 보류(HELD)로 반영되어 관리자가 {@code /shktx}로 처리한다.
     */
    public void close() {
        for (var entry : new ArrayList<>(sessions.entrySet())) {
            var id = entry.getKey();
            var session = entry.getValue();
            sessions.remove(id);
            if (session.timer != null) {
                session.timer.cancel();
            }
            if (session.payment != null) {
                plugin.getLogger().info("[감정] 종료 중 진행 중이던 대리 감정, 감정료는 종료 기록으로 넘김: tx="
                        + session.payment.txId() + ", player=" + id);
            }
            var player = plugin.getServer().getPlayer(id);
            if (player != null && player.getOpenInventory().getTopInventory().getHolder() == session.screen) {
                player.closeInventory();
            }
        }
    }

    // ---------------------------------------------------------------- 열기

    /** 전당포 대리 감정 화면. */
    public void openProxy(Player player) {
        open(player, new Screen(Mode.PROXY, null));
    }

    /**
     * 같은 화면을 열되 {@code item}을 감정할 물건으로 미리 골라 둔다 ({@code /전당포 개봉}). 시작은 화면의 감정 버튼이고,
     * 감정료·돋보기·확률은 대리 감정 그대로다. 감정 대상이 아니거나 아직 쓸 수 없는 아이템이면 열지 않고 false.
     */
    public boolean openProxy(Player player, String item) {
        if (!terms.appraisal().odds().containsKey(item) || !targetUsable(terms, item)) {
            return false;
        }
        var screen = new Screen(Mode.PROXY, null);
        open(player, screen);
        if (CustomItems.count(player, item) > 0) {
            screen.selected = item;
            draw(player, screen, null);
        }
        return true;
    }

    /** 감정 대상 아이템 ID (명령 탭 완성용). */
    public java.util.Set<String> targets() {
        return terms.appraisal().odds().keySet().stream().filter(item -> targetUsable(terms, item))
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
    }

    /**
     * 돋보기 우클릭: 감정 라이센스 장착자만 직접 감정 화면을 연다. 상자·문처럼 쓰는 블록을 웅크리지 않고 우클릭하면 블록에 넘긴다
     * (웅크리면 감정 화면).
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.useItemInHand() == Event.Result.DENY
                || !terms.appraisal().magnifierItem().equals(CustomItems.id(event.getItem()))) {
            return;
        }
        var block = event.getClickedBlock();
        if (!opensAppraisal(event.getAction(), block != null && block.getType().isInteractable(),
                event.getPlayer().isSneaking())) {
            return;
        }
        event.setCancelled(true);
        var player = event.getPlayer();
        if (!enabled.getAsBoolean()) {
            messages.send(player, "pawnshop.disabled");
            return;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        if (sessions.containsKey(player.getUniqueId())) {
            return;
        }
        withLicense(player, (grade, bonus) -> {
            if (player.isOnline() && !sessions.containsKey(player.getUniqueId())) {
                open(player, new Screen(Mode.DIRECT, grade));
            }
        }, () -> { });
    }

    /** 돋보기 클릭이 감정 화면을 여는가: 우클릭이고, 쓰는 블록을 웅크리지 않고 누른 것이 아닐 때. */
    static boolean opensAppraisal(Action action, boolean interactableBlock, boolean sneaking) {
        return switch (action) {
            case RIGHT_CLICK_AIR -> true;
            case RIGHT_CLICK_BLOCK -> !interactableBlock || sneaking;
            default -> false;
        };
    }

    private void open(Player player, Screen screen) {
        screen.selected = firstHeld(player, screen.terms);
        draw(player, screen, null);
        player.openInventory(screen.inventory);
    }

    private String firstHeld(Player player, Terms terms) {
        return terms.appraisal().odds().keySet().stream().filter(item -> targetUsable(terms, item) && CustomItems.count(player, item) > 0)
                .findFirst().orElse(null);
    }

    /** 화면을 다시 그린다. {@code progress}가 있으면 진행 중 표시. */
    private void draw(Player player, Screen screen, Session progress) {
        var inventory = screen.inventory;
        var appraisal = screen.terms.appraisal();
        inventory.clear();
        int index = 0;
        for (var entry : appraisal.odds().entrySet()) {
            if (index >= TARGET_SLOTS.length) {
                break;
            }
            String item = entry.getKey();
            if (!targetUsable(screen.terms, item)) {
                continue;
            }
            var odds = entry.getValue();
            int held = CustomItems.count(player, item);
            var lore = new ArrayList<Component>();
            lore.add(messages.get("appraisal.target-held", "count", held));
            if (messages.showsChances()) {
                lore.add(messages.get("appraisal.target-odds", "success", percent(odds.success(bonus(screen)))));
                lore.add(messages.get("appraisal.target-failure", "target", percent(odds.destroyTarget()),
                        "magnifier", percent(odds.destroyMagnifier())));
            } else {
                lore.add(messages.get("appraisal.target-risk"));
            }
            if (screen.mode == Mode.DIRECT) {
                lore.add(messages.get("appraisal.target-xp", "success", odds.successXp(), "failure", appraisal.failureXp()));
            }
            boolean selected = item.equals(screen.selected);
            lore.add(messages.get(selected ? "appraisal.target-selected" : held > 0 ? "appraisal.target-select"
                    : "appraisal.target-none"));
            var icon = icon(item, lore);
            if (selected) {
                icon.editMeta(meta -> meta.setEnchantmentGlintOverride(true));
            }
            inventory.setItem(TARGET_SLOTS[index++], icon);
        }
        inventory.setItem(MAGNIFIER_SLOT, icon(appraisal.magnifierItem(), List.of(
                messages.get("appraisal.magnifier-held", "count", CustomItems.count(player, appraisal.magnifierItem())),
                messages.get("appraisal.magnifier-guide"))));
        inventory.setItem(START_SLOT, progress == null ? startButton(screen) : progressButton(progress));
        if (screen.mode == Mode.PROXY) {
            inventory.setItem(BACK_SLOT, button(Material.ARROW, "pawnshop.button-back", List.of()));
        }
    }

    private ItemStack startButton(Screen screen) {
        var seconds = seconds(screen.terms);
        List<Component> lore = screen.mode == Mode.PROXY
                ? List.of(messages.get("appraisal.proxy-guide", "fee", Won.format(screen.terms.appraisal().proxyFee())),
                messages.get("appraisal.hold-still", "seconds", seconds),
                messages.get("appraisal.proxy-cancel", "fee", Won.format(screen.terms.appraisal().proxyFee())))
                : List.of(messages.get(messages.showsChances() ? "appraisal.direct-guide-chance" : "appraisal.direct-guide", "grade", screen.grade == null ? "-" : screen.grade.label(),
                        "bonus", percent(bonus(screen))),
                messages.get("appraisal.hold-still", "seconds", seconds),
                messages.get("appraisal.direct-cancel"));
        return button(Material.SPYGLASS, "appraisal.start", lore);
    }

    private ItemStack progressButton(Session session) {
        int total = totalTicks(session.screen.terms);
        int done = Math.min(session.elapsedTicks, total);
        return button(Material.CLOCK, "appraisal.progress", List.of(messages.get("appraisal.progress-guide")),
                "done", String.format(java.util.Locale.ROOT, "%.1f", done / 20.0), "seconds", seconds(session.screen.terms));
    }

    private double bonus(Screen screen) {
        if (screen.mode != Mode.DIRECT || screen.grade == null) {
            return 0;
        }
        return services.license().get().map(config -> config.bonus(screen.grade)).orElse(0.0);
    }

    // ---------------------------------------------------------------- 클릭

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Screen) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Screen screen)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != screen.inventory) {
            return;
        }
        int slot = event.getRawSlot();
        var running = sessions.get(player.getUniqueId());
        if (slot == BACK_SLOT && screen.mode == Mode.PROXY) {
            // 진행 중이면 화면을 닫는 것과 같다 (취소·환불)
            back.accept(player);
            return;
        }
        if (running != null) {
            // 진행 중 재클릭: 중복 판정·자동 반복을 막는다
            messages.send(player, "appraisal.busy");
            return;
        }
        for (int i = 0; i < TARGET_SLOTS.length; i++) {
            if (TARGET_SLOTS[i] == slot) {
                var item = CustomItems.id(screen.inventory.getItem(slot));
                if (item != null && screen.terms.appraisal().odds().containsKey(item) && CustomItems.count(player, item) > 0) {
                    screen.selected = item;
                    draw(player, screen, null);
                }
                return;
            }
        }
        if (slot == START_SLOT) {
            start(player, screen);
        }
    }

    // ---------------------------------------------------------------- 시작

    private void start(Player player, Screen screen) {
        var id = player.getUniqueId();
        if (!enabled.getAsBoolean()) {
            messages.send(player, "pawnshop.disabled");
            return;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        String target = screen.selected;
        if (target == null || CustomItems.count(player, target) < 1) {
            messages.send(player, "appraisal.no-target");
            return;
        }
        var refusal = shortage(player, screen.terms, target);
        if (refusal != null) {
            messages.show(player, refusal);
            return;
        }
        if (tasks == null || tasks.busy(id)) {
            messages.send(player, tasks == null ? "appraisal.unavailable" : "common.busy");
            return;
        }
        var session = new Session(screen, target);
        if (screen.mode == Mode.PROXY) {
            var fees = services.fees();
            if (fees == null || !fees.paymentsAvailable()) {
                messages.send(player, "common.purchase-unavailable");
                return;
            }
            sessions.put(id, session);
            var request = new TripFareService.Request(id, FEE_KIND, "proxy", "any", screen.terms.appraisal().proxyFee(),
                    services.currency());
            tasks.run(id, connection -> fees.start(connection, request), result -> charged(player, session, result),
                    () -> {
                        sessions.remove(id, session);
                        tell(player, messages.get("appraisal.unavailable"));
                    });
        } else {
            sessions.put(id, session);
            withLicense(player, (grade, bonus) -> {
                session.awaiting = false;
                if (sessions.get(id) != session) {
                    return;
                }
                if (session.cancelled) {
                    sessions.remove(id);
                    return;
                }
                session.grade = grade;
                session.bonus = bonus;
                begin(player, session);
            }, () -> sessions.remove(id, session));
        }
    }

    /** 시작에 부족한 것 (메인 스레드에서 다시 확인할 때도 쓴다). 없으면 null. */
    private Component shortage(Player player, Terms terms, String target) {
        if (!targetUsable(terms, target)) {
            return messages.get("appraisal.unavailable-target");
        }
        if (CustomItems.count(player, target) < 1) {
            return messages.get("appraisal.no-target");
        }
        if (CustomItems.count(player, terms.appraisal().magnifierItem()) < 1) {
            return messages.get("appraisal.no-magnifier");
        }
        int slots = terms.pawn().appraisals().get(target).maxKinds();
        long empty = java.util.Arrays.stream(player.getInventory().getStorageContents())
                .filter(stack -> stack == null || stack.isEmpty()).count();
        if (empty < slots) {
            return messages.get("appraisal.no-space", "slots", slots);
        }
        return null;
    }

    /** 대리 감정료 출금 결과 (메인 스레드). */
    private void charged(Player player, Session session, TripFareService.Start result) {
        var id = player.getUniqueId();
        session.awaiting = false;
        switch (result) {
            case TripFareService.Start.Insufficient ignored -> {
                sessions.remove(id, session);
                tell(player, messages.get("appraisal.insufficient", "fee", Won.format(session.screen.terms.appraisal().proxyFee())));
            }
            case TripFareService.Start.Duplicate ignored -> {
                sessions.remove(id, session);
                tell(player, messages.get("common.busy"));
            }
            case TripFareService.Start.Started started -> {
                var fees = services.fees();
                session.payment = started;
                var early = fees.beforeMove(started);
                if (early.isPresent()) {
                    settle(player, session, early.get());
                    return;
                }
                if (session.cancelled) {
                    // 결제하는 동안 화면을 닫았거나 나갔다
                    settle(player, session, fees.afterMove(started, new TripFareService.Move.Failed(session.cancelReason)));
                    return;
                }
                begin(player, session);
            }
        }
    }

    /** 결제·라이센스 확인이 끝난 뒤 진행을 시작한다. 그 사이 조건이 바뀌었으면 취소(환불)한다. */
    private void begin(Player player, Session session) {
        var refusal = player.isOnline() ? shortage(player, session.screen.terms, session.target) : messages.get("appraisal.no-target");
        if (refusal != null || player.getOpenInventory().getTopInventory().getHolder() != session.screen) {
            if (refusal != null) {
                tell(player, refusal);
            }
            cancel(player.getUniqueId(), refusal != null ? "changed" : "closed");
            return;
        }
        session.phase = Phase.RUNNING;
        session.anchor = player.getLocation();
        session.timer = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> tick(player, session),
                TICK_PERIOD, TICK_PERIOD);
        draw(player, session.screen, session);
    }

    // ---------------------------------------------------------------- 진행

    private void tick(Player player, Session session) {
        var id = player.getUniqueId();
        if (sessions.get(id) != session) {
            session.timer.cancel();
            return;
        }
        if (!player.isOnline()) {
            cancel(id, "quit");
            return;
        }
        if (services.fainted().test(id)) {
            cancel(id, "fainted");
            player.closeInventory();
            return;
        }
        if (player.getOpenInventory().getTopInventory().getHolder() != session.screen) {
            cancel(id, "closed");
            return;
        }
        session.elapsedTicks += TICK_PERIOD;
        if (session.elapsedTicks >= totalTicks(session.screen.terms)) {
            finish(player, session);
        } else if (session.elapsedTicks % 10 == 0) {
            session.screen.inventory.setItem(START_SLOT, progressButton(session));
        }
    }

    private static int totalTicks(Terms terms) {
        return Math.max(TICK_PERIOD, TimeSettings.ticks("appraisal", (int) Math.round(terms.appraisal().seconds() * 20)));
    }

    private static String seconds(Terms terms) {
        return trim(totalTicks(terms) / 20.0);
    }

    private static String trim(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    private static String percent(double value) {
        return trim(Math.round(value * 100) / 100.0);
    }

    /** 판정 (메인 스레드). 판정 직전에 물품·공간을 다시 확인한다: 사라졌으면 판정하지 않고 취소(환불)한다. */
    private void finish(Player player, Session session) {
        var id = player.getUniqueId();
        session.timer.cancel();
        var refusal = shortage(player, session.screen.terms, session.target);
        if (refusal != null) {
            tell(player, refusal);
            cancel(id, "changed");
            return;
        }
        sessions.remove(id);
        var appraisal = session.screen.terms.appraisal();
        var odds = appraisal.odds().get(session.target);
        var table = session.screen.terms.pawn().appraisals().get(session.target);
        var mode = session.screen.mode;
        var work = mode == Mode.DIRECT ? WorkBuffs.of(buffs, id, LicenseType.APPRAISAL) : WorkBuffs.NONE;
        var verdict = AppraisalRules.judge(odds, table, mode == Mode.DIRECT ? session.bonus : 0, work, ThreadLocalRandom.current());
        var magnifier = appraisal.magnifierItem();
        String targetName = CustomItems.displayName(session.target);
        List<String> got = List.of();
        switch (verdict) {
            case Verdict.Success success -> {
                CustomItems.take(player, new HashMap<>(Map.of(session.target, 1)));
                CustomItems.take(player, new HashMap<>(Map.of(magnifier, 1)));
                got = give.apply(player, success.rewards());
            }
            case Verdict.Failure failure -> {
                if (failure.targetDestroyed()) {
                    CustomItems.take(player, new HashMap<>(Map.of(session.target, 1)));
                }
                if (failure.magnifierDestroyed()) {
                    CustomItems.take(player, new HashMap<>(Map.of(magnifier, 1)));
                }
            }
        }
        player.saveData();
        int xp = mode == Mode.DIRECT ? work.experience(appraisal.experience(session.target, verdict)) : 0;
        events.record(player, "appraisal_done", (mode == Mode.PROXY ? "proxy:" : "direct:")
                + (verdict instanceof Verdict.Success ? "ok:" : "fail:") + xp + ":" + session.elapsedTicks + ":" + session.target);
        plugin.getLogger().info("[감정] " + (mode == Mode.PROXY ? "대리" : "직접(" + session.grade + ")") + ": player="
                + id + ", item=" + session.target + ", verdict=" + verdict + ", xp=" + xp
                + (session.payment == null ? "" : ", tx=" + session.payment.txId()));
        if (mode == Mode.PROXY) {
            settle(player, session, services.fees().afterMove(session.payment, new TripFareService.Move.Moved()));
        } else {
            grantXp(id, xp);
        }
        messages.show(player, result(verdict, targetName, CustomItems.displayName(magnifier), got, xp));
        if (player.getOpenInventory().getTopInventory().getHolder() == session.screen) {
            session.screen.selected = CustomItems.count(player, session.target) > 0 ? session.target : firstHeld(player, session.screen.terms);
            draw(player, session.screen, null);
        }
    }

    private Component result(Verdict verdict, String target, String magnifierName, List<String> got, int xp) {
        String suffix = xp > 0 ? "-xp" : "";
        return switch (verdict) {
            case Verdict.Success success when got.isEmpty() -> messages.get("appraisal.result-empty" + suffix, "item", target, "xp", xp);
            case Verdict.Success success -> messages.get("appraisal.result-success" + suffix, "item", target,
                    "contents", String.join(", ", got), "xp", xp);
            case Verdict.Failure failure -> {
                var destroyed = new ArrayList<String>();
                var returned = new ArrayList<String>();
                (failure.targetDestroyed() ? destroyed : returned).add(target);
                (failure.magnifierDestroyed() ? destroyed : returned).add(magnifierName);
                yield messages.get("appraisal.result-failure" + suffix, "destroyed", list(destroyed),
                        "returned", list(returned), "xp", xp);
            }
        };
    }

    private Component list(List<String> names) {
        return names.isEmpty() ? messages.get("appraisal.nothing") : Component.text(String.join(", ", names));
    }

    // ---------------------------------------------------------------- 취소

    /** 진행 중(또는 시작 중) 감정을 취소한다. 물품은 건드리지 않고, 받은 대리 감정료는 환불한다. */
    private void cancel(UUID id, String reason) {
        var session = sessions.get(id);
        if (session == null) {
            return;
        }
        if (session.awaiting) {
            // 결제·라이센스 확인 결과를 기다리는 중: 결과가 오면 환불·정리한다 (charged / start)
            session.cancelled = true;
            session.cancelReason = reason;
            return;
        }
        sessions.remove(id);
        if (session.timer != null) {
            session.timer.cancel();
        }
        var player = plugin.getServer().getPlayer(id);
        if (player != null && session.phase == Phase.RUNNING) {
            events.record(player, "appraisal_cancel", reason + ":" + (session.screen.mode == Mode.PROXY ? "proxy:" : "direct:")
                    + session.elapsedTicks);
        }
        if (session.payment != null) {
            settle(player, session, services.fees().afterMove(session.payment, new TripFareService.Move.Failed(reason)));
        } else if (player != null) {
            messages.send(player, "appraisal.cancelled");
        }
        if (player != null && player.getOpenInventory().getTopInventory().getHolder() == session.screen) {
            draw(player, session.screen, null);
        }
    }

    /** 대리 감정료 정산 기록 (비동기). 판정했으면 확정(국고 몫 입금), 아니면 환불. */
    private void settle(Player player, Session session, TripFareService.Settlement settlement) {
        var started = session.payment;
        var id = started.request().playerId();
        sessions.remove(id, session);
        var fees = services.fees();
        String fee = Won.format(started.request().fare());
        tasks.run(id, connection -> fees.record(connection, started, settlement), result -> {
            switch (result) {
                case CONFIRMED -> { }
                case REFUNDED -> tell(player, messages.get("appraisal.refunded", "fee", fee));
                case CANCELLED -> tell(player, messages.get("appraisal.not-charged"));
                case HELD -> {
                    plugin.getLogger().warning("[감정] 대리 감정료 보류: tx=" + started.txId() + ", player=" + id + ", "
                            + settlement);
                    tellPayment(player, started.txId(), "appraisal.fee-held");
                }
            }
        }, () -> {
            // 결과를 기록하지 못하면 거래는 INTENT로 남고 점검·관리자 확인 대상이 된다. 자동 환불하지 않는다.
            plugin.getLogger().severe("[감정] 대리 감정료 결과 기록 실패, 거래가 INTENT로 남음: tx=" + started.txId()
                    + ", player=" + id + ", " + settlement + ", debit=" + started.debit());
            tellPayment(player, started.txId(), "appraisal.fee-record-failed");
        });
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Screen) {
            cancel(event.getPlayer().getUniqueId(), "closed");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancel(event.getPlayer().getUniqueId(), "quit");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        cancel(event.getEntity().getUniqueId(), "death");
    }

    /**
     * 순간이동(체포 이송 등)은 취소. 체포 시스템이 생기면 체포 이벤트로 바꾼다. 이동 잠금({@link #onMove})이 넉백·밀림을
     * 되돌릴 때 생기는 순간이동은 시작 자리로 가므로 취소하지 않는다 (피격은 취소 사유가 아니다, 알바 CORE-17과 같은 문제).
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        var session = sessions.get(event.getPlayer().getUniqueId());
        if (session != null && session.phase == Phase.RUNNING && !returnsToAnchor(event.getTo(), session.anchor)) {
            cancel(event.getPlayer().getUniqueId(), "teleport");
            event.getPlayer().closeInventory();
        }
    }

    /**
     * 시작 자리로 되돌리는 순간이동인가: 같은 월드, 수평 0.5블록 안, 시작 높이보다 0.5블록 넘게 높지 않음.
     * 이동 잠금은 수평 이동과 상승만 막고 낙하는 허용하므로 높이는 아래쪽으로만 너그럽게 본다.
     */
    static boolean returnsToAnchor(Location to, Location anchor) {
        if (to == null || anchor == null || to.getWorld() != anchor.getWorld()) {
            return false;
        }
        double dx = to.getX() - anchor.getX();
        double dz = to.getZ() - anchor.getZ();
        return dx * dx + dz * dz < 0.25 && to.getY() <= anchor.getY() + 0.5;
    }

    /** 진행 중에는 제자리에서만 (시선·낙하는 허용). */
    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        var session = sessions.get(event.getPlayer().getUniqueId());
        if (session == null || session.phase != Phase.RUNNING) {
            return;
        }
        var from = event.getFrom();
        var to = event.getTo();
        if (from.getX() != to.getX() || from.getZ() != to.getZ() || to.getY() > from.getY()) {
            var still = from.clone();
            still.setYaw(to.getYaw());
            still.setPitch(to.getPitch());
            event.setTo(still);
        }
    }

    // ---------------------------------------------------------------- 라이센스·경험치

    private void withLicense(Player player, java.util.function.BiConsumer<ProfessionalGrade, Double> next, Runnable refused) {
        var repository = services.progress().get();
        var config = services.license().get();
        if (repository == null || config.isEmpty() || tasks == null) {
            messages.send(player, "appraisal.unavailable");
            refused.run();
            return;
        }
        var id = player.getUniqueId();
        tasks.run(id, c -> repository.find(c, id, LicenseType.APPRAISAL), found -> {
            var license = found.filter(p -> p.owned() && p.active());
            if (license.isEmpty()) {
                tell(player, messages.get("appraisal.no-license"));
                refused.run();
                return;
            }
            var grade = license.get().grade();
            next.accept(grade, config.get().bonus(grade));
        }, () -> {
            tell(player, messages.get("appraisal.unavailable"));
            refused.run();
        });
    }

    private void grantXp(UUID id, int xp) {
        var repository = services.progress().get();
        if (xp <= 0 || repository == null) {
            return;
        }
        tasks.run(id, c -> JdbcTransaction.run(c, tx -> repository.addExperience(tx, id, LicenseType.APPRAISAL, xp)),
                ignored -> { }, () -> plugin.getLogger().warning("[감정] 경험치 기록 실패: player=" + id + ", xp=" + xp));
    }

    // ---------------------------------------------------------------- 공통

    private boolean targetUsable(Terms terms, String item) {
        var table = terms.pawn().appraisals().get(item);
        return table != null && available.test(item) && available.test(terms.appraisal().magnifierItem())
                && table.items().stream().allMatch(available);
    }

    private void tell(Player player, Component message) {
        if (player != null && player.isOnline()) {
            messages.show(player, message);
        }
    }

    private void tellPayment(Player player, UUID txId, String key) {
        if (player != null && player.isOnline()) {
            messages.tellPayment(player, txId, key);
        }
    }

    private ItemStack icon(String id, List<Component> lore) {
        ItemStack item;
        try {
            item = CustomItems.create(id, 1);
        } catch (RuntimeException e) {
            item = new ItemStack(Material.PAPER);
        }
        item.editMeta(meta -> meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList()));
        return item;
    }

    private ItemStack button(Material material, String key, List<Component> lore, Object... values) {
        var item = new ItemStack(material);
        item.editMeta(meta -> {
            meta.displayName(messages.get(key, values).decoration(TextDecoration.ITALIC, false));
            meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList());
        });
        return item;
    }
}
