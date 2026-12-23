package kr.shkworld.shktown.listener.living;

import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.living.resource.ResourceNodeRules;
import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.living.DexContent;
import kr.shkworld.shktown.persistence.living.LivingDeliveryStorage;
import kr.shkworld.shktown.service.living.ResourceNodeRespawns;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntConsumer;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 자원 노드(벌목·채광) 작업: 도구를 들고 노드를 바라본 채 <b>우클릭을 누르고 있는 동안</b> 반복 작업하고, 버튼에서
 * 손을 떼면 멈춘다. 노드가 고갈되면 재생성 대기로 넘어갔다가, 버튼을 계속 누르고 있으면 같은 자리에 노드가 다시 생길 때
 * 입력 없이 이어서 작업한다. 멀어지거나 도구를 바꾸면 취소한다 (시점 변경은 취소 사유가 아니다). 초기화는 LivingBootstrap.
 *
 * <p>입력 유지 감지: 우클릭을 누르고 있으면 클라이언트가 약 4틱마다 상호작용 패킷을 반복해서 보낸다 (엔티티 우클릭,
 * 공중·블록 도구 사용 모두). 서버는 이 신호가 {@code node.release-grace-ticks} 동안 끊기면 버튼을 뗀 것으로 본다.
 * 첫 입력은 짧은 단발 클릭과 구별되지 않으므로 작업을 바로 시작하지 않고 "대기(armed)"만 기록한다. 같은 노드에 대한
 * 입력이 유예 시간 안에 한 번 더 오면(=누르고 있다) 그때 작업과 연출을 시작한다. 그래서 단발 클릭은 연출이 전혀 없다.
 * 반복 입력은 종료 신호가 아니라 "계속 누르는 중" 신호다. 좌클릭은 유지해도 클라이언트가 공격 패킷을 한 번만 보내고
 * 해제 신호도 없어서 쓸 수 없다. 노드가 사라진 대기 중에도 도구 우클릭(공중·블록)이 같은 신호가 되므로 자동 재개된다.
 */
public final class ResourceNodeListener implements Listener {
    private final JavaPlugin plugin;
    private final LifeLicenseRepository licenses;
    private final LivingDeliveryStorage storage;
    private final PlayerTasks tasks;
    private final ResourceNodeRespawns respawns;
    private final NamespacedKey remaining;
    private final Map<String, ResourceNodeRules> rulesByTool = new HashMap<>();
    /** 도구와 무관하게 노드를 찾기 위한 직업별 규칙 (힌트는 맨손이어도 보인다). */
    private final Map<String, ResourceNodeRules> rulesByTag = new HashMap<>();
    private final Map<String, Visuals> visualsByTag = new HashMap<>();
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Set<UUID> rewardingNodes = new HashSet<>();
    /** 같은 틱에 우클릭 이벤트가 겹쳐 와도(엔티티 상호작용 + 공중 사용) 한 번만 처리한다. */
    private final Map<UUID, Integer> lastUse = new HashMap<>();
    /** 첫 우클릭만 받은 상태(아직 작업 아님). 유예 시간 안에 같은 노드 입력이 또 오면 작업을 시작한다. */
    private final Map<UUID, Armed> armed = new HashMap<>();
    private final Set<String> missingExtras = new HashSet<>();
    private final ServiceGate gate;
    private final Messages messages;
    private int tick;
    private kr.shkworld.shktown.core.common.Preferences preferences = kr.shkworld.shktown.core.common.Preferences.DEFAULTS;
    /** 버프 값을 읽는 창구 (COOK-REQ-040~041). 능력치 기능이 꺼졌으면 NONE. 판정하는 순간 읽는다. */
    private kr.shkworld.shktown.core.vitals.BuffLookup buffs = kr.shkworld.shktown.core.vitals.BuffLookup.NONE;
    private kr.shkworld.shktown.service.living.DexRecorder dex = kr.shkworld.shktown.service.living.DexRecorder.NONE;

