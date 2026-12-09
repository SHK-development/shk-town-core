package kr.shkworld.shktown.listener.living;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.living.resource.ResourceNodeRules;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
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
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 자원 노드(벌목·채광) 수확: 도구를 들고 노드를 바라본 채 <b>좌클릭</b>하면 시작하고, 시선을 유지하는 동안 진행하며,
 * 완료되면 보상·경험치를 준다. 노드를 바라보면 시작 안내를 보여 준다. 초기화는 LivingBootstrap.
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
    private final Map<UUID, Harvest> harvests = new HashMap<>();
    private final Set<UUID> rewardingNodes = new HashSet<>();
    /** 이번 틱에 좌클릭(팔 휘두름)한 플레이어. 엔티티를 공격한 클릭은 작업 시작으로 보지 않는다. */
    private final Set<UUID> clicked = new HashSet<>();
    private final Map<UUID, Integer> attacked = new HashMap<>();
    private final Set<String> missingExtras = new HashSet<>();
    private final ServiceGate gate;
    private final Messages messages;
    private int tick;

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

    /** 노드를 바라볼 때 보이는 힌트 이미지 (리소스팩 node_tip_*). 모델 설정이 없으면 액션바 문구로 대신한다. */
    private final HintDisplay hints;

    /** 진행 중인 수확 표시를 지운다. 재생성 대기 저장은 LivingBootstrap이 이어서 한다. */
    public void close() {
        harvests.values().forEach(Harvest::removeDisplay);
        harvests.clear();
        hints.clearAll();
    }

    public void tickPlayers() {
        tick++;
        for (var player : plugin.getServer().getOnlinePlayers()) {
            var id = player.getUniqueId();
            boolean click = clicked.remove(id) && !Integer.valueOf(tick - 1).equals(attacked.get(id))
                    && !Integer.valueOf(tick).equals(attacked.get(id));
            var harvest = harvests.get(id);
            if (harvest == null && !click && tick % 5 != 0) {
                continue;
            }
            String tool = activeTool(player);
            var rules = rulesByTool.get(tool);
            if (rules == null && harvest != null) {
                cancel(player);
                continue;
            }
            if (tasks.busy(id)) {
                continue;
            }
            if (harvest == null) {
                // 힌트는 도구와 무관하게 안내한다. 도구·라이센스는 작업을 시작하는 클릭에서 검사한다.
                var looked = look(player, rules);
                if (looked == null) {
                    hints.clear(player);
                    continue;
                }
                if (!gate.accepting()) {
                    player.sendActionBar(Component.text(ServiceGate.REFUSAL));
                } else if (click && looked.rules() == rules) {
                    start(player, looked.node(), rules, tool);
                } else if (click) {
                    player.sendActionBar(messages.get(toolMessage(looked.rules())));
                } else if (looked.rules().hintModel() != null) {
                    hints.show(player, looked.node().getLocation().add(0, 1, 0), looked.rules().hintModel());
                } else {
                    player.sendActionBar(messages.get(hintMessage(looked.rules())));
                }
                continue;
            }
            Entity node = target(player, rules);
            if (node == null || !harvest.node().equals(node.getUniqueId()) || !harvest.tool().equals(tool)) {
                cancel(player);
            } else {
                progress(player, node, rules, harvest);
            }
        }
    }

    private record Looked(ResourceNodeRules rules, Entity node) {}

    /** 바라보는 노드. 들고 있는 도구의 직업을 먼저 보고, 없으면 다른 직업의 노드도 본다 (안내용). */
    private Looked look(Player player, ResourceNodeRules preferred) {
        if (preferred != null) {
            var node = target(player, preferred);
            if (node != null) {
                return new Looked(preferred, node);
            }
        }
        for (var rules : rulesByTag.values()) {
            if (rules != preferred) {
                var node = target(player, rules);
                if (node != null) {
                    return new Looked(rules, node);
                }
            }
        }
        return null;
    }

    private static String hintMessage(ResourceNodeRules rules) {
        return rules.license() == kr.shkworld.shktown.core.license.LicenseType.MINING
                ? "living.resource.hint-mining" : "living.resource.hint-woodcutting";
    }

    private static String toolMessage(ResourceNodeRules rules) {
        return rules.license() == kr.shkworld.shktown.core.license.LicenseType.MINING
                ? "living.resource.tool-required-mining" : "living.resource.tool-required-woodcutting";
    }

    private void effect(Player player, Entity node, ResourceNodeRules rules, String name) {
        var visuals = visualsByTag.get(rules.tag());
        if (visuals != null) {
            visuals.play(player, node.getLocation(), name);
        }
    }

    private void start(Player player, Entity node, ResourceNodeRules rules, String tool) {
        UUID playerId = player.getUniqueId();
        UUID nodeId = node.getUniqueId();
        LivingDeliveryStorage.Legacy legacy;
        try {
            legacy = storage.legacyFor(rules.license(), playerId);
        } catch (IllegalStateException error) {
            deny(player, error.getMessage());
            return;
        }
        tasks.run(player, connection -> storage.progress(connection, playerId, rules.license(), legacy), result -> {
            if (!player.isOnline() || !tool.equals(activeTool(player))) {
                return;
            }
            var current = target(player, rules);
            if (current == null || !nodeId.equals(current.getUniqueId())) {
                return;
            }
            if (result.isEmpty()) {
                deny(player, messages.get("living.resource.license-required"));
                return;
            }
            if (harvests.containsKey(playerId)) {
                return; // 같은 클릭 묶음으로 시작 요청이 겹쳤다: 먼저 시작한 작업만 유지한다 (표시 중복 방지)
            }
            int grade = result.get().grade();
            hints.clear(player);
            effect(player, node, rules, "start");
            ItemDisplay display = rules.progressPrefix() == null ? null : spawnDisplay(player, node.getLocation());
            harvests.put(playerId, new Harvest(nodeId, tool, grade, tick, rules.duration(grade, rules.tools().get(tool)), display));
        }, () -> deny(player, messages.get("living.resource.license-check-failed")));
    }

    private void progress(Player player, Entity node, ResourceNodeRules rules, Harvest harvest) {
        int elapsed = tick - harvest.start();
        if (elapsed >= harvest.duration()) {
            if (!rewardingNodes.contains(node.getUniqueId())) {
                complete(player, node, rules, harvest);
            }
            return;
        }
        if ((elapsed - 1) % rules.hitInterval() == 0) {
            player.playSound(node.getLocation(), rules.hitSound(), 0.6f, 1.0f);
            effect(player, node, rules, "hit");
        }
        if (harvest.display() == null) {
            if (elapsed % 5 == 0) {
                player.sendActionBar(messages.get("living.resource.progress", "percent", elapsed * 100 / harvest.duration()));
            }
        } else {
            int stage = 17 * elapsed / harvest.duration();
            if (elapsed == 1 || stage != 17 * (elapsed - 1) / harvest.duration()) {
                var icon = new ItemStack(Material.INK_SAC);
                icon.editMeta(meta -> meta.setItemModel(Objects.requireNonNull(
                        NamespacedKey.fromString(rules.progressPrefix() + stage))));
                harvest.display().setItemStack(icon);
            }
        }
    }

    private void complete(Player player, Entity node, ResourceNodeRules rules, Harvest harvest) {
        var playerId = player.getUniqueId();
        var random = ThreadLocalRandom.current();
        int quantity = rules.quantity(random.nextInt(100), rules.tools().get(harvest.tool()));
        var rewards = new ArrayList<ItemStack>();
        try {
            rewards.add(CustomItems.create(rules.drop(harvest.grade(), random.nextInt(100)), quantity));
        } catch (IllegalStateException error) {
            harvests.remove(playerId);
            harvest.removeDisplay();
            deny(player, error.getMessage());
            return;
        }
        for (var extra : rules.extras().entrySet()) {
            if (ResourceNodeRules.extraDrops(extra.getValue(), random.nextInt(ResourceNodeRules.EXTRA_SCALE))) {
                try {
                    rewards.add(CustomItems.create(extra.getKey(), 1));
                } catch (IllegalStateException error) {
                    // 추가 아이템이 등록되지 않았으면 그 아이템만 건너뛴다 (주 보상과 경험치는 그대로).
                    if (missingExtras.add(extra.getKey())) {
                        plugin.getLogger().warning("등록되지 않은 추가 아이템을 건너뜁니다 (이후 같은 경고 생략): "
                                + extra.getKey());
                    }
                }
            }
        }
        harvests.remove(playerId);
        harvest.removeDisplay();
        var location = node.getLocation();
        rewardingNodes.add(node.getUniqueId());
        int xp = rules.experience();
        tasks.run(player, connection -> licenses.addExperience(connection, playerId, rules.license(), xp), saved -> {
            rewardingNodes.remove(node.getUniqueId());
            if (!saved) {
                deny(player, messages.get("living.resource.xp-save-failed"));
                return;
            }
            int left = 0;
            if (node.isValid()) {
                var data = node.getPersistentDataContainer();
                Integer previous = data.get(remaining, PersistentDataType.INTEGER);
                left = (previous == null ? random.nextInt(rules.min(), rules.max() + 1) : previous) - 1;
                data.set(remaining, PersistentDataType.INTEGER, left);
                if (left == 0) {
                    respawns.deplete(node, rules);
                }
            }
            var recipient = plugin.getServer().getPlayer(playerId);
            if (recipient == null) {
                rewards.forEach(item -> location.getWorld().dropItemNaturally(location, item));
            } else {
                rewards.forEach(item -> CustomItems.give(recipient, item));
                recipient.playSound(location, rules.finishSound(), 0.65f, 1.0f);
                var visuals = visualsByTag.get(rules.tag());
                if (visuals != null) {
                    visuals.play(recipient, location, "finish");
                }
                recipient.sendActionBar(messages.get("living.resource.harvested", "amount", quantity, "xp", xp, "left", left));
            }
        }, () -> {
            rewardingNodes.remove(node.getUniqueId());
            deny(player, messages.get("living.resource.reward-save-failed"));
        });
    }

    private Entity target(Player player, ResourceNodeRules rules) {
        var eye = player.getEyeLocation();
        var direction = eye.getDirection();
        var block = eye.getWorld().rayTraceBlocks(eye, direction, rules.reach(), FluidCollisionMode.NEVER, true);
        double maxDistance = block == null ? rules.reach() : block.getHitPosition().distance(eye.toVector());
        if (maxDistance <= 0) {
            return null;
        }
        var box = new BoundingBox(-rules.halfLength(), -0.05, -rules.halfWidth(),
                rules.halfLength(), rules.height(), rules.halfWidth());
        Entity best = null;
        double distance = maxDistance;
        double scan = rules.reach() + Math.max(rules.halfLength(), rules.halfWidth());
        for (var node : eye.getWorld().getNearbyEntities(eye, scan, scan, scan,
                entity -> entity.getScoreboardTags().contains(rules.tag()))) {
            var location = node.getLocation();
            double yaw = Math.toRadians(location.getYaw());
            var offset = rotate(eye.toVector().subtract(location.toVector()), yaw);
            var hit = box.rayTrace(offset, rotate(direction, yaw), distance);
            if (hit != null) {
                distance = hit.getHitPosition().distance(offset);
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
        var display = base.getWorld().spawn(base.add(0, 1, 0), ItemDisplay.class, entity -> {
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

    private void cancel(Player player) {
        var harvest = harvests.remove(player.getUniqueId());
        if (harvest != null) {
            harvest.removeDisplay();
            player.sendActionBar(messages.get("living.resource.cancelled"));
        }
    }

    /** 좌클릭 = 팔 휘두름. 공격이 아닌 허공·노드 클릭만 작업 시작 요청으로 모은다 (tickPlayers가 소비). */
    @EventHandler
    public void onSwing(PlayerAnimationEvent event) {
        if (event.getAnimationType() == PlayerAnimationType.ARM_SWING) {
            clicked.add(event.getPlayer().getUniqueId());
        }
    }

    /** 다른 엔티티를 공격한 클릭은 작업을 시작하지 않는다 (일반 공격과 작업의 중복 처리 방지). 노드 공격은 일반 공격이 아니다. */
    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
    public void onAttack(PrePlayerAttackEntityEvent event) {
        var target = event.getAttacked();
        boolean node = rulesByTool.values().stream().anyMatch(rules -> target.getScoreboardTags().contains(rules.tag()));
        if (!node) {
            attacked.put(event.getPlayer().getUniqueId(), tick);
        }
    }

    /** 노드는 피해를 받지 않는다. 좌클릭이 공격으로 처리되지 않게 막는다. */
    @EventHandler(ignoreCancelled = true)
    public void onNodeDamage(EntityDamageByEntityEvent event) {
        var tags = event.getEntity().getScoreboardTags();
        if (!tags.isEmpty() && rulesByTool.values().stream().anyMatch(rules -> tags.contains(rules.tag()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) { cancel(event.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) { cancel(event.getPlayer()); }

    /** 예전 우클릭 사용형 도구(소모성 컴포넌트가 남은 아이템)가 소모되지 않게 막는다. */
    @EventHandler
    public void onConsume(org.bukkit.event.player.PlayerItemConsumeEvent event) {
        if (rulesByTool.containsKey(CustomItems.id(event.getItem()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancel(event.getPlayer());
        hints.clear(event.getPlayer());
        clicked.remove(event.getPlayer().getUniqueId());
        attacked.remove(event.getPlayer().getUniqueId());
    }

    private record Harvest(UUID node, String tool, int grade, int start, int duration, ItemDisplay display) {
        void removeDisplay() {
            if (display != null) {
                display.remove();
            }
        }
    }
}
