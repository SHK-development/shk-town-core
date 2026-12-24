package kr.shkworld.shktown.service.health;

import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import io.papermc.paper.event.player.PlayerStopUsingItemEvent;
import kr.shkworld.shktown.config.health.HealingConfig;
import kr.shkworld.shktown.core.health.HealingSession;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.message.ProgressBar;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerToggleSprintEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 치료 아이템 사용 (VITAL-REQ-005~007): 붕대·구급상자·주사기를 손에 들고 우클릭하면 사용 시간 동안 이동속도가 줄고 달리기·점프·
 * 공격을 못 한다. 사용 시간이 끝나면 아이템 한 개를 쓰고 {@link VirtualHealth}에 회복을 적용한다. 시간·상한 계산은 core의
 * {@link HealingSession}이 하고, 이 클래스는 마인크래프트 이벤트·아이템·이동속도를 맡는다.
 *
 * <p>사용 시간은 서버 틱으로 센다. 사용을 끊는 조건: 손에 든 아이템 바꿈·이동·버림, 인벤토리·다른 창 열기·클릭·닫기, 아이템이 손에서
 * 사라짐, (아이템에 {@code consumable} 컴포넌트가 있을 때) 우클릭을 뗌. <b>ESC·플레이어 자신의 인벤토리 열기는 서버가 알 수 없다</b>:
 * 아이템이 {@code consumable}이 아니면 클라이언트가 사용 중이라고 보지 않아 놓음 신호가 오지 않는다. 피격은 사용·지속 회복을 끊지 않는다.
 * 기절·사망은 {@link #downed}로 모두 지우고, 접속 종료도 지운다 (지속 회복은 접속을 끊으면 사라진다, PM 2026-12-18).
 *
 * <p>{@code medic-only} 아이템(119 주사기)은 출근한 구급대원만 쓴다. 판정은 {@link #activeMedic(Predicate)}로 받은 공무직 검사다.
 *
 * <p>쓰는 동안과 서서히 회복하는 동안 액션바에 진행 막대를 보인다 ({@link #showProgress}).
 */
public final class HealingService implements Listener {
    private static final double TICK_SECONDS = 0.05;
    /** 막대를 다시 그리는 간격(틱). 회복 중에는 다른 액션바 안내를 덜 덮도록 드물게 그린다. */
    private static final int USE_BAR_TICKS = 4;
    private static final int HEAL_BAR_TICKS = 20;

    private final JavaPlugin plugin;
    private final VirtualHealth health;
    private final HealthService healthService;
    /** 다시 읽기(/shktown reload healing)로 바뀐다. */
    private volatile HealingConfig config;
    private final Messages messages;
    private final NamespacedKey slowKey;
    private final Map<UUID, HealingSession> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Use> uses = new ConcurrentHashMap<>();
    /** 다른 엔티티를 우클릭한 서버 틱. 같은 틱에 따라오는 아이템 사용 신호는 자기 치료로 보지 않는다. */
    private final Map<UUID, Long> entityClicks = new ConcurrentHashMap<>();
    /** 출근한 구급대원인지 ({@code medic-only} 아이템). 공무직이 연결되기 전에는 아무도 쓸 수 없다. */
    private volatile Predicate<Player> activeMedic = player -> false;
    /** 알파 플레이 기록 (alpha-data.md): 치료 아이템 사용 완료. */
    private volatile PlayEvents events = PlayEvents.NONE;
    private long tick;

    /** 지금 쓰는 아이템: 시작한 손 칸과 아이템 ID. 이 칸에서 아이템이 바뀌면 사용을 끊는다. */
    private record Use(int slot, String itemId) {}

    public HealingService(JavaPlugin plugin, VirtualHealth health, HealthService healthService, HealingConfig config,
                          Messages messages) {
        this.plugin = plugin;
        this.health = health;
        this.healthService = healthService;
        this.config = config;
        this.messages = messages;
        this.slowKey = new NamespacedKey(plugin, "healing_use");
    }

    /** 규칙을 바꾼다. 치료를 쓰고 있거나 지속 회복 중인 플레이어는 시작할 때의 규칙으로 끝난다. */
    public void config(HealingConfig config) {
        this.config = config;
    }

    /** 구급대원 판정을 연결한다. 119 신고·의료 처치({@code MedicalTreatments})와 같은 검사를 쓴다. */
    public void activeMedic(Predicate<Player> activeMedic) {
        this.activeMedic = Objects.requireNonNull(activeMedic);
    }

    /** 알파 플레이 기록 창구를 연결한다 (alpha-data.md). */
    public void playEvents(PlayEvents events) {
        this.events = Objects.requireNonNull(events);
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        healthService.downed(this::downed);
    }

    /** 서버 정지: 사용 중 감속을 풀어 둔다. */
    public void close() {
        for (var id : uses.keySet()) {
            var player = plugin.getServer().getPlayer(id);
            if (player != null) {
                removeSlow(player);
            }
        }
        uses.clear();
        sessions.clear();
    }

    // ---------------------------------------------------------------- 표시용 읽기 값 (HUD 연결)

    /** 치료 진행·남은 시간. 치료 중이 아니면 비어 있는 값 ({@code using()}·{@code healing()} 모두 false). */
    public HealingSession.Status status(UUID player) {
        var session = sessions.get(player);
        return session == null ? new HealingSession.Status(null, 0, 0, Map.of(), 0) : session.status(tick);
    }

    /** 회복 아이템인가 (healing.yml). */
    public boolean heals(org.bukkit.inventory.ItemStack item) {
        return config.kindOf(CustomItems.id(item)).isPresent();
    }

    // ---------------------------------------------------------------- 사용 시작

    @EventHandler(priority = EventPriority.NORMAL)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !event.getAction().isRightClick()
                || event.useItemInHand() == Event.Result.DENY) {
            return;
        }
        var player = event.getPlayer();
        var itemId = CustomItems.id(event.getItem());
        Optional<String> kind = config.kindOf(itemId);
        if (kind.isEmpty() || healthService.isFainted(player.getUniqueId())) {
            return;
        }
        if (Long.valueOf(tick).equals(entityClicks.get(player.getUniqueId()))) {
            // 같은 틱에 엔티티(사람·동물·액자 등)를 우클릭했다: 그 클릭은 다른 행동이므로 어떤 치료 아이템도 자기 치료를 시작하지 않는다
            // (119 주사기라면 MedicalTreatments의 처치 제안이다)
            return;
        }
        var block = event.getClickedBlock();
        if (block != null && block.getType().isInteractable() && !player.isSneaking()) {
            return; // 상자·작업대 등을 여는 클릭은 치료로 보지 않는다
        }
        event.setCancelled(true);
        if (config.medicOnly().contains(kind.get()) && !activeMedic.test(player)) {
            player.sendActionBar(messages.get("medical.not-medic"));
            return;
        }
        var id = player.getUniqueId();
        var session = sessions.computeIfAbsent(id, key -> new HealingSession(config.rules()));
        var result = session.start(kind.get(), health.value(id), health.max(id), tick);
        switch (result) {
            case STARTED -> {
                uses.put(id, new Use(player.getInventory().getHeldItemSlot(), itemId));
                applySlow(player);
                player.setSprinting(false);
                showProgress(player, session);
            }
            case NOT_NEEDED -> player.sendActionBar(messages.get("healing.not-needed"));
            case BUSY, UNKNOWN -> { }
        }
        dropIfIdle(id, session);
    }

    /** 치료 아이템은 바닐라 소비로 사라지지 않는다 (소비는 사용 시간이 끝났을 때 이 서비스가 한다). */
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (config.kindOf(CustomItems.id(event.getItem())).isPresent()) {
            event.setCancelled(true);
        }
    }

    // ---------------------------------------------------------------- 사용 중 제한

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onJump(PlayerJumpEvent event) {
        if (uses.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSprint(PlayerToggleSprintEvent event) {
        if (event.isSprinting() && uses.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /** 사용 중인 사람의 공격은 막는다. 맞는 쪽(사용 중인 사람이 피해자)은 건드리지 않는다: 피격은 치료를 끊지 않는다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player attacker && uses.containsKey(attacker.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    // ---------------------------------------------------------------- 사용 취소

    @EventHandler(priority = EventPriority.MONITOR)
    public void onHeld(PlayerItemHeldEvent event) {
        cancelUse(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        cancelUse(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDrop(PlayerDropItemEvent event) {
        cancelUse(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) {
            cancelUse(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            cancelUse(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            cancelUse(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) {
            cancelUse(player);
        }
    }

    /** 우클릭을 뗐다 (아이템에 consumable 컴포넌트가 있을 때만 서버가 받는다). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onStopUsing(PlayerStopUsingItemEvent event) {
        cancelUse(event.getPlayer());
    }

    /** 엔티티 우클릭 뒤 클라이언트가 같은 틱에 보내는 아이템 사용 신호를 자기 치료와 구분한다 ({@link #onInteract}). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityClick(PlayerInteractEntityEvent event) {
        entityClicks.put(event.getPlayer().getUniqueId(), tick);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        entityClicks.remove(id);
        uses.remove(id);
        sessions.remove(id);
        removeSlow(event.getPlayer());
    }

    /** 기절·사망: 사용을 취소하고 지속 회복을 모두 지운다. 아이템은 쓰이지 않는다. */
    private void downed(Player player) {
        var id = player.getUniqueId();
        var session = sessions.remove(id);
        if (session != null) {
            session.faint();
        }
        uses.remove(id);
        removeSlow(player);
    }

    /** 사용 중이면 취소한다 (아이템은 쓰이지 않고, 이미 시작한 지속 회복은 그대로다). */
    private void cancelUse(Player player) {
        var id = player.getUniqueId();
        if (!uses.containsKey(id)) {
            return;
        }
        var session = sessions.get(id);
        if (session != null) {
            session.cancelUse();
        }
        endUse(player);
        player.sendActionBar(messages.get("healing.cancelled"));
        if (session != null) {
            dropIfIdle(id, session);
        }
    }

    private void endUse(Player player) {
        uses.remove(player.getUniqueId());
        removeSlow(player);
    }

    private void dropIfIdle(UUID id, HealingSession session) {
        if (session.idle()) {
            sessions.remove(id, session);
        }
    }

    // ---------------------------------------------------------------- 진행

    private void tick() {
        tick++;
        for (var entry : sessions.entrySet()) {
            var player = plugin.getServer().getPlayer(entry.getKey());
            if (player == null) {
                sessions.remove(entry.getKey());
                uses.remove(entry.getKey());
                continue;
            }
            step(player, entry.getValue());
            dropIfIdle(entry.getKey(), entry.getValue());
        }
    }

    private void step(Player player, HealingSession session) {
        var id = player.getUniqueId();
        var use = uses.get(id);
        if (use != null && !stillHolding(player, use)) {
            session.cancelUse();
            endUse(player);
            player.sendActionBar(messages.get("healing.cancelled"));
            use = null;
        }
        if (use != null) {
            var done = session.poll(tick, health.value(id), health.max(id));
            if (done.isPresent()) {
                endUse(player);
                finish(player, use, done.get());
            }
        }
        if (session.healing()) {
            double now = health.value(id);
            double next = session.advance(now, TICK_SECONDS, health.max(id));
            if (next != now) {
                health.set(id, next);
            }
        }
        if (tick % (session.using() ? USE_BAR_TICKS : HEAL_BAR_TICKS) == 0) {
            showProgress(player, session);
        }
    }

    private void showProgress(Player player, HealingSession session) {
        session.progress(tick).ifPresent(now -> player.sendActionBar(messages.get(
                now.using() ? "healing.using-bar" : "healing.over-time-bar",
                "bar", ProgressBar.of(now.ratio()), "seconds", (long) Math.ceil(now.remainingSeconds()))));
    }

    /** 손에 같은 아이템을 같은 칸에 들고 있고, 인벤토리 외의 창을 열지 않았다. */
    private boolean stillHolding(Player player, Use use) {
        return player.getInventory().getHeldItemSlot() == use.slot()
                && use.itemId().equals(CustomItems.id(player.getInventory().getItemInMainHand()))
                && player.getOpenInventory().getType() == InventoryType.CRAFTING;
    }

    private void finish(Player player, Use use, HealingSession.Result result) {
        if (result instanceof HealingSession.Rejected) {
            player.sendActionBar(messages.get("healing.not-needed"));
            return;
        }
        var completed = (HealingSession.Completed) result; // Result는 Completed·Rejected 둘뿐
        var inventory = player.getInventory();
        var hand = inventory.getItem(use.slot());
        if (hand == null || !use.itemId().equals(CustomItems.id(hand))) {
            return; // 같은 틱에 아이템이 사라졌다: 쓰이지 않은 것으로 본다
        }
        var rest = hand.clone();
        rest.setAmount(hand.getAmount() - 1);
        inventory.setItem(use.slot(), rest.getAmount() <= 0 ? null : rest);
        var kind = config.rules().kind(completed.kind());
        events.record(player, "heal_use", completed.kind());
        if (kind.isPresent() && kind.get().overTime()) {
            var session = sessions.get(player.getUniqueId());
            if (session != null) {
                showProgress(player, session);
            }
        } else {
            health.set(player.getUniqueId(), completed.health());
            player.sendActionBar(messages.get("healing.instant"));
        }
    }

    // ---------------------------------------------------------------- 이동속도

    private void applySlow(Player player) {
        removeSlow(player);
        var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed != null) {
            // 저장되지 않는 수정치: 접속 종료·서버 종료 뒤 남지 않는다
            speed.addTransientModifier(new AttributeModifier(slowKey, -config.slow(),
                    AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        }
    }

    private void removeSlow(Player player) {
        var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed != null) {
            speed.removeModifier(slowKey);
        }
    }
}