    public ResourceNodeListener(JavaPlugin plugin, LifeLicenseRepository licenses, LivingDeliveryStorage storage,
                                PlayerTasks tasks, ResourceNodeRespawns respawns, ServiceGate gate, Messages messages) {
        this.plugin = plugin;
        this.licenses = licenses;
        this.storage = storage;
        this.tasks = tasks;
        this.respawns = respawns;
        this.gate = gate;
        this.messages = messages;
        this.remaining = new NamespacedKey(plugin, "gathering_remaining");
        this.hints = new HintDisplay(plugin);
    }

    /** 버프 연동. 지정하지 않으면 버프 없음. */
    public void buffs(kr.shkworld.shktown.core.vitals.BuffLookup buffs) {
        this.buffs = buffs == null ? kr.shkworld.shktown.core.vitals.BuffLookup.NONE : buffs;
    }

    /** 개인 설정(효과음·힌트)을 읽을 곳. 지정하지 않으면 모두 기본값(켜짐). */
    public void preferences(kr.shkworld.shktown.core.common.Preferences preferences) {
        this.preferences = preferences;
    }

    /** 생활 도감 기록 창구 (core/life-dex.md). 지정하지 않으면 기록하지 않는다. */
    public void dex(kr.shkworld.shktown.service.living.DexRecorder dex) {
        this.dex = dex == null ? kr.shkworld.shktown.service.living.DexRecorder.NONE : dex;
    }

    private boolean wants(Player player, kr.shkworld.shktown.core.common.Preference preference) {
        return preferences.enabled(player.getUniqueId(), preference);
    }

    /** 지금 쓰는 직업별 노드 규칙. */
    public Collection<ResourceNodeRules> rules() {
        return List.copyOf(rulesByTag.values());
    }

    public boolean hasTool(String tool) {
        return rulesByTool.containsKey(tool);
    }

    public void addTools(ResourceNodeRules rules, Visuals visuals) {
        for (String tool : rules.tools().keySet()) {
            rulesByTool.put(tool, rules);
        }
        rulesByTag.put(rules.tag(), rules);
        visualsByTag.put(rules.tag(), visuals);
    }

    /** 다시 읽은 규칙이 다른 직업의 도구와 겹치지 않는지 확인한다. */
    public void checkTools(ResourceNodeRules rules) {
        for (String tool : rules.tools().keySet()) {
            var owner = rulesByTool.get(tool);
            if (owner != null && owner.license() != rules.license()) {
                throw new IllegalArgumentException("여러 직업에 등록된 도구: " + tool);
            }
        }
    }

    /** 다시 읽은 규칙으로 바꾼다. 진행 중인 한 번의 작업은 시작할 때의 규칙으로 끝나고, 다음에 새로 시작하는 작업부터 새 규칙을 쓴다. */
    public void replaceTools(ResourceNodeRules rules, Visuals visuals) {
        rulesByTool.values().removeIf(old -> old.license() == rules.license());
        rulesByTag.values().removeIf(old -> {
            if (old.license() != rules.license()) {
                return false;
            }
            visualsByTag.remove(old.tag());
            return true;
        });
        armed.clear();
        addTools(rules, visuals);
    }

    /** 노드를 바라볼 때 보이는 힌트 이미지 (리소스팩 node_tip_*)와 그 아래 남은 횟수. 모델 설정이 없으면 액션바 문구로 대신한다. */
    private final HintDisplay hints;

    /** 진행 중인 작업 표시를 지운다. 재생성 대기 저장은 LivingBootstrap이 이어서 한다. */
    public void close() {
        sessions.values().forEach(Session::removeDisplay);
        sessions.clear();
        hints.clearAll();
    }

    private enum State { WORKING, BUSY, WAITING }

    /** 한 플레이어의 자동 작업. 노드는 엔티티가 아니라 자리(site)로 가리켜서, 재생성으로 엔티티가 바뀌어도 이어진다. */
    private static final class Session {
        final ResourceNodeRules rules;
        final String tool;
        final Location site;
        State state = State.BUSY;
        int grade;
        int start;
        int duration;
        /** 마지막으로 우클릭 입력(또는 시작)을 받은 틱. 이 값이 오래되면 버튼을 뗀 것이다. */
        int lastInput;
        ItemDisplay display;
        Entity node;

        Session(ResourceNodeRules rules, String tool, Location site) {
            this.rules = rules;
            this.tool = tool;
            this.site = site;
        }

