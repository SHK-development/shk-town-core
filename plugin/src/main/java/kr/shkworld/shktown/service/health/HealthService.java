package kr.shkworld.shktown.service.health;

import io.papermc.paper.event.player.AsyncChatEvent;
import kr.shkworld.shktown.config.health.HealthConfig;
import kr.shkworld.shktown.core.health.FaintClock;
import kr.shkworld.shktown.core.health.HealthRules;
import kr.shkworld.shktown.core.health.HealthRules.FaintBlock;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.integration.glyphwork.OpenScreen;
import kr.shkworld.shktown.listener.living.LivingWorkEvent;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Bukkit;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.logging.Level;

/**
 * 서버 공통 가상 체력의 피해·회복·기절·사망 (POLICIES-POL-048 개발자 지시 2026-12-16, health.yml, vitals.md 6장).
 *
 * <ul>
 *   <li>피해: 플레이어가 받는 바닐라 최종 피해를 {@code damage-scale}배 해 가상 체력에서 깎고, 바닐라 피해는 0으로 만든다
 *       (넉백·피격 효과는 남는다). 도축 세션 피해는 도축이 먼저(HIGH) 0으로 바꾸므로 여기 오지 않는다.</li>
 *   <li>바닐라 체력은 내부용으로 가득 유지한다. 바닐라 회복은 모두 취소한다(자연 회복 포함). 실제 사망이 일어나면(다른 플러그인이
 *       체력을 0으로 만든 경우) 드롭·경험치 손실을 막는 안전망만 둔다.</li>
 *   <li>자연 회복: {@code natural-regen.vitals}가 모두 {@code min-vital} 이상이고 체력이 {@code cap} 미만이면 {@code interval-seconds}마다 {@code amount}씩 {@code cap}까지 (VITAL-REQ-004, 전투 중에도 적용).</li>
 *   <li>0HP → 기절: 별도 기절 체력({@code faint.health})을 주고 제한시간(의료대원 기획서 3.바)을 센다. 기절 중 피해는 기절
 *       체력에서 깎고 0이면 사망한다. 제한시간이 지나도 사망한다. 기절 중 막는 행동은 {@code faint.block}.</li>
 *   <li>사망: 같은 월드에서 가장 가까운 병원(없으면 월드 스폰)으로 옮기고 {@code revive-health}로 되살린다. 사망 페널티
 *       ({@link DeathPenalty}, 보유 돈의 일부)를 적용한다.</li>
 *   <li>기절 중 접속 종료 = 즉시 사망 (개발자 결정 2026-12-16 ③): 접속 종료 이벤트에서 페널티를 적용하고 부활 위치(병원)를
 *       플레이어 데이터(PDC)에 남긴다. 다음 접속 때 그 병원에서 부활한다.</li>
 *   <li>서버 정지·크래시는 사망이 아니다 (PM 판단 2026-12-16, 결정 ③ 취지 해석): 기절 표시(PDC)에 남은 시간·기절 체력을
 *       둔다. 기절할 때 쓰고 바로 저장하며, 1초마다 메모리의 표시를 갱신해 서버 자동 저장이 크래시 대비 값이 된다. 정지 때는
 *       {@link #close}와 정지 중 접속 종료에서 최신 값을 저장한다. 다음 접속 때 표시가 남아 있으면 같은 자리에서 남은 시간
 *       그대로 기절을 이어 간다(꺼져 있던 시간은 빼지 않는다). 부활·사망 때 표시를 지우고 저장한다.</li>
 * </ul>
 * 활동 구급대원 수는 공무직 연결 전까지 0명이다 ({@link #activeMedics}). 모두 메인 스레드에서 바뀌고 채팅 스레드는 기절 여부만 읽는다.
 */
public final class HealthService implements Listener {
    private static final long TICK = 20L;

