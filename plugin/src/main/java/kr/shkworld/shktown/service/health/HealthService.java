package kr.shkworld.shktown.service.health;

import io.papermc.paper.event.player.AsyncChatEvent;
import kr.shkworld.shktown.config.health.HealthConfig;
import kr.shkworld.shktown.core.health.FaintClock;
import kr.shkworld.shktown.core.health.HealthRules;
import kr.shkworld.shktown.core.health.HealthRules.FaintBlock;
import kr.shkworld.shktown.listener.living.LivingWorkEvent;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
 *   <li>자연 회복: {@code natural-regen.vital}이 가득일 때만 최대 체력의 {@code cap-ratio}까지 초당 {@code per-second}.</li>
 *   <li>0HP → 기절: 별도 기절 체력({@code faint.health})을 주고 제한시간(의료대원 기획서 3.바)을 센다. 기절 중 피해는 기절
 *       체력에서 깎고 0이면 사망한다. 제한시간이 지나도 사망한다. 기절 중 막는 행동은 {@code faint.block}.</li>
 *   <li>사망: 같은 월드에서 가장 가까운 병원(없으면 월드 스폰)으로 옮기고 {@code revive-health}로 되살린다. 페널티는 없다 [임시].</li>
 * </ul>
 * 활동 구급대원 수는 공무직 작업 전까지 0명이다 ({@link #activeMedics}). 기절 상태는 접속을 끊어도 남고 시간도 흐른다:
 * 만료 뒤 접속하면 그때 사망 처리한다. 모두 메인 스레드에서 바뀌고 채팅 스레드는 기절 여부만 읽는다.
 */
public final class HealthService implements Listener {
    private static final long TICK = 20L;

    private final JavaPlugin plugin;
    private final VirtualHealth health;
    private final HealthRules rules;
    private final HealthConfig config;
    private final Messages messages;
    /** 자연 회복 조건 (배고픔 가득). 능력치가 꺼져 있으면 늘 false. */
    private final Predicate<UUID> regenAllowed;
    /** 피해를 따로 처리하는 콘텐츠 중인가 (도축 세션: 세션 체력을 도축이 든다). */
    private final Predicate<Player> exempt;
    private final Map<UUID, Faint> fainted = new ConcurrentHashMap<>();
    private volatile IntSupplier activeMedics = () -> 0;
    /** 병원 이동(가상 사망) 중인 플레이어: 기절 중 텔레포트 차단에서 뺀다. 메인 스레드 전용. */
    private UUID hospitalTrip;

    /** 기절 상태. 메인 스레드만 바꾸고 PlaceholderAPI 스레드는 읽기만 한다. */
    private static final class Faint {
        final FaintClock clock;
        volatile double health;

        Faint(FaintClock clock, double health) {
            this.clock = clock;
            this.health = health;
        }
    }

    public HealthService(JavaPlugin plugin, VirtualHealth health, HealthConfig config, Messages messages,
                         Predicate<UUID> regenAllowed, Predicate<Player> exempt) {
        this.plugin = plugin;
        this.health = health;
        this.config = config;
        this.rules = config.rules();
        this.messages = messages;
        this.regenAllowed = Objects.requireNonNull(regenAllowed);
        this.exempt = Objects.requireNonNull(exempt);
        if (rules.max() != health.max()) {
            throw new IllegalArgumentException("health.yml max(" + rules.max() + ")와 가상 체력 최대치(" + health.max() + ")가 다릅니다");
        }
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, TICK, TICK);
    }

    /** 공무직(의료) 작업이 활동 구급대원 수를 연결한다. */
    public void activeMedics(IntSupplier count) {
        this.activeMedics = Objects.requireNonNull(count);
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
            fainted.remove(id);
            health.set(id, value);
            return;
        }
        health.set(id, 0);
        if (!fainted.containsKey(id)) {
            faint(player);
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
        double vanilla = event.getFinalDamage() - absorption(event);
        if (!(vanilla > 0)) {
            return;
        }
        event.setDamage(0); // 바닐라 체력은 판정에 쓰지 않는다 (실제 사망 방지)
        if (exempt.test(player)) {
            return; // 도축 세션: 세션 체력은 도축이 든다. 세션 중 다른 피해는 무시한다 [임시]
        }
        hurt(player, rules.scale(vanilla));
    }

    @SuppressWarnings("deprecation") // DamageModifier: 흡수 수정치를 읽을 다른 API가 없다 (Paper 1.21)
    private static double absorption(EntityDamageEvent event) {
        var modifier = EntityDamageEvent.DamageModifier.ABSORPTION;
        return event.isApplicable(modifier) ? event.getDamage(modifier) : 0; // 흡수 수정치는 0 이하
    }

    /** 가상 피해. 기절 중이면 기절 체력에서 깎는다. */
    public void hurt(Player player, double amount) {
        if (!(amount > 0)) {
            return;
        }
        var id = player.getUniqueId();
        var faint = fainted.get(id);
        if (faint != null) {
            faint.health = Math.max(0, faint.health - amount);
            if (faint.health <= 0) {
                die(player);
            }
            return;
        }
        double left = health.value(id) - amount;
        health.set(id, left);
        if (left <= 0) {
            faint(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRegain(EntityRegainHealthEvent event) {
        // 바닐라 체력은 늘 가득이라 회복할 것이 없다. 자연 회복(SATIATED·REGEN)·포션·음식 모두 가상 체력과 무관하다.
        if (event.getEntity() instanceof Player) {
            event.setCancelled(true);
        }
    }

    /** 안전망: 다른 경로로 실제 사망이 일어나도 아이템·경험치를 잃지 않게 한다 (POL-048 ③). */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent event) {
        plugin.getLogger().warning("실제 Minecraft 사망 발생(가상 체력 밖 경로): " + event.getPlayer().getName()
                + " 원인=" + (event.getPlayer().getLastDamageCause() == null ? "?" : event.getPlayer().getLastDamageCause().getCause()));
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setKeepLevel(true);
        event.setDroppedExp(0);
    }

    // ---------------------------------------------------------------- 기절·사망

    private void faint(Player player) {
        var clock = FaintClock.start(rules.faint(), System.currentTimeMillis(), activeMedics.getAsInt());
        fainted.put(player.getUniqueId(), new Faint(clock, rules.faint().health()));
        if (rules.blocks(FaintBlock.MOVE) && player.isInsideVehicle()) {
            player.leaveVehicle(); // 탈것으로 자리를 벗어나지 못하게
        }
        player.sendMessage(messages.get("health.fainted", "minutes", Math.round(clock.limitMillis() / 60_000.0)));
        plugin.getLogger().info("기절: " + player.getName() + " 제한 " + clock.limitMillis() / 1000 + "초");
    }

    private void die(Player player) {
        var id = player.getUniqueId();
        fainted.remove(id);
        health.set(id, rules.reviveHealth());
        // 용암·불에서 기절했다가 부활하자마자 다시 피해를 받는 반복을 막는다 (QA)
        player.setFireTicks(0);
        player.setFallDistance(0);
        var target = hospital(player.getLocation());
        if (target != null) {
            hospitalTrip = id;
            try {
                player.teleport(target);
            } finally {
                hospitalTrip = null;
            }
        }
        player.sendMessage(messages.get("health.died"));
        plugin.getLogger().info("가상 사망: " + player.getName() + " → " + (target == null ? "이동 없음" : describe(target)));
    }

    /** 같은 월드의 가장 가까운 병원. 없으면 그 월드의 스폰 [임시]. */
    private Location hospital(Location from) {
        var world = from.getWorld();
        if (world == null) {
            return null;
        }
        Location best = null;
        for (var spot : config.hospitals()) {
            if (!spot.world().equals(world.getName())) {
                continue;
            }
            var candidate = new Location(world, spot.x(), spot.y(), spot.z(), spot.yaw(), spot.pitch());
            if (best == null || candidate.distanceSquared(from) < best.distanceSquared(from)) {
                best = candidate;
            }
        }
        return best != null ? best : world.getSpawnLocation();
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
                var faint = fainted.get(id);
                if (faint != null) {
                    if (medics == 0) {
                        faint.clock.medicsGone(now);
                    }
                    if (faint.clock.expired(now)) {
                        die(player);
                    } else {
                        long seconds = (faint.clock.remainingMillis(now) + 999) / 1000;
                        player.sendActionBar(messages.get("health.faint-bar", "time", clock(seconds)));
                    }
                    continue;
                }
                if (rules.regenPerSecond() > 0 && !creative(player) && regenAllowed.test(id)) {
                    double current = health.value(id);
                    double next = rules.regenerate(current, TICK / 20.0);
                    if (next != current) {
                        health.set(id, next);
                    }
                }
            } catch (RuntimeException error) {
                plugin.getLogger().log(Level.WARNING, "체력 처리 실패: " + player.getName(), error);
            }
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

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        var faint = fainted.get(player.getUniqueId());
        fillVanilla(player);
        if (faint != null && faint.clock.expired(System.currentTimeMillis())) {
            // 오프라인 동안 제한시간이 지났다: 접속한 다음 틱에 병원으로 (접속 처리 중 텔레포트 피함)
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && fainted.containsKey(player.getUniqueId())) {
                    die(player);
                }
            });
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
        if (blocked(event.getPlayer(), FaintBlock.CHAT)) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(messages.get("health.chat-blocked"));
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

    /** 기절은 그 자리에서 구조를 기다린다: 명령·플러그인·진주 등 모든 텔레포트를 막는다 (병원 이동만 허용, QA). */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        var player = event.getPlayer();
        if (blocked(player, FaintBlock.MOVE) && !player.getUniqueId().equals(hospitalTrip)) {
            refuse(player, event);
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