        void removeDisplay() {
            if (display != null) {
                display.remove();
                display = null;
            }
        }
    }

    private record Looked(ResourceNodeRules rules, Entity node, Location site) {}

    private record Armed(int tick, ResourceNodeRules rules, Location site) {
        boolean matches(int now, Looked looked) {
            return now - tick <= rules.releaseGraceTicks() && rules == looked.rules()
                    && site.getWorld().equals(looked.site().getWorld()) && site.distanceSquared(looked.site()) < 0.16;
        }
    }

    public void tickPlayers() {
        tick++;
        for (var player : plugin.getServer().getOnlinePlayers()) {
            var id = player.getUniqueId();
            var session = sessions.get(id);
            if (session != null) {
                tickSession(player, session);
            } else if (tick % 5 == 0 && !tasks.busy(id)) {
                showHint(player);
            }
        }
    }

    private void showHint(Player player) {
        if (!wants(player, kr.shkworld.shktown.core.common.Preference.HINTS)) {
            hints.clear(player); // 힌트를 끈 플레이어에게는 이미 떠 있는 이미지도 걷는다
            return;
        }
        // 힌트는 도구와 무관하게 안내한다. 도구·라이센스는 작업을 시작하는 우클릭에서 검사한다.
        var looked = look(player, rulesByTool.get(activeTool(player)));
        if (looked == null) {
            hints.clear(player);
        } else if (looked.rules().hintModel() != null) {
            var at = imageAt(looked.site());
            hints.show(player, at, looked.rules().hintModel());
            hints.clearCaption(player.getUniqueId()); // 남은 횟수는 표시하지 않는다 (기획자 요청 2026-12-09)
        } else {
            player.sendActionBar(messages.get(key("hint", looked.rules())));
        }
    }

    private static Location imageAt(Location site) {
        return site.clone().add(0, 1, 0);
    }

    /** 바라보는 노드. 들고 있는 도구의 직업을 먼저 보고, 없으면 다른 직업의 노드도 본다 (안내용). */
    private Looked look(Player player, ResourceNodeRules preferred) {
        if (preferred != null) {
            var node = target(player, preferred);
            if (node != null) {
                return new Looked(preferred, node, node.getLocation());
            }
        }
        for (var rules : rulesByTag.values()) {
            if (rules != preferred) {
                var node = target(player, rules);
                if (node != null) {
                    return new Looked(rules, node, node.getLocation());
                }
            }
        }
        return null;
    }

    /** 능력치가 세는 작업 종류 (벌목·채광을 따로 센다, VITAL-REQ-009). */
    private static kr.shkworld.shktown.core.vitals.Work work(ResourceNodeRules rules) {
        return rules.license() == kr.shkworld.shktown.core.license.LicenseType.MINING
                ? kr.shkworld.shktown.core.vitals.Work.MINING : kr.shkworld.shktown.core.vitals.Work.WOODCUTTING;
    }

    private static String key(String base, ResourceNodeRules rules) {
        return String.join(".", "living", "resource", base) + (rules.license() == kr.shkworld.shktown.core.license.LicenseType.MINING
                ? "-mining" : "-woodcutting");
    }

    private void effect(Player player, Location site, ResourceNodeRules rules, String name) {
        var visuals = visualsByTag.get(rules.tag());
        if (visuals != null) {
            visuals.play(player, site, name);
        }
    }