    private final JavaPlugin plugin;
    private final VirtualHealth health;
    /** 다시 읽기(/shktown reload health)로 바뀐다. 최대 체력은 바뀌지 않는다. */
    private volatile HealthRules rules;
    private volatile HealthConfig config;
    private final Messages messages;
    /** 자연 회복 조건의 능력치 값 확인 (VITAL-REQ-004). 능력치가 꺼져 있거나 없는 ID면 늘 false. */
    private final VitalGate vitalGate;
    private BuffLookup buffs = BuffLookup.NONE;
    private java.util.function.Consumer<Player> death = player -> { };
    /** 자연 회복 조건이 계속 맞은 초 (메인 스레드만 다룬다). 조건이 끊기거나 회복하면 지운다. */
    private final Map<UUID, Integer> regenWaited = new java.util.HashMap<>();
    /** 피해를 따로 처리하는 콘텐츠 중인가 (도축 세션: 세션 체력을 도축이 든다). */
    private final Predicate<Player> exempt;
    private final Map<UUID, Faint> fainted = new ConcurrentHashMap<>();
    private final BloodEffects blood = new BloodEffects();
    private final FaintedBody body;
    private OpenScreen screens = OpenScreen.NONE;
    private volatile IntSupplier activeMedics = () -> 0;
    private volatile DeathPenalty penalty = DeathPenalty.NONE;
    private volatile Consumer<Player> emergencyCall;
    private volatile Consumer<UUID> faintDeath = id -> {};
    private volatile Consumer<Player> downed = player -> {};
    /** 기절해도 옮길 수 있는 사람 (교통이 내부 공간에서 꺼내는 중). */
    private Predicate<Player> movable = player -> false;
    /** 알파 플레이 데이터 (alpha-data.md ADATA-REQ-004): 기절·구조·사망 기록. 연결하지 않으면 기록하지 않는다. */
    private volatile PlayEvents events = PlayEvents.NONE;
    /** 기절 중 표시 "남은밀리초;기절체력" (서버 정지·크래시 뒤 다음 접속에서 기절을 이어 간다). */
    private final NamespacedKey faintMark;
    /** 접속 종료로 사망했다: 다음 접속 때 이 위치("월드,x,y,z,yaw,pitch")에서 부활한다. */
    private final NamespacedKey reviveMark;

    /** 기절 상태. 메인 스레드만 바꾸고 PlaceholderAPI 스레드는 읽기만 한다. */
    private static final class Faint {
        final FaintClock clock;
        volatile double health;

        Faint(FaintClock clock, double health) {
            this.clock = clock;
            this.health = health;
        }
    }

    /** 능력치 값이 기준 이상인가 (화면에 보이는 올림 값 기준). */
    @FunctionalInterface
    public interface VitalGate {
        boolean atLeast(UUID player, String vital, int min);
    }

    public HealthService(JavaPlugin plugin, VirtualHealth health, HealthConfig config, Messages messages,
                         VitalGate vitalGate, Predicate<Player> exempt) {
        this.plugin = plugin;
        this.health = health;
        config(config);
        this.messages = messages;
        this.vitalGate = Objects.requireNonNull(vitalGate);
        this.exempt = Objects.requireNonNull(exempt);
        this.body = new FaintedBody(plugin);
        this.faintMark = new NamespacedKey(plugin, "faint");
        this.reviveMark = new NamespacedKey(plugin, "revive_at");
    }

