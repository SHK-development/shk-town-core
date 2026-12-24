package kr.shkworld.shktown.service.vitals;

import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import kr.shkworld.shktown.config.vitals.VitalsConfig;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.core.vitals.BuffSources;
import kr.shkworld.shktown.core.vitals.BuffTimers;
import kr.shkworld.shktown.core.vitals.DecayAction;
import kr.shkworld.shktown.core.vitals.DecayCounters;
import kr.shkworld.shktown.core.vitals.VitalEffects;
import kr.shkworld.shktown.core.vitals.VitalLevel;
import kr.shkworld.shktown.core.vitals.VitalRules;
import kr.shkworld.shktown.core.vitals.Work;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.living.LivingWorkEvent;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.vitals.PlayerVitalsStorage;
import kr.shkworld.shktown.event.TutorialCompletedEvent;
import kr.shkworld.shktown.service.health.VirtualHealth;
import kr.shkworld.shktown.service.license.TutorialProgress;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Difficulty;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerToggleSprintEvent;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * 능력치 (POLICIES-POL-089: 배고픔·목마름, vitals.yml로 더 늘릴 수 있다). 능력치마다 0~최대치이며 행동(접속 시간·달리기·점프·
 * 수영·근접 공격·벌목/채광/낚시·농사, VITAL-REQ-008·009)이 횟수·거리로 쌓일 때마다 정수만큼 줄고 아이템으로 오른다
 * ({@link DecayAction}, 누적 수량은 저장하지 않는다). 0이면 그 능력치의 효과(감속·달리기 불가·생활 작업 불가)가
 * 걸린다({@link VitalEffects}). 체력은 저장·감소 규칙이 미결이라 {@link VirtualHealth}가 맡고 여기서는 표시 이름만 맞춘다.
 *
 * <p><b>바닐라 허기</b>는 쓰지 않는다. 값을 고정해 바닐라 규칙만 빌린다: 평소 {@link #NORMAL_FOOD_LEVEL}(20 미만이라 언제든
 * 먹을 수 있고 6 초과라 달릴 수 있다), 달리기를 막을 때 {@link #BLOCK_SPRINT_FOOD_LEVEL}(클라이언트가 스스로 달리기를 멈춘다).
 * 허기 줄 그림은 UI 리소스팩이 숨긴다. 난이도가 평화로움이면 서버가 이벤트 없이 허기를 0.5초마다 1씩 올리므로 {@link #holdFoodLevel}이
 * 같은 간격으로 되돌린다.
 *
 * <p><b>저장</b>: 접속 때 비동기로 읽고, 읽기 전에는 줄지도 막지도 않는다. 5분마다 바뀐 값을, 접속 종료 때 그 플레이어를
 * 저장 전용 스레드 하나에서 차례로 저장하고(늦게 만든 값이 먼저 쓰인 값에 덮이지 않게), 플러그인 종료 때 남은 값을 동기로 저장한다. 경제 자산이 아니라 강제 종료 때 마지막 저장 이후 변화는 잃는다.
 * 읽기에 실패한 플레이어는 이번 접속 동안 능력치를 적용하지 않는다(최대치로 덮어써 저장하지 않기 위해).
 *
 * <p><b>버프</b>: 켜진 음식·음료 버프와 남은 시간({@link BuffTimers})을 든다. 다른 출처와는 {@link BuffSources}에서 더하고, 능력치에
 * 걸리는 버프(이동속도, 허기·갈증 최대치와 회복량)는 그 합을 읽어 여기서 맞춘다. 서버를 다시 켜면 사라진다.
 *
 * <p>값은 메인 스레드가 바꾸고 PlaceholderAPI·BetterHud 스레드는 읽기만 한다(불변 값을 동시 맵에 둔다).
 */
public final class VitalsService implements Listener, BuffLookup {
    /** 능력치 하나에 걸리는 버프: 최대치 증가, 회복량 증가율, 소모 감소율. 표에 없는 능력치는 버프가 없다. */
    private record VitalBuffs(BuffEffect max, BuffEffect restore, BuffEffect save) {}

    private static final Map<String, VitalBuffs> VITAL_BUFFS = Map.of(
            "hunger", new VitalBuffs(BuffEffect.MAX_HUNGER, BuffEffect.RESTORE_HUNGER, BuffEffect.SAVE_HUNGER),
            "thirst", new VitalBuffs(BuffEffect.MAX_THIRST, BuffEffect.RESTORE_THIRST, BuffEffect.SAVE_THIRST));

    static final int NORMAL_FOOD_LEVEL = 19;
    static final int BLOCK_SPRINT_FOOD_LEVEL = 6;
    /** 평화로움 난이도에서 서버가 허기를 올리는 간격과 같다. */
    private static final long HOLD_FOOD_TICKS = 10;
    private static final long NOTICE_MILLIS = 3_000;
    /** HUD 버프 칸 수 (UI/UX 2026-12-16). 넘는 수는 buff_more로 알린다. */
    static final int SHOWN_BUFFS = 6;
    private static final long SAVE_PERIOD_TICKS = 20L * 60 * 5;
    /** 이동 한 번에 이 거리를 넘으면 순간이동 등으로 보고 거리에 넣지 않는다. */
    private static final double MAX_STEP_BLOCKS = 8;

    private final JavaPlugin plugin;
    private final DataSource source;
    private final PlayerVitalsStorage storage;
    /** 다시 읽기(/shktown reload vitals)로 바뀐다. 능력치 종류(ID)는 바뀌지 않는다. */
    private volatile VitalsConfig config;
    private volatile Map<String, VitalRules> rules;
    private final Messages messages;
    private final VirtualHealth health;
    /** 튜토리얼 마침 여부 조회 (VITAL-REQ-010). 없으면 튜토리얼 정지를 쓰지 않는다 */
    private final TutorialProgress tutorial;
    /** 모든 출처를 더한 버프. 이 서비스의 {@link #total}은 음식·음료 버프만 돌려준다. */
    private final BuffLookup allBuffs;
    /**
     * 접속 중인 플레이어가 튜토리얼을 마쳤는지 (true면 아직 튜토리얼 중). 접속할 때 한 번 읽고 {@link TutorialCompletedEvent}로 갱신한다.
     * 읽기 전이거나 읽지 못했으면 없다(멈추지 않는다).
     */
    private final Map<UUID, Boolean> inTutorial = new ConcurrentHashMap<>();
    private final NamespacedKey speedKey;
    /** 이동속도 버프(speed_*)용 수정치 키. 배고픔 0 감속({@link #speedKey})과 따로 둬서 서로 지우지 않는다 */
    private final NamespacedKey buffSpeedKey;
    /** 플레이어 → (능력치 ID → 값). 안쪽 맵은 바꾸지 않고 통째로 갈아 끼운다. */
    private final Map<UUID, Map<String, VitalLevel>> levels = new ConcurrentHashMap<>();
    private final Set<UUID> dirty = ConcurrentHashMap.newKeySet();
    private final Map<UUID, BuffTimers> buffs = new ConcurrentHashMap<>();
    /** 플레이어 → 능력치 ID → 행동별 누적 수량 (VITAL-REQ-008·009). 메인 스레드만 다루며 저장하지 않는다 (접속을 끊으면 한 단위 미만을 잃는다). */
    private final Map<UUID, Map<String, DecayCounters>> counters = new HashMap<>();
    private final Map<UUID, Long> lastNotice = new HashMap<>();
    /** 저장은 이 스레드 하나에서 순서대로 한다 (주기 저장과 접속 종료 저장이 겹쳐도 나중 값이 마지막에 쓰인다, QA T-CORE-024). */
    private final ExecutorService saver = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "SHKTown-vitals-save");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * @param health   공통 가상 체력 ({@code %shktown_vital_health%}). 없으면 null
     * @param tutorial 튜토리얼 마침 여부. 없으면 null (튜토리얼 정지를 쓰지 않음)
     * @param allBuffs 모든 출처를 더한 버프. 최대치·회복량·이동속도를 여기서 읽는다
     */
    public VitalsService(JavaPlugin plugin, DataSource source, PlayerVitalsStorage storage, VitalsConfig config, Messages messages,
                         VirtualHealth health, TutorialProgress tutorial, BuffLookup allBuffs) {
        this.plugin = plugin;
        this.source = source;
        this.storage = storage;
        this.config = config;
        this.rules = byId(config);
        this.messages = messages;
        this.health = health;
        this.tutorial = tutorial;
        this.allBuffs = allBuffs;
        this.speedKey = new NamespacedKey(plugin, "vitals_empty");
        this.buffSpeedKey = new NamespacedKey(plugin, "buff_speed");
    }

    private static Map<String, VitalRules> byId(VitalsConfig config) {
        var rules = new LinkedHashMap<String, VitalRules>();
        config.vitals().forEach(rule -> rules.put(rule.id(), rule));
        return java.util.Collections.unmodifiableMap(rules);
    }

    /**
     * 다시 읽은 설정을 확인하고 적용할 일을 돌려준다. 저장된 값이 능력치 ID에 묶여 있어 능력치를 넣거나 빼는 것은 거절한다.
     * 최대치가 바뀌면 현재 값은 그대로 두고 새 최대치를 넘는 만큼만 자른다.
     */
    public Runnable reload(VitalsConfig next) {
        var nextRules = byId(next);
        if (!nextRules.keySet().equals(rules.keySet())) {
            throw new IllegalArgumentException("능력치를 넣거나 빼려면 서버를 다시 켜야 합니다: " + rules.keySet() + " → " + nextRules.keySet());
        }
        return () -> {
            config = next;
            rules = nextRules;
            levels.replaceAll((player, values) -> {
                var resized = new HashMap<String, VitalLevel>();
                values.forEach((id, level) -> resized.put(id, new VitalLevel(level.value(), max(player, nextRules.get(id)))));
                return Map.copyOf(resized);
            });
            plugin.getServer().getOnlinePlayers().forEach(player -> {
                if (levels.containsKey(player.getUniqueId())) {
                    apply(player, effects(player.getUniqueId()));
                }
            });
        };
    }

    public void enable() {
        var server = plugin.getServer();
        server.getPluginManager().registerEvents(this, plugin);
        server.getOnlinePlayers().forEach(this::load);
        server.getScheduler().runTaskTimer(plugin, this::tick, 20, 20);
        server.getScheduler().runTaskTimer(plugin, this::holdFoodLevel, HOLD_FOOD_TICKS, HOLD_FOOD_TICKS);
        server.getScheduler().runTaskTimer(plugin, this::saveDirty, SAVE_PERIOD_TICKS, SAVE_PERIOD_TICKS);
        plugin.getLogger().info("능력치: " + String.join(", ", rules.keySet()) + ", 버프 종류 " + config.buffs().size() + "개");
    }

    /** 인벤토리에 버프 목록을 보일지 (vitals.yml buff-list). */
    public boolean buffListShown() {
        return config.buffList();
    }

    /** 화면에 보일 버프 이름과 수치. */
    public String buffLabel(String buffId) {
        var kind = config.buffs().get(buffId);
        return kind == null ? buffId : kind.label();
    }

    /** 플레이어에게 띄울 상시 HUD (vitals.yml huds). */
    public List<String> huds() {
        return config.huds();
    }

    /** 플러그인 종료: 남은 값을 동기로 저장하고 감속을 걷는다. */
    public void close() {
        for (var player : plugin.getServer().getOnlinePlayers()) {
            removeSlowness(player);
            removeBuffSpeed(player);
        }
        saver.shutdown();
        try {
            if (!saver.awaitTermination(10, TimeUnit.SECONDS)) {
                plugin.getLogger().warning("능력치 저장 대기열이 10초 안에 끝나지 않았습니다. 남은 값은 아래에서 다시 저장합니다.");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
        var snapshot = Map.copyOf(levels);
        if (snapshot.isEmpty()) {
            return;
        }
        try (var connection = source.getConnection()) {
            long now = System.currentTimeMillis();
            for (var entry : snapshot.entrySet()) {
                storage.save(connection, entry.getKey(), values(entry.getValue()), now);
            }
        } catch (SQLException | RuntimeException error) {
            plugin.getLogger().log(Level.SEVERE, "종료 시 능력치 저장 실패 (" + snapshot.size() + "명, 마지막 주기 저장 값이 남음)", error);
        }
    }

    // ---------------------------------------------------------------- 값

    public Set<String> vitalIds() {
        return rules.keySet();
    }

    /** vitals.yml restore에 회복량이 적힌 아이템 ID (요리 섭취와 같은 아이템을 두 번 적용하지 않으려고 쓴다). */
    public Set<String> restoreItems() {
        var items = new java.util.HashSet<String>();
        rules.values().forEach(rule -> items.addAll(rule.restore().keySet()));
        return items;
    }

    /** 읽기 전이거나 읽기에 실패했거나 모르는 능력치면 비어 있다. */
    public Optional<VitalLevel> level(UUID player, String vital) {
        var values = levels.get(player);
        return values == null ? Optional.empty() : Optional.ofNullable(values.get(vital));
    }

    /**
     * 화면 값이 기준 이상인가 (자연 회복 조건, VITAL-REQ-004). 값은 접속 중 소수로 줄어 들므로 화면에 보이는 올림 값으로
     * 판정한다. 읽기 전·없는 능력치면 false.
     */
    public boolean atLeast(UUID player, String vital, int min) {
        return level(player, vital).map(level -> level.shown() >= min).orElse(false);
    }

    /** 운영 명령용: 값을 정한다. 읽기 전이거나 모르는 능력치면 false. */

    public boolean set(Player player, String vital, double value) {
        var rule = rules.get(vital);
        var values = levels.get(player.getUniqueId());
        if (rule == null || values == null) {
            return false;
        }
        update(player, Map.of(vital, new VitalLevel(value, max(player.getUniqueId(), rule))));
        return true;
    }

    /** 버프를 켠다 (같은 ID면 시간·횟수 합산). 버프 종류가 vitals.yml에 없으면 false. */
    public boolean addBuff(UUID player, String buffId, long durationMillis, Integer uses) {
        if (!config.buffs().containsKey(buffId)) {
            return false;
        }
        buffs.computeIfAbsent(player, id -> new BuffTimers()).add(buffId, durationMillis, uses, System.currentTimeMillis());
        return true;
    }

    /**
     * 먹거나 마셔서 능력치가 바뀐다 (COOK-REQ-030). 값은 능력치 ID → 변화량이고 양수는 회복, 음수는 감소다. 0~최대치로 자르며
     * 가득 차 있어도 적용된다. 읽기 전이거나 바뀐 능력치가 없으면 false.
     */
    public boolean change(Player player, Map<String, Integer> deltas) {
        var values = levels.get(player.getUniqueId());
        if (values == null) {
            return false;
        }
        var changed = new LinkedHashMap<String, VitalLevel>();
        Component notice = null;
        for (var rule : rules.values()) {
            int delta = deltas.getOrDefault(rule.id(), 0);
            var old = values.get(rule.id());
            if (delta == 0 || old == null) {
                continue;
            }
            var buff = VITAL_BUFFS.get(rule.id());
            if (delta > 0 && buff != null) {
                delta = BuffMath.increased(delta, allBuffs.total(player.getUniqueId(), buff.restore()));
            }
            var next = old.change(delta);
            changed.put(rule.id(), next);
            var line = messages.get(delta > 0 ? "vitals.restored" : "vitals.reduced", "vital", rule.name(),
                    "amount", Math.abs(delta), "current", next.shown(), "max", next.max());
            notice = notice == null ? line : notice.append(Component.text("  ")).append(line);
        }
        if (changed.isEmpty()) {
            return false;
        }
        update(player, changed);
        player.sendActionBar(notice);
        return true;
    }

    /** 버프가 바뀐 직후 이동속도 등 속성 효과를 바로 맞춘다 (평소에는 {@link #tick}이 매초 맞춘다). */
    public void refreshBuffs(Player player) {
        syncBuffSpeed(player);
    }

    /**
     * 켜진 이동속도 버프 합을 이동속도 속성에 더한다 (core/buffs.md, 개조의 페널티는 음수). 합이 0이면 수정치를 걷는다.
     * 저장되지 않는 수정치라 접속 종료·서버 종료 뒤 남지 않고, 리스폰·월드 이동으로 지워져도 매초 다시 맞춘다.
     */
    private void syncBuffSpeed(Player player) {
        var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed == null) {
            return;
        }
        double wanted = allBuffs.total(player.getUniqueId(), BuffEffect.SPEED);
        var current = speed.getModifier(buffSpeedKey);
        if (wanted == 0) {
            if (current != null) {
                speed.removeModifier(buffSpeedKey);
            }
            return;
        }
        if (current != null) {
            if (Math.abs(current.getAmount() - wanted) < 1e-9) {
                return;
            }
            speed.removeModifier(buffSpeedKey);
        }
        speed.addTransientModifier(new AttributeModifier(buffSpeedKey, wanted, AttributeModifier.Operation.ADD_NUMBER));
    }

    /** 버프를 더한 최대치. */
    private int max(UUID player, VitalRules rule) {
        var buff = VITAL_BUFFS.get(rule.id());
        return buff == null ? rule.max() : rule.max() + (int) Math.max(0, allBuffs.total(player, buff.max()));
    }

    /** 최대치 버프가 바뀌었으면 맞춘다. 늘어도 현재 값은 그대로이고, 줄면 넘는 만큼만 잘린다. */
    private void syncMax(Player player) {
        var values = levels.get(player.getUniqueId());
        if (values == null) {
            return;
        }
        var changed = new HashMap<String, VitalLevel>();
        for (var rule : rules.values()) {
            var level = values.get(rule.id());
            int max = max(player.getUniqueId(), rule);
            if (level != null && level.max() != max) {
                changed.put(rule.id(), new VitalLevel(level.value(), max));
            }
        }
        if (!changed.isEmpty()) {
            update(player, changed);
        }
    }

    private void removeBuffSpeed(Player player) {
        var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed != null) {
            speed.removeModifier(buffSpeedKey);
        }
    }

    @Override
    public double total(UUID player, BuffEffect effect) {
        var timers = buffs.get(player);
        return timers == null ? 0 : timers.total(config.buffs()::get, effect, System.currentTimeMillis());
    }

    @Override
    public void spendUse(UUID player, BuffEffect effect) {
        var timers = buffs.get(player);
        if (timers != null) {
            timers.spendUses(config.buffs()::get, effect, System.currentTimeMillis());
        }
    }

    public List<BuffTimers.Active> buffs(UUID player) {
        var timers = buffs.get(player);
        return timers == null ? List.of() : timers.active(System.currentTimeMillis());
    }

    private VitalEffects effects(UUID player) {
        var values = levels.get(player);
        return values == null ? VitalEffects.NONE : VitalEffects.of(rules.values(), values);
    }

    /**
     * 행동 하나가 일어났다 (VITAL-REQ-008·009): 능력치마다 누적 수량을 올리고 단위가 찼으면 정수만큼 뺀다.
     * 읽기 전이거나 감소를 멈춘 상태({@link #paused})면 세지 않는다.
     *
     * @param quantity 이번에 쌓인 수량 (초·블록·번)
     */
    private void count(Player player, DecayAction action, double quantity) {
        var id = player.getUniqueId();
        var values = levels.get(id);
        if (values == null || paused(player)) {
            return;
        }
        var changed = new HashMap<String, VitalLevel>();
        for (var rule : rules.values()) {
            var step = rule.step(action);
            var old = values.get(rule.id());
            if (step.isEmpty() || old == null) {
                continue;
            }
            var buff = VITAL_BUFFS.get(rule.id());
            double used = buff == null ? quantity : BuffMath.saved(quantity, allBuffs.total(id, buff.save()));
            int amount = counters.computeIfAbsent(id, key -> new HashMap<>())
                    .computeIfAbsent(rule.id(), key -> new DecayCounters()).add(action, step.get(), used);
            if (amount > 0 && !old.empty()) {
                changed.put(rule.id(), old.change(-amount));
            }
        }
        if (!changed.isEmpty()) {
            update(player, changed);
        }
    }

    /**
     * 감소를 멈추는 상태인가 (VITAL-REQ-010). 창작·관전 모드, 튜토리얼 중({@code pause.tutorial}), [임시] 설정한 권한
     * ({@code pause.permission})이나 월드({@code pause.worlds}).
     * 잠수 알바·기절·교도소 수감 중에는 멈추지 않는다. 오프라인은 접속 중이 아니라 세지 않는다.
     */
    private boolean paused(Player player) {
        var mode = player.getGameMode();
        if (mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR) {
            return true;
        }
        var pause = config.pause();
        if (pause.tutorial() && Boolean.TRUE.equals(inTutorial.get(player.getUniqueId()))) {
            return true;
        }
        return (!pause.permission().isEmpty() && player.hasPermission(pause.permission()))
                || pause.worlds().contains(player.getWorld().getName());
    }

    /** 값을 바꾸고, 0이 되거나 0에서 벗어난 능력치를 안내하고, 효과가 달라졌으면 다시 건다. */
    private void update(Player player, Map<String, VitalLevel> changed) {
        var id = player.getUniqueId();
        var old = levels.get(id);
        if (old == null) {
            return;
        }
        var next = new HashMap<>(old);
        next.putAll(changed);
        var before = VitalEffects.of(rules.values(), old);
        levels.put(id, Map.copyOf(next));
        dirty.add(id);
        for (var entry : changed.entrySet()) {
            var previous = old.get(entry.getKey());
            var rule = rules.get(entry.getKey());
            if (previous != null && rule != null && previous.empty() != entry.getValue().empty()) {
                messages.tell(player, entry.getValue().empty() ? "vitals.empty" : "vitals.recovered",
                        "vital", rule.name());
            }
        }
        var after = VitalEffects.of(rules.values(), next);
        if (!after.equals(before)) {
            apply(player, after);
        }
    }

    /** 감속·달리기 불가를 지금 효과에 맞춘다. */
    private void apply(Player player, VitalEffects effects) {
        removeSlowness(player);
        if (effects.speed() < 0) {
            var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
            if (speed != null) {
                // 저장되지 않는 수정치: 접속 종료·서버 종료 뒤 남지 않는다
                speed.addTransientModifier(new AttributeModifier(speedKey, effects.speed(),
                        AttributeModifier.Operation.MULTIPLY_SCALAR_1));
            }
        }
        if (effects.sprintBlock().isPresent()) {
            player.setSprinting(false);
        }
        player.setFoodLevel(foodLevel(player, effects));
    }

    /** 고정할 허기 값. 평화로움에서는 다음에 맞출 때까지 1이 오르므로 1 낮게 둔다 (20이 되면 음식을 먹을 수 없고, 7이 되면 달릴 수 있다). */
    private static int foodLevel(Player player, VitalEffects effects) {
        int level = effects.sprintBlock().isPresent() ? BLOCK_SPRINT_FOOD_LEVEL : NORMAL_FOOD_LEVEL;
        return player.getWorld().getDifficulty() == Difficulty.PEACEFUL ? level - 1 : level;
    }

    private void holdFoodLevel() {
        for (var player : plugin.getServer().getOnlinePlayers()) {
            int level = foodLevel(player, effects(player.getUniqueId()));
            if (player.getFoodLevel() != level) {
                player.setFoodLevel(level);
            }
        }
    }

    private void removeSlowness(Player player) {
        var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed != null) {
            speed.removeModifier(speedKey);
        }
    }

    /** 같은 안내를 계속 띄우지 않는다. */
    private void notice(Player player, Component message) {
        long now = System.currentTimeMillis();
        var last = lastNotice.get(player.getUniqueId());
        if (last == null || now - last >= NOTICE_MILLIS) {
            lastNotice.put(player.getUniqueId(), now);
            player.sendActionBar(message);
        }
    }

    // ---------------------------------------------------------------- 시간·행동

    /** 1초마다: 버프 속도를 맞추고 접속 시간을 센다. */
    private void tick() {
        for (var player : plugin.getServer().getOnlinePlayers()) {
            syncBuffSpeed(player);
            syncMax(player);
            count(player, DecayAction.TIME, 1);
        }
    }

    /** 생활 작업을 시작할 때 능력치가 0이면 막는다 (VITAL-REQ-012: 허기·갈증으로 체력이 줄지는 않는다). */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onWork(LivingWorkEvent event) {
        if (event.stage() != LivingWorkEvent.Stage.START) {
            return;
        }
        var player = event.player();
        var block = effects(player.getUniqueId()).workBlock();
        if (block.isPresent()) {
            event.setCancelled(true);
            notice(player, messages.get("vitals.work-blocked", "vital", block.get().name()));
        }
    }

    /**
     * 생활 작업을 센다. 벌목·채광·낚시는 시작(다른 곳에서 막지 않은 것)에서 세어 성공·실패를 가리지 않고, 농사는 심기·수확을
     * 마칠 때 센다. 도축은 근접 공격으로 이미 세므로 세지 않는다 (이중 차감 없음).
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorkCounted(LivingWorkEvent event) {
        var action = DecayAction.of(event.work());
        boolean counted = event.work() == Work.FARMING
                ? event.stage() == LivingWorkEvent.Stage.DONE
                : event.stage() == LivingWorkEvent.Stage.START;
        if (action.isPresent() && counted) {
            count(event.player(), action.get(), 1);
        }
    }

    /** 근접 공격 (도축 공격 포함). 투사체·총·폭발은 세지 않는다. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMelee(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player && event.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK
                && event.getEntity() instanceof LivingEntity) {
            count(player, DecayAction.MELEE, 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJump(PlayerJumpEvent event) {
        count(event.getPlayer(), DecayAction.JUMP, 1);
    }

    /** 달리기·수영 거리 (수평). 걷기는 세지 않는다. 탈것·활공·비행·순간이동 크기의 이동은 거리로 세지 않는다. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        var player = event.getPlayer();
        var to = event.getTo();
        var from = event.getFrom();
        if (to.getWorld() != from.getWorld() || !event.hasChangedPosition()) {
            return;
        }
        boolean swimming = player.isInWater() && !player.isOnGround();
        if (!swimming && !player.isSprinting()) {
            return;
        }
        if (player.isInsideVehicle() || player.isGliding() || player.isFlying()) {
            return;
        }
        double dx = to.getX() - from.getX();
        double dz = to.getZ() - from.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance > MAX_STEP_BLOCKS) {
            return;
        }
        count(player, swimming ? DecayAction.SWIM : DecayAction.SPRINT, distance);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSprint(PlayerToggleSprintEvent event) {
        if (!event.isSprinting()) {
            return;
        }
        var block = effects(event.getPlayer().getUniqueId()).sprintBlock();
        if (block.isPresent()) {
            event.setCancelled(true);
            notice(event.getPlayer(), messages.get("vitals.sprint-blocked", "vital", block.get().name()));
        }
    }

    /** 바닐라 허기는 쓰지 않는다: 먹기·소모로 바뀌려 해도 고정값으로 되돌린다. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onFoodLevel(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player) {
            event.setCancelled(false);
            event.setFoodLevel(foodLevel(player, effects(player.getUniqueId())));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        var player = event.getPlayer();
        if (!levels.containsKey(player.getUniqueId())) {
            return;
        }
        var item = event.getItem();
        String id = CustomItems.id(item);
        if (id.isEmpty()) {
            id = item.getType().getKey().toString();
        }
        var deltas = new HashMap<String, Integer>();
        for (var rule : rules.values()) {
            deltas.put(rule.id(), rule.restore(id));
        }
        change(player, deltas);
    }

    // ---------------------------------------------------------------- 접속·저장

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer());
    }

    /** 리스폰·월드 이동은 바닐라 허기(20)와 속성을 새로 정하므로 다음 틱에 효과를 다시 건다 (QA T-CORE-024). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        reapplyNextTick(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        reapplyNextTick(event.getPlayer());
    }

    private void reapplyNextTick(Player player) {
        var id = player.getUniqueId();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                apply(online, effects(id)); // 읽기 전이면 효과 없음: 평소 허기 고정값만 넣는다
                syncBuffSpeed(online);
            }
        });
    }

    /** 튜토리얼을 마쳤다: 이 순간부터 줄어든다. 읽기가 끝나기 전에 와도 이후 읽기 결과가 덮지 못한다. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onTutorialCompleted(TutorialCompletedEvent event) {
        if (plugin.getServer().getPlayer(event.player()) != null) {
            inTutorial.put(event.player(), false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        var id = player.getUniqueId();
        inTutorial.remove(id);
        removeSlowness(player);
        removeBuffSpeed(player);
        lastNotice.remove(id);
        counters.remove(id);
        var values = levels.get(id);
        if (values == null) {
            return;
        }
        dirty.remove(id);
        // 저장이 끝날 때까지 값을 들고 있는다: 그 사이 다시 접속하면 DB 대신 이 값을 쓴다 (늦게 끝난 저장이 덮어쓰지 않게).
        submitSave(() -> {
            boolean saved = save(Map.of(id, values));
            if (plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    // 그 사이 다시 접속했거나(접속 중) 다시 나가 새 값이 생겼으면(다른 저장이 맡는다) 건드리지 않는다
                    if (plugin.getServer().getPlayer(id) == null && levels.get(id) == values) {
                        if (saved) {
                            levels.remove(id);
                        } else {
                            dirty.add(id); // 다음 주기 저장에서 다시 시도한다
                        }
                    }
                });
            }
        });
    }

    /** 접속 때 한 번: 튜토리얼을 마쳤는지 비동기로 읽는다. 읽지 못하면 멈추지 않는다 (능력치를 막는 쪽이 더 나쁘다). */
    private void loadTutorial(UUID id) {
        if (tutorial == null || !config.pause().tutorial()) {
            return;
        }
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            boolean completed;
            try (var connection = source.getConnection()) {
                completed = tutorial.completed(connection, id);
            } catch (SQLException | RuntimeException error) {
                plugin.getLogger().log(Level.WARNING, "튜토리얼 마침 여부를 읽지 못해 감소를 멈추지 않습니다: player=" + id, error);
                return;
            }
            if (completed || !plugin.isEnabled()) {
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (plugin.getServer().getPlayer(id) != null) {
                    inTutorial.putIfAbsent(id, true);
                }
            });
        });
    }

    private void load(Player player) {
        var id = player.getUniqueId();
        loadTutorial(id);
        var held = levels.get(id);
        if (held != null) {
            apply(player, VitalEffects.of(rules.values(), held));
            return;
        }
        player.setFoodLevel(NORMAL_FOOD_LEVEL);
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            Map<String, Double> stored;
            try (var connection = source.getConnection()) {
                stored = storage.load(connection, id);
            } catch (SQLException | RuntimeException error) {
                plugin.getLogger().log(Level.SEVERE, "능력치를 읽지 못해 이번 접속 동안 능력치를 적용하지 않습니다: player=" + id, error);
                return;
            }
            if (!plugin.isEnabled()) {
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                var online = plugin.getServer().getPlayer(id);
                var loaded = new HashMap<String, VitalLevel>();
                for (var rule : rules.values()) {
                    var value = stored.get(rule.id());
                    int max = max(id, rule);
                    loaded.put(rule.id(), value == null ? VitalLevel.full(max) : new VitalLevel(value, max));
                }
                if (online != null && levels.putIfAbsent(id, Map.copyOf(loaded)) == null) {
                    apply(online, VitalEffects.of(rules.values(), loaded));
                }
            });
        });
    }

    private void saveDirty() {
        if (dirty.isEmpty()) {
            return;
        }
        var batch = new HashMap<UUID, Map<String, VitalLevel>>();
        for (var id : List.copyOf(dirty)) {
            dirty.remove(id);
            var values = levels.get(id);
            if (values != null) {
                batch.put(id, values);
            }
        }
        submitSave(() -> {
            if (!save(batch)) {
                dirty.addAll(batch.keySet());
            }
        });
    }

    /** 종료 중이면 맡지 않는다: close()가 남은 값을 동기로 저장한다. */
    private void submitSave(Runnable task) {
        try {
            saver.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException closing) {
            // 종료 중
        }
    }

    private boolean save(Map<UUID, Map<String, VitalLevel>> batch) {
        try (var connection = source.getConnection()) {
            long now = System.currentTimeMillis();
            for (var entry : batch.entrySet()) {
                storage.save(connection, entry.getKey(), values(entry.getValue()), now);
            }
            return true;
        } catch (SQLException | RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "능력치 저장 실패 (" + batch.size() + "명, 다음 주기에 다시 시도)", error);
            return false;
        }
    }

    private static Map<String, Double> values(Map<String, VitalLevel> levels) {
        var values = new HashMap<String, Double>();
        levels.forEach((vital, level) -> values.put(vital, level.value()));
        return values;
    }

    // ---------------------------------------------------------------- 표시

    /**
     * {@code %shktown_<key>%} 값 (UI/UX 2026-12-16 합의, 능력치 공통 규칙: 체력의 기존 이름과 같은 꼴). 능력치 ID마다
     * &lt;id&gt; = "80/100", &lt;id&gt;_current = "80", &lt;id&gt;_max = "100", &lt;id&gt;_state = normal·low·empty,
     * &lt;id&gt;_empty = "true"/"false", &lt;id&gt;_warning·_warning2 = 0일 때 경고 두 줄(messages.yml vitals.warning·warning2, 아니면 빈 값). 체력은 health·health_current·health_max를 {@link VirtualHealth}가 그대로 주고,
     * health_state·health_empty만 여기서 더한다(체력 낮음 기준은 미결이라 normal·empty만).
     * 버프는 buff_count, buff_more(6칸을 넘는 수, 없으면 빈 값), buff_more_active, buff_&lt;n&gt;_id·icon·label·time·short·seconds·uses·active
     * (n은 1부터, 처음 받은 순서). _active는 "true"/"false"다: BetterHud 조건이 빈 문자열 {@code ''}을 비교하지 못하므로(빈 이름
     * 플레이스홀더로 읽음) 칸이 찼는지는 이 값으로 본다 (UI/UX 2026-12-18).
     * 이 서비스의 키가 아니면 null (다른 플레이스홀더가 처리한다). 읽기 전이면 최대치로 보인다.
     */
    public String placeholder(UUID player, String key) {
        if (key.equals("buff_count")) {
            return String.valueOf(buffs(player).size());
        }
        if (key.equals("buff_more")) {
            int more = buffs(player).size() - SHOWN_BUFFS;
            return more > 0 ? String.valueOf(more) : "";
        }
        if (key.equals("buff_more_active")) {
            return String.valueOf(buffs(player).size() > SHOWN_BUFFS);
        }
        if (key.startsWith("buff_")) {
            return buffPlaceholder(player, key);
        }
        if (health != null && (key.equals("health_state") || key.equals("health_empty"))) {
            boolean empty = health.current(player) <= 0;
            return key.equals("health_empty") ? String.valueOf(empty) : (empty ? "empty" : "normal");
        }
        for (var rule : rules.values()) {
            if (key.equals(rule.id())) {
                return vitalValue(player, rule, "");
            }
            if (key.startsWith(rule.id() + "_")) {
                return vitalValue(player, rule, key.substring(rule.id().length() + 1));
            }
        }
        return null;
    }

    private String vitalValue(UUID player, VitalRules rule, String field) {
        var level = level(player, rule.id()).orElse(VitalLevel.full(rule.max()));
        return switch (field) {
            case "" -> level.shown() + "/" + level.max();
            case "current" -> String.valueOf(level.shown());
            case "max" -> String.valueOf(level.max());
            case "state" -> level.state(rule.low()).name().toLowerCase(Locale.ROOT);
            case "empty" -> String.valueOf(level.empty());
            case "warning", "warning2" -> level.empty() ? PlainTextComponentSerializer.plainText().serialize(
                    messages.get("vitals." + field, "vital", rule.name())) : "";
            default -> "";
        };
    }

    private String buffPlaceholder(UUID player, String key) {
        // buff_<n>_<field>
        var parts = key.split("_", 3);
        if (parts.length != 3) {
            return "";
        }
        int index;
        try {
            index = Integer.parseInt(parts[1]) - 1;
        } catch (NumberFormatException error) {
            return "";
        }
        var active = buffs(player);
        if (parts[2].equals("active")) {
            return String.valueOf(index >= 0 && index < active.size());
        }
        if (index < 0 || index >= active.size()) {
            return "";
        }
        var buff = active.get(index);
        var kind = config.buffs().get(buff.id());
        long seconds = buff.secondsLeft(System.currentTimeMillis());
        return switch (parts[2]) {
            case "id" -> buff.id();
            case "icon" -> kind == null ? "" : kind.icon();
            case "label" -> buffLabel(buff.id());
            case "time" -> BuffTimers.clock(seconds);
            case "short" -> BuffTimers.brief(seconds);
            case "seconds" -> String.valueOf(seconds);
            case "uses" -> buff.uses() == null ? "" : String.valueOf(buff.uses());
            default -> "";
        };
    }
}