    // ---- 입력: 우클릭 유지 ----

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (event.getHand() == EquipmentSlot.HAND
                && (event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK)) {
            use(event.getPlayer(), event);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUseEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() == EquipmentSlot.HAND) {
            use(event.getPlayer(), event);
        }
    }

    /**
     * 우클릭 입력 한 번. 작업 중이면 "계속 누르는 중" 신호로 기록한다. 노드를 바라보고 있으면 다른 상호작용(블록·엔티티·
     * 아이템 사용)은 막고, 작업이 없으면 시작한다. 같은 노드의 반복 입력은 작업을 끝내지 않는다.
     */
    private void use(Player player, Cancellable event) {
        var session = sessions.get(player.getUniqueId());
        // 작업 중인 노드를 실제로 바라보는 입력만 "계속 누르는 중"으로 인정한다 (CORE-06: 땅·허공을 보며 누르면 손을 뗀 것과 같다).
        if (session != null && looking(player, session)) {
            session.lastInput = tick;
        }
        var looked = lookForClick(player);
        if (looked == null) {
            return;
        }
        event.setCancelled(true);
        if (Integer.valueOf(tick).equals(lastUse.put(player.getUniqueId(), tick))) {
            return;
        }
        click(player, looked);
    }

    /** 재생성 대기 중에는 노드 엔티티가 없으므로, 대기 중인 자리를 바라보는지도 같은 판정 상자로 확인한다. */
    private Looked lookForClick(Player player) {
        var session = sessions.get(player.getUniqueId());
        if (session != null && session.state == State.WAITING && player.getWorld().equals(session.site.getWorld())
                && hit(player.getEyeLocation(), session.rules, session.site, limit(player.getEyeLocation(), session.rules)) != null) {
            return new Looked(session.rules, null, session.site);
        }
        return look(player, rulesByTool.get(activeTool(player)));
    }

    private void click(Player player, Looked looked) {
        var id = player.getUniqueId();
        var session = sessions.get(id);
        if (session != null) {
            boolean same = session.rules == looked.rules() && session.site.getWorld().equals(looked.site().getWorld())
                    && session.site.distanceSquared(looked.site()) < 0.16;
            if (same) {
                return; // 같은 노드의 반복 입력: 계속 누르는 중이다 (이미 lastInput을 갱신했다)
            }
            cancel(player, false); // 다른 노드로 시선을 옮기며 누르면 그 노드로 새로 시작한다
        }
        if (tasks.busy(id)) {
            return;
        }
        if (!gate.accepting()) {
            player.sendActionBar(Component.text(gate.refusal()));
            return;
        }
        String tool = activeTool(player);
        var rules = rulesByTool.get(tool);
        if (rules != looked.rules() || looked.node() == null) {
            player.sendActionBar(messages.get(key("tool-required", looked.rules())));
            return;
        }
        // 첫 입력은 단발 클릭일 수 있다: 대기만 기록하고, 연속 입력이 확인되면 그때 시작한다 (연출 없음)
        var first = armed.get(id);
        if (first == null || !first.matches(tick, looked)) {
            armed.put(id, new Armed(tick, looked.rules(), looked.site()));
            return;
        }
        armed.remove(id);
        if (!LivingWorkEvent.start(player, work(rules))) {
            return; // 능력치가 0이면 시작하지 않는다 (POL-089, 안내는 능력치 쪽이 띄운다)
        }
        start(player, looked.node(), rules, tool);
    }

    // ---- 시작·재개 ----

    private void withGrade(Player player, ResourceNodeRules rules, IntConsumer granted, Runnable denied) {
        UUID playerId = player.getUniqueId();
        LivingDeliveryStorage.Legacy legacy;
        try {
            legacy = storage.legacyFor(rules.license(), playerId);
        } catch (IllegalStateException error) {
            deny(player, error.getMessage());
            denied.run();
            return;
        }
        tasks.run(player, connection -> storage.progress(connection, playerId, rules.license(), legacy), result -> {
            if (result.isEmpty()) {
                deny(player, messages.get("living.resource.license-required"));
                denied.run();
            } else {
                granted.accept(result.get().grade());
            }
        }, () -> {
            deny(player, messages.get("living.resource.license-check-failed"));
            denied.run();
        });
    }

    private void start(Player player, Entity node, ResourceNodeRules rules, String tool) {
        UUID playerId = player.getUniqueId();
        var site = node.getLocation();
        withGrade(player, rules, grade -> {
            if (!player.isOnline() || !tool.equals(activeTool(player)) || sessions.containsKey(playerId)
                    || !node.isValid() || !within(player, rules, site)) {
                return; // 같은 클릭 묶음으로 시작 요청이 겹쳤거나 그사이 조건이 바뀌었다: 먼저 시작한 작업만 유지한다
            }
            // S13: 인벤토리에 빈 칸이 하나도 없으면 시작하지 않는다 (완료 시 정확한 보상 기준 검증은 유지).
            if (!hasEmptySlot(player)) {
                deny(player, messages.get(key("no-space", rules)));
                return;
            }
            var session = new Session(rules, tool, site);
            session.lastInput = tick;
            sessions.put(playerId, session);
            hints.clear(player);
            effect(player, site, rules, "start");
            begin(player, session, node, grade);
        }, () -> { });
    }

    private static boolean hasEmptySlot(Player player) {
        for (var stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private boolean mining(Session session) {
        return session.rules.license() == kr.shkworld.shktown.core.license.LicenseType.MINING;
    }

    private WorkBuffs work(Player player, Session session) {
        return WorkBuffs.of(buffs, player.getUniqueId(), session.rules.license());
    }

    /** 이번 주기의 작업 시간(틱). 시작하는 순간의 작업 시간 단축 버프를 반영한다 (core/buffs.md). */
    private int workTicks(Player player, Session session) {
        int ticks = session.rules.duration(session.grade, session.rules.tools().get(session.tool));
        return TimeSettings.ticks(session.rules.license().getId(), work(player, session).ticks(ticks));
    }

    /** 새 작업 주기를 시작한다 (최초 시작과 재생성 뒤 재개 공통). */
    private void begin(Player player, Session session, Entity node, int grade) {
        session.node = node;
        session.grade = grade;
        session.duration = workTicks(player, session);
        session.start = tick;
        session.state = State.WORKING;
        if (session.display == null && session.rules.progressPrefix() != null) {
            session.display = spawnDisplay(player, session.site);
        }
    }

    // ---- 진행 ----

    private boolean within(Player player, ResourceNodeRules rules, Location site) {
        return player.getWorld().equals(site.getWorld())
                && player.getLocation().distanceSquared(site) <= rules.cancelDistance() * rules.cancelDistance();
    }

    private void tickSession(Player player, Session session) {
        if (!within(player, session.rules, session.site)) {
            cancel(player, true);
            return;
        }
        if (!tool(player, session)) {
            cancel(player, false); // 다른 아이템으로 바꾼 것은 일상 조작이라 알리지 않는다
            return;
        }
        if (tick - session.lastInput > session.rules.releaseGraceTicks()) {
            // 버튼에서 손을 뗐다: 연출·진행을 바로 멈춘다. 입력이 잠깐 끊긴 것일 수 있어, 곧바로 다시 오면 즉시 재시작한다.
            armed.put(player.getUniqueId(), new Armed(tick, session.rules, session.site));
            cancel(player, false);
            return;
        }
        switch (session.state) {
            case WORKING -> working(player, session);
            case WAITING -> waiting(player, session);
            case BUSY -> { }
        }
    }

    /** 작업 중인 자리의 판정 상자를 지금 바라보는지 (재생성 대기 중에도 같은 자리를 본다). */
    private static boolean looking(Player player, Session session) {
        var eye = player.getEyeLocation();
        return eye.getWorld().equals(session.site.getWorld())
                && hit(eye, session.rules, session.site, limit(eye, session.rules)) != null;
    }

    private boolean tool(Player player, Session session) {
        return session.tool.equals(activeTool(player));
    }

    /** 이 자리의 살아 있는 노드. 재생성으로 엔티티가 바뀌었어도 같은 자리의 새 노드를 찾는다. */
    private Entity findNode(Session session) {
        if (session.node != null && session.node.isValid()) {
            return session.node;
        }
        for (var entity : session.site.getWorld().getNearbyEntities(session.site, 0.4, 0.4, 0.4,
                candidate -> candidate.getScoreboardTags().contains(session.rules.tag()))) {
            if (entity.isValid()) {
                session.node = entity;
                return entity;
            }
        }
        session.node = null;
        return null;
    }

    private void working(Player player, Session session) {
        var node = findNode(session);
        if (node == null) {
            if (respawns.dueAt(session.site, session.rules.tag()) == null) {
                cancel(player, false);
            } else {
                toWaiting(session);
            }
            return;
        }
        progress(player, node, session.rules, session);
    }

    private void progress(Player player, Entity node, ResourceNodeRules rules, Session session) {
        int elapsed = tick - session.start;
        if (elapsed >= session.duration) {
            if (!rewardingNodes.contains(node.getUniqueId())) {
                complete(player, node, rules, session);
            }
            return;
        }
        if ((elapsed - 1) % rules.hitInterval() == 0) {
            // 휘두름·소리·파티클을 같은 틱에 맞춘다.
            player.swingMainHand();
            if (wants(player, kr.shkworld.shktown.core.common.Preference.SFX)) {
                player.playSound(node.getLocation(), rules.hitSound(), 0.6f, 1.0f);
            }
            effect(player, session.site, rules, "hit");
        }
        if (session.display == null) {
            if (elapsed % 5 == 0) {
                player.sendActionBar(messages.get(key("progress", rules), "percent", elapsed * 100 / session.duration));
            }
        } else {
            int stage = 17 * elapsed / session.duration;
            if (elapsed == 1 || stage != 17 * (elapsed - 1) / session.duration) {
                var icon = new ItemStack(Material.INK_SAC);
                icon.editMeta(meta -> meta.setItemModel(Objects.requireNonNull(
                        NamespacedKey.fromString(rules.progressPrefix() + stage))));
                session.display.setItemStack(icon);
            }
        }
    }

    private void toWaiting(Session session) {
        session.removeDisplay();
        session.node = null;
        session.state = State.WAITING;
    }

    private void waiting(Player player, Session session) {
        var node = findNode(session);
        if (node != null) {
            resume(player, session, node);
            return;
        }
        Long due = respawns.dueAt(session.site, session.rules.tag());
        if (due == null) {
            cancel(player, false);
        } else if (tick % 5 == 0) {
            long seconds = (due - System.currentTimeMillis() + 999) / 1000;
            hints.caption(player, imageAt(session.site),
                    messages.get(key("waiting", session.rules), "time", ClockText.format(seconds)));
        }
    }

    /** 재생성된 노드로 작업을 이어간다. 도구·라이센스·서비스 상태를 다시 검사한다 (중복 재개 방지로 BUSY 동안 대기). */
    private void resume(Player player, Session session, Entity node) {
        if (!gate.accepting()) {
            player.sendActionBar(Component.text(gate.refusal()));
            cancel(player, false);
            return;
        }
        if (tasks.busy(player.getUniqueId())) {
            return;
        }
        session.state = State.BUSY;
        withGrade(player, session.rules, grade -> {
            if (sessions.get(player.getUniqueId()) != session || !player.isOnline() || !tool(player, session)
                    || !node.isValid() || !within(player, session.rules, session.site)) {
                if (sessions.get(player.getUniqueId()) == session) {
                    cancel(player, false);
                }
                return;
            }
            effect(player, session.site, session.rules, "start");
            begin(player, session, node, grade);
        }, () -> {
            if (sessions.get(player.getUniqueId()) == session) {
                cancel(player, false);
            }
        });
    }

    private void complete(Player player, Entity node, ResourceNodeRules rules, Session session) {
        var playerId = player.getUniqueId();
        var random = ThreadLocalRandom.current();
        // 도구 추가 획득 확률에 버프를 더해 +1을 한 번 판정한 뒤, 얻은 종류마다 2배를 따로 판정한다 (core/buffs.md)
        var work = work(player, session);
        int quantity = work.doubled(rules.quantity(random.nextInt(BuffMath.SCALE), rules.tools().get(session.tool),
                work.value(WorkBuffs.Part.EXTRA)), random);
        var rewards = new ArrayList<ItemStack>();
        try {
            rewards.add(CustomItems.create(rules.drop(session.grade, random.nextInt(100)), quantity));
        } catch (IllegalStateException error) {
            cancel(player, false);
            deny(player, error.getMessage());
            return;
        }
        for (var extra : rules.extras().entrySet()) {
            if (ResourceNodeRules.extraDrops(extra.getValue(), random.nextInt(ResourceNodeRules.EXTRA_SCALE))) {
                try {
                    rewards.add(CustomItems.create(extra.getKey(), work.doubled(1, random)));
                } catch (IllegalStateException error) {
                    // 추가 아이템이 등록되지 않았으면 그 아이템만 건너뛴다 (주 보상과 경험치는 그대로).
                    if (missingExtras.add(extra.getKey())) {
                        plugin.getLogger().warning("등록되지 않은 추가 아이템을 건너뜁니다 (이후 같은 경고 생략): "
                                + extra.getKey());
                    }
                }
            }
        }
        // S13 확정 정책: 보상을 받을 공간이 없으면 작업을 중단한다. 경험치·노드 횟수는 소모하지 않는다.
        if (!CustomItems.canReceive(player, rewards.toArray(ItemStack[]::new))) {
            cancel(player, false);
            deny(player, messages.get(key("no-space", rules)));
            return;
        }
        session.state = State.BUSY;
        var location = node.getLocation();
        rewardingNodes.add(node.getUniqueId());
        int xp = work.experience(rules.experience());
        // 실제 적립량: 현재 등급의 승급 기준을 넘지 않는다(이미 기준이면 0, 보상은 그대로). 라이센스 기록이 없으면 -1
        tasks.run(player, connection -> licenses.grantExperience(connection, playerId, rules.license(), xp), granted -> {
            rewardingNodes.remove(node.getUniqueId());
            if (granted < 0) {
                if (sessions.get(playerId) == session) {
                    cancel(player, false);
                }
                deny(player, messages.get(key("xp-save-failed", rules)));
                return;
            }
            if (granted > 0) {
                plugin.getServer().getPluginManager().callEvent(new LifeExperienceGainedEvent(playerId, rules.license(), granted));
            }
            int left = 0;
            if (node.isValid()) {
                left = capacity(node, rules) - 1;
                node.getPersistentDataContainer().set(remaining, PersistentDataType.INTEGER, left);
                if (left == 0) {
                    respawns.deplete(node, rules);
                }
            }
            var recipient = plugin.getServer().getPlayer(playerId);
            if (recipient == null) {
                rewards.forEach(item -> location.getWorld().dropItemNaturally(location, item));
            } else {
                rewards.forEach(item -> CustomItems.give(recipient, item));
                // 도감: 채집 1회가 곧 성공이다 (실패 개념이 없다). 지급한 아이템만 센다
                dex.record(playerId, mining(session) ? DexContent.MINING : DexContent.WOODCUTTING, true,
                        kr.shkworld.shktown.service.living.DexRecorder.amounts(rewards));
                if (wants(recipient, kr.shkworld.shktown.core.common.Preference.SFX)) {
                    recipient.playSound(location, rules.finishSound(), 0.65f, 1.0f);
                }
                effect(recipient, location, rules, "finish");
                LivingWorkEvent.done(recipient, work(rules));
            }
            if (sessions.get(playerId) != session) {
                return; // 보상 저장 중 작업이 취소되었다: 보상은 이미 지급했고 다음 주기는 시작하지 않는다
            }
            if (left <= 0) {
                toWaiting(session);
            } else if (recipient == null || !LivingWorkEvent.start(recipient, work(rules))) {
                cancel(player, false); // 이번 채집으로 능력치가 0이 되면 다음 주기를 시작하지 않는다
            } else {
                session.duration = workTicks(player, session);
                session.start = tick;
                session.state = State.WORKING;
            }
        }, () -> {
            rewardingNodes.remove(node.getUniqueId());
            if (sessions.get(playerId) == session) {
                cancel(player, false);
            }
            deny(player, messages.get(key("reward-save-failed", rules)));
        });
    }

    /** 노드의 남은 작업 횟수. 처음 보는 노드는 이때 범위에서 한 번 정해 노드 자신에게 저장한다 (표시와 차감이 같은 값을 쓴다). */
    private int capacity(Entity node, ResourceNodeRules rules) {
        var data = node.getPersistentDataContainer();
        Integer value = data.get(remaining, PersistentDataType.INTEGER);
        if (value == null) {
            value = ThreadLocalRandom.current().nextInt(rules.min(), rules.max() + 1);
            data.set(remaining, PersistentDataType.INTEGER, value);
        }
        return value;
    }

    // ---- 판정 ----

    /** 판정 상자 방향으로 레이가 갈 수 있는 거리 (블록에 가리면 그 앞까지). */
    private static double limit(Location eye, ResourceNodeRules rules) {
        var block = eye.getWorld().rayTraceBlocks(eye, eye.getDirection(), rules.reach(), FluidCollisionMode.NEVER, true);
        return block == null ? rules.reach() : block.getHitPosition().distance(eye.toVector());
    }

    /** 노드 자리·방향에 맞춘 판정 상자와 시선의 교차 거리. 맞지 않으면 null. 힌트와 우클릭이 같은 판정을 쓴다. */
    private static Double hit(Location eye, ResourceNodeRules rules, Location at, double limit) {
        if (limit <= 0) {
            return null;
        }
        var box = new BoundingBox(-rules.halfLength(), -0.05, -rules.halfWidth(),
                rules.halfLength(), rules.height(), rules.halfWidth());
        double yaw = Math.toRadians(at.getYaw());
        var offset = rotate(eye.toVector().subtract(at.toVector()), yaw);
        var result = box.rayTrace(offset, rotate(eye.getDirection(), yaw), limit);
        return result == null ? null : result.getHitPosition().distance(offset);
    }

    private Entity target(Player player, ResourceNodeRules rules) {
        var eye = player.getEyeLocation();
        double distance = limit(eye, rules);
        Entity best = null;
        double scan = rules.reach() + Math.max(rules.halfLength(), rules.halfWidth());
        for (var node : eye.getWorld().getNearbyEntities(eye, scan, scan, scan,
                entity -> entity.getScoreboardTags().contains(rules.tag()))) {
            var found = hit(eye, rules, node.getLocation(), distance);
            if (found != null) {
                distance = found;
                best = node;
            }
        }
        return best;
    }

    private static Vector rotate(Vector vector, double yaw) {
        double sin = Math.sin(yaw);
        double cos = Math.cos(yaw);
        return new Vector(vector.getX() * cos + vector.getZ() * sin, vector.getY(),
                -vector.getX() * sin + vector.getZ() * cos);
    }

    private ItemDisplay spawnDisplay(Player player, Location base) {
        var display = base.getWorld().spawn(base.clone().add(0, 1, 0), ItemDisplay.class, entity -> {
            entity.setBillboard(Display.Billboard.CENTER);
            entity.setPersistent(false);
            entity.setVisibleByDefault(false);
        });
        player.showEntity(plugin, display);
        return display;
    }

    private static String activeTool(Player player) {
        if (player.isDead() || player.getGameMode() == GameMode.SPECTATOR) {
            return "";
        }
        return CustomItems.id(player.getInventory().getItemInMainHand());
    }

    private void deny(Player player, String message) {
        deny(player, Component.text(message));
    }

    private void deny(Player player, Component message) {
        if (player.isOnline()) {
            player.sendActionBar(message);
        }
    }

    /** announce는 거리 이탈 때만 true다. 시선·손 뗌·도구 교체·노드 소멸 같은 일상 중단은 조용히 멈춘다 (CORE-06, UI-08/09). */
    private void cancel(Player player, boolean announce) {
        var session = sessions.remove(player.getUniqueId());
        if (session != null) {
            session.removeDisplay();
            hints.clear(player);
            if (announce) {
                player.sendActionBar(messages.get(key("cancelled", session.rules)));
            }
        }
    }

    /** 노드는 피해를 받지 않는다. 좌클릭이 공격으로 처리되지 않게 막는다 (좌클릭은 작업 입력이 아니다). */
    @EventHandler(ignoreCancelled = true)
    public void onNodeDamage(EntityDamageByEntityEvent event) {
        var tags = event.getEntity().getScoreboardTags();
        if (!tags.isEmpty() && rulesByTool.values().stream().anyMatch(rules -> tags.contains(rules.tag()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) { cancel(event.getPlayer(), false); }

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) { cancel(event.getPlayer(), false); }

    /** 예전 우클릭 사용형 도구(소모성 컴포넌트가 남은 아이템)가 소모되지 않게 막는다. */
    @EventHandler
    public void onConsume(org.bukkit.event.player.PlayerItemConsumeEvent event) {
        if (rulesByTool.containsKey(CustomItems.id(event.getItem()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancel(event.getPlayer(), false);
        hints.clear(event.getPlayer());
        lastUse.remove(event.getPlayer().getUniqueId());
        armed.remove(event.getPlayer().getUniqueId());
    }
}