    /** 규칙을 바꾼다. 이미 기절한 플레이어의 남은 시간은 기절할 때 정한 값으로 끝난다. */
    public void config(HealthConfig config) {
        if (config.rules().max() != health.max()) {
            throw new IllegalArgumentException("health.yml max(" + config.rules().max() + ")와 가상 체력 최대치(" + health.max() + ")가 다릅니다");
        }
        this.config = config;
        this.rules = config.rules();
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, TICK, TICK);
        // 기절하기 전에 부른 화면이 값을 읽느라 늦게 열릴 수 있어 매 틱 닫는다
        plugin.getServer().getScheduler().runTaskTimer(plugin, () -> fainted.keySet().forEach(id -> {
            var player = plugin.getServer().getPlayer(id);
            if (player != null) {
                closeScreens(player);
            }
        }), 1L, 1L);
    }

    /** 기절하는 순간 보고 있던 화면을 닫을 수 있게 연결한다. */
    public void screens(OpenScreen screens) {
        this.screens = Objects.requireNonNull(screens);
    }

    /** 교통이 내부 공간에서 꺼내는 이동을 연결한다. 이 이동만 기절 중에도 막지 않는다. */
    public void movable(Predicate<Player> movable) {
        this.movable = Objects.requireNonNull(movable);
    }

    /** 공무직(의료) 작업이 활동 구급대원 수를 연결한다. */
    public void activeMedics(IntSupplier count) {
        this.activeMedics = Objects.requireNonNull(count);
    }

    /** 기절(faint)·구조(revive)·사망(death)·실제 사망(vanilla_death)을 알파 데이터로 기록한다. */
    public void playEvents(PlayEvents events) {
        this.events = Objects.requireNonNull(events);
    }

    /** 사망할 때마다 할 일을 더한다 (장비 내구도). 기절 중 접속 종료의 사망도 포함하며, 그때는 플레이어 저장 직전이다. */
    public void onDeath(java.util.function.Consumer<Player> action) {
        this.death = this.death.andThen(action);
    }

    /** 사망 연동이 실패해도 부활 처리는 끝낸다. */
    private void notifyDeath(Player player) {
        try {
            death.accept(player);
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "사망 연동 처리 실패: " + player.getUniqueId(), e);
        }
    }

    /** 경제 연결 뒤 사망 페널티를 붙인다 (경제가 꺼져 있으면 페널티 없음). */
    public void deathPenalty(DeathPenalty penalty) {
        this.penalty = Objects.requireNonNull(penalty);
    }

    /**
     * 119 직접 신고(의료대원 기획서 사.①): 기절 중 채팅으로 정확히 {@code 119}를 치면 채팅을 내보내지 않고 메인 스레드에서
     * 이 동작을 부른다. 연결하지 않으면 다른 채팅처럼 막는다.
     */
    public void emergencyCall(Consumer<Player> call) {
        this.emergencyCall = call;
    }

    /** 기절한 사람이 사망했을 때(시간 끝·기절 중 피해·명령, 접속 종료 사망 제외) 메인 스레드에서 알린다. 119 신고 종료용. */
    public void faintDeath(Consumer<UUID> listener) {
        this.faintDeath = Objects.requireNonNull(listener);
    }

    /** 기절하거나 사망(가상)해 몸을 쓸 수 없게 된 순간 메인 스레드에서 알린다. 치료 사용·지속 회복 정리용 (VITAL-REQ-006). 여러 곳이 들을 수 있다. */
    public void downed(Consumer<Player> listener) {
        this.downed = this.downed.andThen(listener);
    }

    /** 남은 기절 시간(밀리초). 기절 중이 아니면 -1. */
    public long faintRemainingMillis(UUID player) {
        var faint = fainted.get(player);
        return faint == null ? -1 : faint.clock.remainingMillis(System.currentTimeMillis());
    }

    /** 응급구조 중 기절 시간 차감 정지·재개 (기획서 3.바 e). 기절 중이 아니면 아무것도 하지 않는다. */
    public void pauseFaint(UUID player, boolean paused) {
        var faint = fainted.get(player);
        if (faint == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (paused) {
            faint.clock.pause(now);
        } else {
            faint.clock.unpause(now);
        }
    }

    /**
     * 응급구조 성공: 기절을 풀고 최대 체력의 {@code percent}%로 회복한다 (기획서 아, 20%). 기절 중이 아니면 false.
     */
    public boolean rescue(Player player, double percent) {
        var id = player.getUniqueId();
        if (fainted.remove(id) == null) {
            return false;
        }
        body.raise(player);
        mark(player, false);
        health.set(id, Math.max(1, health.max(id) * percent / 100.0));
        events.record(player, "revive", "rescue");
        return true;
    }

    /** 현재 체력의 최대 체력 대비 % (0~100). 일반 치료비 판정에 쓴다 (의료대원 기획서 자). */
    public double percent(UUID player) {
        return health.value(player) * 100.0 / health.max(player);
    }

    /** 일반 치료: 최대 체력으로 채운다. 기절 중이면 false(치료가 아니라 응급구조 대상). */
    public boolean healFully(Player player) {
        if (fainted.containsKey(player.getUniqueId())) {
            return false;
        }
        health.set(player.getUniqueId(), health.max(player.getUniqueId()));
        return true;
    }

    /** 최대 체력·자연회복량 버프를 읽는 창구 (core/buffs.md). */
    public void buffs(BuffLookup buffs) {
        this.buffs = buffs;
    }

    public HealthConfig config() {
        return config;
    }

    public HealthRules rules() {
        return rules;
    }

    public boolean isFainted(UUID player) {
        return fainted.containsKey(player);
    }

    /** 운영 명령·콘텐츠용: 값을 정한다. 0 이하면 기절한다. 기절 중이면 기절을 풀고 그 값으로 둔다(0이면 그대로 기절). */
    public void set(Player player, double value) {
        var id = player.getUniqueId();
        if (value > 0) {
            if (fainted.remove(id) != null) {
                body.raise(player);
                mark(player, false);
                events.record(player, "revive", "set");
            }
            health.set(id, value);
            return;
        }
        health.set(id, 0);
        if (!fainted.containsKey(id)) {
            faint(player, "set");
        }
    }

    // ---------------------------------------------------------------- 피해

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        // 흡수(황금사과 등)는 바닐라 피해를 0으로 하면 소모되지 않아 매번 피해를 덜어 준다. 그래서 흡수만 되돌려 더한다.
        // 갑옷·저항 등 다른 감소는 그대로 둔다 (QA 2026-12-16).
        double vanilla = (event.getFinalDamage() - absorption(event)) * difficultyRatio(event);
        if (!(vanilla > 0)) {
            return;
        }
        event.setDamage(0); // 바닐라 체력은 판정에 쓰지 않는다 (실제 사망 방지)
        if (exempt.test(player)) {
            return; // 도축 세션: 세션 체력은 도축이 든다. 세션 중 다른 피해는 무시한다 [임시]
        }
        double damage = rules.scale(vanilla);
        if (event.getCause() == EntityDamageEvent.DamageCause.FALL) {
            damage = BuffMath.saved(damage, buffs.total(player.getUniqueId(), BuffEffect.FALL_GUARD));
        }
        hurt(player, damage, event.getCause().name().toLowerCase(Locale.ROOT));
    }

    /**
     * 서버 난이도와 무관하게 보통 난이도 기준 피해로 맞추는 비율 (개발자 결정 2026-12-17). 바닐라는 난이도 영향 피해를
     * 이벤트 전에 보정하므로 기본 피해를 보통 값으로 되돌린 비율을 최종 피해(갑옷 등 반영)에 곱한다.
     */
    private static double difficultyRatio(EntityDamageEvent event) {
        double base = event.getDamage();
        if (!(base > 0) || !event.getDamageSource().scalesWithDifficulty()) {
            return 1;
        }
        var difficulty = HealthRules.Difficulty.valueOf(event.getEntity().getWorld().getDifficulty().name());
        return HealthRules.normalDifficulty(base, difficulty) / base;
    }

    @SuppressWarnings("deprecation") // DamageModifier: 흡수 수정치를 읽을 다른 API가 없다 (Paper 1.21)
    private static double absorption(EntityDamageEvent event) {
        var modifier = EntityDamageEvent.DamageModifier.ABSORPTION;
        return event.isApplicable(modifier) ? event.getDamage(modifier) : 0; // 흡수 수정치는 0 이하
    }

    /** 가상 피해. 기절 중이면 기절 체력에서 깎는다. {@code cause}는 피해 원인 (예: fall). */
    public void hurt(Player player, double amount, String cause) {
        if (!(amount > 0)) {
            return;
        }
        blood.splash(player, config.blood(), cause, amount);
        var id = player.getUniqueId();
        var faint = fainted.get(id);
        if (faint != null) {
            faint.health = Math.max(0, faint.health - amount);
            if (faint.health <= 0) {
                die(player, "faint-damage");
            } else {
                writeMark(player, faint, System.currentTimeMillis());
            }
            return;
        }
        double left = health.value(id) - amount;
        health.set(id, left);
        if (left <= 0) {
            faint(player, cause);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRegain(EntityRegainHealthEvent event) {
        // 바닐라 체력은 늘 가득이라 회복할 것이 없다. 자연 회복(SATIATED·REGEN)·포션·음식 모두 가상 체력과 무관하다.
        if (event.getEntity() instanceof Player) {
            event.setCancelled(true);
        }
    }

    /**
     * 안전망: 다른 경로(Essentials {@code kill}·{@code suicide}, 다른 플러그인의 체력 0 등)로 실제 사망이 일어나려 하면 취소하고
     * 바닐라 체력을 채워 살려 둔다 (POL-048 ③ 실제 사망 금지). 그 경로의 피해는 {@link #onDamage}가 이미 가상 체력에 반영했으므로
     * (예: 큰 피해 → 기절) 가상 상태는 그대로 이어진다. 취소하지 않으면 바닐라 사망 화면·리스폰과 기절이 겹치고, 기절 만료로
     * 사망을 한 번 더 처리하며 119 신고 위치가 리스폰 지점이 된다 (L4 D10, 2026-12-19). 취소를 다른 플러그인이 되돌려도
     * 아이템·경험치는 잃지 않게 한다.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent event) {
        var player = event.getPlayer();
        var damage = player.getLastDamageCause();
        plugin.getLogger().warning("실제 Minecraft 사망을 막음(가상 체력 밖 경로): " + player.getName()
                + " 원인=" + (damage == null ? "?" : damage.getCause()));
        events.record(player, "vanilla_death", damage == null ? "unknown" : damage.getCause().name().toLowerCase(Locale.ROOT));
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setKeepLevel(true);
        event.setDroppedExp(0);
        var attribute = player.getAttribute(Attribute.MAX_HEALTH);
        event.setReviveHealth(attribute == null ? 20 : attribute.getValue());
        event.setCancelled(true);
    }

    // ---------------------------------------------------------------- 기절·사망

    private void faint(Player player, String cause) {
        var clock = FaintClock.start(rules.faint(), System.currentTimeMillis(), activeMedics.getAsInt());
        var faint = new Faint(clock, rules.faint().health());
        fainted.put(player.getUniqueId(), faint);
        writeMark(player, faint, System.currentTimeMillis());
        layDown(player);
        player.saveData();
        messages.tell(player, "health.fainted", "minutes", Math.round(clock.limitMillis() / 60_000.0));
        plugin.getLogger().info("기절: " + player.getName() + " 제한 " + clock.limitMillis() / 1000 + "초");
        events.record(player, "faint", cause);
        downed.accept(player);
    }

    /** 쓰러뜨리고 하던 일을 멈춘다. */
    private void layDown(Player player) {
        if (rules.blocks(FaintBlock.MOVE)) {
            if (player.isInsideVehicle()) {
                player.leaveVehicle(); // 탈것으로 자리를 벗어나지 못하게
            }
            body.lay(player);
        }
        if (rules.blocks(FaintBlock.ITEM_USE)) {
            player.closeInventory(); // 열린 것이 소지품인지 서버는 모르므로 늘 닫는다
        }
        closeScreens(player);
    }

    /** 창과 화면을 닫는다. 화면 단추는 명령 이벤트를 거치지 않아 열려 있으면 기절 중에도 눌린다. */
    private void closeScreens(Player player) {
        if (!rules.blocks(FaintBlock.ITEM_USE)) {
            return;
        }
        screens.close(player);
        if (player.getOpenInventory().getType() != InventoryType.CRAFTING && player.getOpenInventory().getType() != InventoryType.CREATIVE) {
            player.closeInventory();
        }
    }

    private void die(Player player, String cause) {
        var id = player.getUniqueId();
        if (fainted.remove(id) != null) {
            body.raise(player);
            notifyFaintDeath(id); // 기절 아닌 즉사(kill, 도축장 등)는 알리지 않는다 (QA)
        }
        events.record(player, "death", cause);
        penalty.apply(player, cause);
        notifyDeath(player);
        mark(player, false);
        health.set(id, rules.reviveHealth());
        // 용암·불에서 기절했다가 부활하자마자 다시 피해를 받는 반복을 막는다 (QA)
        player.setFireTicks(0);
        player.setFallDistance(0);
        var target = hospital(player.getLocation());
        if (target != null) {
            player.teleport(target); // 기절 상태를 먼저 지웠으므로 텔레포트 차단에 걸리지 않는다
        }
        downed.accept(player);
        messages.tell(player, "health.died");
        plugin.getLogger().info("가상 사망: " + player.getName() + " → " + (target == null ? "이동 없음" : describe(target)));
    }

    private void notifyFaintDeath(UUID id) {
        try {
            faintDeath.accept(id);
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "기절 사망 알림 처리 실패: " + id, e);
        }
    }

    /** 부활 위치. 선택 규칙은 {@link HospitalChoice}, 병원이 하나도 없으면 죽은 월드의 스폰 [임시]. */
    private Location hospital(Location from) {
        var world = from.getWorld();
        if (world == null) {
            return null;
        }
        var server = plugin.getServer();
        var spot = HospitalChoice.choose(config.hospitals(), world.getName(), from.getX(), from.getY(), from.getZ(),
                config.fallbackHospitalWorld(), name -> server.getWorld(name) != null);
        if (spot.isEmpty()) {
            return world.getSpawnLocation();
        }
        var at = spot.get();
        return new Location(server.getWorld(at.world()), at.x(), at.y(), at.z(), at.yaw(), at.pitch());
    }

    private static String describe(Location at) {
        return at.getWorld().getName() + " " + at.getBlockX() + "," + at.getBlockY() + "," + at.getBlockZ();
    }

    /** 1초마다: 바닐라 체력 가득 유지, 기절 만료·표시, 자연 회복. */
    private void tick() {
        long now = System.currentTimeMillis();
        int medics = activeMedics.getAsInt();
        for (var player : plugin.getServer().getOnlinePlayers()) {
            try {
                fillVanilla(player);
                var id = player.getUniqueId();
                health.bonus(id, (int) buffs.total(id, BuffEffect.MAX_HEALTH));
                var faint = fainted.get(id);
                if (faint != null) {
                    regenWaited.remove(id);
                    if (medics == 0) {
                        faint.clock.medicsGone(now);
                    }
                    if (faint.clock.expired(now)) {
                        die(player, "faint-expired");
                    } else {
                        // 기절 표시를 최신 값으로 (서버 자동 저장이 크래시 대비 "마지막 저장 값"이 된다, 디스크 저장은 하지 않는다)
                        writeMark(player, faint, now);
                        body.refresh(player);
                        if (!faint.clock.paused()) { // 구조받는 동안은 응급구조 진행 막대가 그 자리에 보인다
                            long seconds = (faint.clock.remainingMillis(now) + 999) / 1000;
                            player.sendActionBar(messages.get("health.faint-bar", "time", clock(seconds)));
                        }
                    }
                    continue;
                }
                naturalRegen(player);
            } catch (RuntimeException error) {
                plugin.getLogger().log(Level.WARNING, "체력 처리 실패: " + player.getName(), error);
            }
        }
    }

    /** 자연 회복 1초분 (VITAL-REQ-004). 창작·관전은 회복하지 않고 기다린 시간도 비운다. */
    private void naturalRegen(Player player) {
        var id = player.getUniqueId();
        var regen = rules.regen();
        double current = health.value(id);
        boolean vitalsOk = !creative(player) && regen.vitals().stream()
                .allMatch(vital -> vitalGate.atLeast(id, vital, regen.minVital()));
        var step = regen.step(current, regenWaited.getOrDefault(id, 0), vitalsOk,
                buffs.total(id, BuffEffect.REGEN));
        if (step.waited() == 0) {
            regenWaited.remove(id);
        } else {
            regenWaited.put(id, step.waited());
        }
        if (step.health() != current) {
            health.set(id, step.health());
        }
    }

    private static void fillVanilla(Player player) {
        var attribute = player.getAttribute(Attribute.MAX_HEALTH);
        double max = attribute == null ? 20 : attribute.getValue();
        if (!player.isDead() && player.getHealth() < max) {
            player.setHealth(max);
        }
    }

    private static boolean creative(Player player) {
        return player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR;
    }

    static String clock(long seconds) {
        return (seconds / 60) + ":" + String.format("%02d", seconds % 60);
    }

    /**
     * 콘텐츠가 직접 사망시킨다 (도축장 즉사, POL-048 ⑤): 기절 없이 공통 사망(페널티·병원 부활 체력)으로 처리한다.
     *
     * @param cause 기록용 원인 (예: slaughter)
     */
    public void kill(Player player, String cause) {
        die(player, cause);
    }

    /** 기절 표시를 지우고 바로 저장한다. */
    private void mark(Player player, boolean faint) {
        if (faint) {
            throw new IllegalArgumentException("기절 표시는 writeMark로 쓴다");
        }
        var data = player.getPersistentDataContainer();
        if (!data.has(faintMark)) {
            return;
        }
        data.remove(faintMark);
        player.saveData();
    }

    /** 기절 표시 "남은밀리초;기절체력"을 쓴다 (디스크 저장은 호출자가 정한다). */
    private void writeMark(Player player, Faint faint, long now) {
        player.getPersistentDataContainer().set(faintMark, PersistentDataType.STRING,
                faint.clock.remainingMillis(now) + ";" + faint.health);
    }

    /** 기절 표시를 읽는다. 형식이 다르면(이전 버전 표시 등) 새 기절과 같은 값. [0] 남은 밀리초, [1] 기절 체력. */
    private double[] readMark(Player player) {
        var fresh = new double[] {rules.faint().withoutMedicsMillis(), rules.faint().health()};
        var data = player.getPersistentDataContainer();
        if (!data.has(faintMark, PersistentDataType.STRING)) {
            return fresh;
        }
        var parts = data.get(faintMark, PersistentDataType.STRING).split(";");
        try {
            double remaining = Double.parseDouble(parts[0]);
            double faintHealth = Double.parseDouble(parts[1]);
            if (remaining < 0 || !(faintHealth > 0) || faintHealth > rules.faint().health()) {
                return fresh;
            }
            return new double[] {remaining, faintHealth};
        } catch (RuntimeException error) {
            return fresh;
        }
    }

    /**
     * 플러그인 종료(서버 정지): 기절 중인 플레이어는 사망시키지 않고 최신 남은 시간·기절 체력을 표시에 남겨 저장한다. 다음 접속 때
     * 이어 간다 (PM 판단 2026-12-16: 서버 정지·크래시는 플레이어 책임이 아니다).
     */
    public void close() {
        long now = System.currentTimeMillis();
        for (var entry : fainted.entrySet()) {
            var player = plugin.getServer().getPlayer(entry.getKey());
            if (player != null) {
                body.raise(player);
                writeMark(player, entry.getValue(), now);
                player.saveData();
                plugin.getLogger().info("플러그인 종료 중 기절 보존: " + player.getName()); // 정지 순서 확인용 (QA L2)
            }
        }
        fainted.clear();
    }

    /** 기절 중 접속 종료 = 즉시 사망 (개발자 결정 2026-12-16 ③). 부활은 다음 접속 때 병원에서. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        var id = player.getUniqueId();
        regenWaited.remove(id);
        blood.forget(id);
        var faint = fainted.remove(id);
        if (faint == null) {
            return;
        }
        body.raise(player);
        if (plugin.getServer().isStopping()) {
            // 서버 정지로 나간 것: 사망이 아니다. 최신 값을 표시에 남기고(접속 종료 저장에 들어간다) 다음 접속 때 이어 간다
            writeMark(player, faint, System.currentTimeMillis());
            plugin.getLogger().info("서버 정지 중 기절 보존: " + player.getName());
            return;
        }
        events.record(player, "death", "quit-while-fainted");
        penalty.apply(player, "quit-while-fainted");
        notifyDeath(player);
        health.set(id, rules.reviveHealth());
        var data = player.getPersistentDataContainer();
        data.remove(faintMark);
        var target = hospital(player.getLocation());
        data.set(reviveMark, PersistentDataType.STRING, target == null ? "" : spot(target)); // 접속 종료 저장에 함께 들어간다
        plugin.getLogger().info("가상 사망(기절 중 접속 종료): " + player.getName() + " → 다음 접속 때 "
                + (target == null ? "제자리" : describe(target)));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        fillVanilla(player);
        var data = player.getPersistentDataContainer();
        if (data.has(reviveMark)) {
            var at = data.get(reviveMark, PersistentDataType.STRING);
            // 접속 처리 중 텔레포트를 피해 다음 틱에 병원으로
            plugin.getServer().getScheduler().runTask(plugin, () -> reviveAfterQuit(player, at));
        } else if (data.has(faintMark) && !fainted.containsKey(player.getUniqueId())) {
            // 기절 중 서버가 정지·크래시했다 (직접 나갔다면 onQuit에서 사망 처리하고 표시를 지웠다): 같은 자리에서 이어 간다
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (player.isOnline()) {
                    resumeFaint(player);
                }
            });
        }
    }

    /** 저장된 남은 시간·기절 체력으로 기절을 다시 시작한다. 서버가 꺼져 있던 시간은 빼지 않는다. */
    private void resumeFaint(Player player) {
        var id = player.getUniqueId();
        if (fainted.containsKey(id)) {
            return;
        }
        var saved = readMark(player);
        long now = System.currentTimeMillis();
        var faint = new Faint(FaintClock.resume(rules.faint(), now, (long) saved[0]), saved[1]);
        fainted.put(id, faint);
        health.set(id, 0);
        writeMark(player, faint, now);
        layDown(player);
        player.saveData();
        long seconds = (faint.clock.remainingMillis(now) + 999) / 1000;
        messages.tell(player, "health.faint-resumed", "time", clock(seconds));
        plugin.getLogger().info("기절 이어 가기(서버 정지·크래시 뒤): " + player.getName() + " 남은 " + seconds + "초, 기절 체력 "
                + faint.health);
    }

    private void reviveAfterQuit(Player player, String at) {
        if (!player.isOnline()) {
            return; // 표시가 남아 다음 접속에서 다시 처리한다
        }
        var target = at == null || at.isEmpty() ? null : location(at);
        if (target == null) {
            target = hospital(player.getLocation());
        }
        player.setFireTicks(0);
        player.setFallDistance(0);
        if (target != null) {
            player.teleport(target);
        }
        player.getPersistentDataContainer().remove(reviveMark);
        player.saveData();
        messages.tell(player, "health.died-offline");
        plugin.getLogger().info("병원 부활(접속 종료 사망): " + player.getName() + " → " + (target == null ? "이동 없음" : describe(target)));
    }

    private static String spot(Location at) {
        return at.getWorld().getName() + "," + at.getX() + "," + at.getY() + "," + at.getZ() + "," + at.getYaw() + "," + at.getPitch();
    }

    /** {@link #spot} 형식을 읽는다. 월드가 없거나 형식이 틀리면 null. */
    private static Location location(String text) {
        var parts = text.split(",");
        if (parts.length != 6) {
            return null;
        }
        var world = Bukkit.getWorld(parts[0]);
        if (world == null) {
            return null;
        }
        try {
            return new Location(world, Double.parseDouble(parts[1]), Double.parseDouble(parts[2]), Double.parseDouble(parts[3]),
                    Float.parseFloat(parts[4]), Float.parseFloat(parts[5]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- 기절 중 제한

    private boolean blocked(Player player, FaintBlock block) {
        return rules.blocks(block) && fainted.containsKey(player.getUniqueId());
    }

    private void refuse(Player player, Cancellable event) {
        event.setCancelled(true);
        player.sendActionBar(messages.get("health.faint-blocked"));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        var call = emergencyCall;
        var player = event.getPlayer();
        if (call != null && fainted.containsKey(player.getUniqueId())
                && "119".equals(PlainTextComponentSerializer.plainText().serialize(event.message()).strip())) {
            event.setCancelled(true); // 신고 문구는 다른 사람에게 보이지 않는다
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && fainted.containsKey(player.getUniqueId())) {
                    call.accept(player);
                }
            });
            return;
        }
        if (blocked(player, FaintBlock.CHAT)) {
            event.setCancelled(true);
            messages.send(event.getPlayer(), "health.chat-blocked");
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!blocked(event.getPlayer(), FaintBlock.MOVE) || !event.hasChangedPosition()) {
            return;
        }
        // 시선은 돌릴 수 있다. 위치만 되돌린다 (떨어지는 중이면 아래로는 허용해 공중에 멈추지 않게 한다)
        var from = event.getFrom();
        var to = event.getTo();
        var kept = from.clone();
        kept.setYaw(to.getYaw());
        kept.setPitch(to.getPitch());
        if (to.getY() < from.getY() && !event.getPlayer().isOnGround()) {
            kept.setY(to.getY());
        }
        event.setTo(kept);
    }

    /**
     * 기절은 그 자리에서 구조를 기다린다: 명령·플러그인·진주·포털 등 모든 텔레포트를 막는다 (QA). {@link #movable}과 {@link #onMove}가
     * 되돌린 자리로 맞추는 것만 예외다. 되돌리는 것까지 막으면 본인 화면에서는 걸어 다닌다 (프리알파 결과 75).
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        var player = event.getPlayer();
        if (blocked(player, FaintBlock.MOVE) && !movable.test(player) && !putBack(event.getFrom(), event.getTo())) {
            refuse(player, event);
        }
    }

    private static boolean putBack(Location from, Location to) {
        return Objects.equals(from.getWorld(), to.getWorld())
                && HealthRules.sameSpot(to.getX() - from.getX(), to.getY() - from.getY(), to.getZ() - from.getZ());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFly(PlayerToggleFlightEvent event) {
        if (event.isFlying() && blocked(event.getPlayer(), FaintBlock.MOVE)) {
            refuse(event.getPlayer(), event);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (event.getEntered() instanceof Player player && blocked(player, FaintBlock.MOVE)) {
            refuse(player, event);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        var damager = event.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter
                ? shooter : event.getDamager() instanceof Player direct ? direct : null;
        if (damager != null && blocked(damager, FaintBlock.ATTACK)) {
            refuse(damager, event);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onWork(LivingWorkEvent event) {
        if (event.stage() == LivingWorkEvent.Stage.START && blocked(event.player(), FaintBlock.WORK)) {
            refuse(event.player(), event);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent event) {
        if (blocked(event.getPlayer(), FaintBlock.ITEM_USE)) {
            event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
            event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
            event.getPlayer().sendActionBar(messages.get("health.faint-blocked"));
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (blocked(event.getPlayer(), FaintBlock.ITEM_USE)) {
            refuse(event.getPlayer(), event);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onInteractAt(PlayerInteractAtEntityEvent event) {
        if (blocked(event.getPlayer(), FaintBlock.ITEM_USE)) {
            refuse(event.getPlayer(), event);
        }
    }

    /** 운영자도 막는다. 화면 단추가 부르는 명령은 이 이벤트를 거치지 않으므로 {@link #closeScreens}가 화면을 닫아 둔다. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (!fainted.containsKey(event.getPlayer().getUniqueId())) {
            return;
        }
        var label = event.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        var command = plugin.getServer().getCommandMap().getCommand(label);
        if (!config.faintCommands().contains(command == null ? label : command.getName().toLowerCase(Locale.ROOT))) {
            event.setCancelled(true);
            messages.send(event.getPlayer(), "health.faint-blocked");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        refuseHands(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        refuseHands(event.getWhoClicked(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        refuseHands(event.getWhoClicked(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        refuseHands(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        refuseHands(event.getPlayer(), event);
    }

    /** 옆에 떨어진 물건을 저절로 줍지 않는다. 계속 불리므로 알리지 않는다. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && blocked(player, FaintBlock.ITEM_USE)) {
            event.setCancelled(true);
        }
    }

    private void refuseHands(HumanEntity who, Cancellable event) {
        if (who instanceof Player player && blocked(player, FaintBlock.ITEM_USE)) {
            refuse(player, event);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (blocked(event.getPlayer(), FaintBlock.ITEM_USE)) {
            refuse(event.getPlayer(), event);
        }
    }

    // ---------------------------------------------------------------- 표시

    /**
     * {@code %shktown_health_*%}: health·_current·_max는 {@link VirtualHealth}, 기절 키는 여기서 준다.
     * health_fainted = "true"/"false", health_faint_seconds = 남은 초(기절 아니면 빈 값), health_faint_current = 기절 체력(올림).
     */
    public String placeholder(UUID player, String key) {
        var faint = fainted.get(player);
        return switch (key) {
            case "health_fainted" -> String.valueOf(faint != null);
            case "health_faint_seconds" -> faint == null ? ""
                    : String.valueOf((faint.clock.remainingMillis(System.currentTimeMillis()) + 999) / 1000);
            case "health_faint_current" -> faint == null ? "" : String.valueOf((int) Math.ceil(faint.health));
            default -> health.placeholder(player, key);
        };
    }
}
