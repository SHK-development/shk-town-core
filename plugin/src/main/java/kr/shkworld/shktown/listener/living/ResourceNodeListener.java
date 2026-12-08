package kr.shkworld.shktown.listener.living;

import io.papermc.paper.event.player.PlayerStopUsingItemEvent;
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
import org.bukkit.event.player.PlayerItemConsumeEvent;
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

/** 자원 노드(벌목·채광) 수확: 도구를 든 채 노드를 바라보면 진행하고, 완료되면 보상·경험치를 준다. 초기화는 LivingBootstrap. */
public final class ResourceNodeListener implements Listener {
    private final JavaPlugin plugin;
    private final LifeLicenseRepository licenses;
    private final LivingDeliveryStorage storage;
    private final PlayerTasks tasks;
    private final ResourceNodeRespawns respawns;
    private final NamespacedKey remaining;
    private final Map<String, ResourceNodeRules> rulesByTool = new HashMap<>();
    private final Map<UUID, Harvest> harvests = new HashMap<>();
    private final Set<UUID> rewardingNodes = new HashSet<>();
    private final Set<UUID> requireRelease = new HashSet<>();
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
    }

    public boolean hasTool(String tool) {
        return rulesByTool.containsKey(tool);
    }

    public void addTools(ResourceNodeRules rules) {
        for (String tool : rules.tools().keySet()) {
            rulesByTool.put(tool, rules);
        }
    }

    /** 진행 중인 수확 표시를 지운다. 재생성 대기 저장은 LivingBootstrap이 이어서 한다. */
    public void close() {
        harvests.values().forEach(Harvest::removeDisplay);
        harvests.clear();
    }

    public void tickPlayers() {
        tick++;
        for (var player : plugin.getServer().getOnlinePlayers()) {
            var id = player.getUniqueId();
            var harvest = harvests.get(id);
            if (harvest == null && tick % 5 != 0) {
                continue;
            }
            String tool = activeTool(player);
            var rules = rulesByTool.get(tool);
            if (rules == null) {
                cancel(player);
                requireRelease.remove(id);
                continue;
            }
            if (tasks.busy(id) || requireRelease.contains(id)) {
                continue;
            }
            Entity node = target(player, rules);
            if (harvest == null) {
                if (node != null && gate.accepting()) {
                    start(player, node, rules, tool);
                } else if (node != null) {
                    player.sendActionBar(Component.text(ServiceGate.REFUSAL));
                }
            } else if (node == null || !harvest.node().equals(node.getUniqueId()) || !harvest.tool().equals(tool)) {
                cancel(player);
            } else {
                progress(player, node, rules, harvest);
            }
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
            int grade = result.get().grade();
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
        if (player.isDead() || player.getGameMode() == GameMode.SPECTATOR || !player.isHandRaised()
                || player.getActiveItemHand() != EquipmentSlot.HAND) {
            return "";
        }
        return CustomItems.id(player.getInventory().getItemInMainHand());
    }

    private void deny(Player player, String message) {
        deny(player, Component.text(message));
    }

    private void deny(Player player, Component message) {
        if (player.isOnline()) {
            requireRelease.add(player.getUniqueId());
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

    @EventHandler
    public void onRelease(PlayerStopUsingItemEvent event) {
        requireRelease.remove(event.getPlayer().getUniqueId());
        cancel(event.getPlayer());
    }

    @EventHandler(ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) { cancel(event.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) { cancel(event.getPlayer()); }

    @EventHandler
    public void onConsume(PlayerItemConsumeEvent event) {
        if (rulesByTool.containsKey(CustomItems.id(event.getItem()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancel(event.getPlayer());
        requireRelease.remove(event.getPlayer().getUniqueId());
    }

    private record Harvest(UUID node, String tool, int grade, int start, int duration, ItemDisplay display) {
        void removeDisplay() {
            if (display != null) {
                display.remove();
            }
        }
    }
}
