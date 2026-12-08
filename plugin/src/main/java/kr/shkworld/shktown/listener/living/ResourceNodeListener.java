package kr.shkworld.shktown.listener.living;

import kr.shkworld.shktown.command.living.LivingJobCommands;
import kr.shkworld.shktown.config.living.LivingJobOffers;
import kr.shkworld.shktown.core.living.resource.ResourceNodeRules;
import kr.shkworld.shktown.config.living.ResourceNodeRulesLoader;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.persistence.living.LivingDeliveryStorage;
import kr.shkworld.shktown.service.living.ResourceNodeRespawns;

import io.papermc.paper.event.player.PlayerStopUsingItemEvent;
import kr.shkworld.shktown.integration.customcrops.FarmingGuard;
import kr.shkworld.shktown.service.living.FarmingModule;
import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.config.living.FarmingRulesLoader;
import kr.shkworld.shktown.persistence.living.FarmingStorage;
import kr.shkworld.shktown.integration.customfishing.FishingGuard;
import kr.shkworld.shktown.service.living.FishingModule;
import kr.shkworld.shktown.config.living.FishingRulesLoader;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.service.license.PromotionService;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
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

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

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
    private int tick;

    private FishingModule fishing;

    /**
     * @param promotions   영수증 결제를 쓸 수 없으면 null (승급만 비활성)
     * @param nodeJobs     MythicMobs가 있으면 true. 없으면 노드 직업(벌목·채광)만 끈다
     * @param fishingGuard CustomFishing이 없으면 null (낚시를 켜지 않음)
     * @param farmingGuard CustomCrops가 없으면 null (농사를 켜지 않음)
     */
    public ResourceNodeListener(JavaPlugin plugin, DataSource source, LifeLicenseRepository licenses,
                               PromotionService promotions, String currency, ServiceGate gate, boolean nodeJobs,
                               FishingGuard fishingGuard, FarmingGuard farmingGuard)
            throws IOException, SQLException {
        this.plugin = plugin;
        this.gate = gate;
        this.licenses = licenses;
        this.storage = new LivingDeliveryStorage(plugin, licenses);
        this.tasks = new PlayerTasks(plugin, source);
        this.respawns = new ResourceNodeRespawns(plugin);
        this.remaining = new NamespacedKey(plugin, "gathering_remaining");

        // 공통(DB 테이블·기존 납품 기록) 실패는 생활 직업 전체를 끈다. 직업별 설정·명령 오류는 그 직업만 끈다 (S9 M2).
        storage.initialize(source);
        boolean deliveries = prepareDeliveries(source);
        if (nodeJobs) {
            for (var profile : List.of(LivingJobCommands.Profile.WOODCUTTING, LivingJobCommands.Profile.MINING)) {
                var file = profile.license().getId() + ".yml";
                try {
                    enableJob(profile, load(file), promotions, currency, deliveries, gate);
                } catch (IOException | RuntimeException error) {
                    plugin.getLogger().log(Level.SEVERE, profile.name() + " 직업을 켜지 못했습니다 (" + file
                            + " 확인). 다른 생활 직업은 그대로 동작합니다.", error);
                }
            }
        } else {
            plugin.getLogger().severe("MythicMobs가 없어 노드 직업(벌목·채광)을 켜지 않습니다. 다른 생활 직업은 그대로 동작합니다.");
        }
        if (fishingGuard != null) {
            enableFishing(promotions, currency, deliveries, fishingGuard);
        } else {
            plugin.getLogger().info("CustomFishing이 없어 낚시를 켜지 않습니다.");
        }
        if (farmingGuard != null) {
            enableFarming(source, promotions, currency, deliveries, farmingGuard);
        } else {
            plugin.getLogger().info("CustomCrops가 없어 농사를 켜지 않습니다.");
        }

        var server = plugin.getServer();
        server.getPluginManager().registerEvents(this, plugin);
        server.getScheduler().runTaskTimer(plugin, this::tickPlayers, 1, 1);
        if (nodeJobs) {
            server.getScheduler().runTaskTimer(plugin, respawns::tick, 20, 20);
        }
    }

    /** 낚시는 노드가 없다: 명령·승급·납품은 {@link LivingJobCommands}를 그대로 쓰고, 낚시 흐름은 {@link FishingModule}이 맡는다. */
    private void enableFishing(PromotionService promotions, String currency, boolean deliveries, FishingGuard guard) {
        var profile = LivingJobCommands.Profile.FISHING;
        var file = profile.license().getId() + ".yml";
        YamlConfiguration yaml;
        LivingJobOffers offers;
        try {
            // 설정 오류는 시작 시점에 바로 알린다.
            yaml = load(file);
            offers = LivingJobOffers.load(yaml);
            FishingRulesLoader.load(yaml);
        } catch (IOException | RuntimeException error) {
            fishingFailed(file, error);
            return;
        }
        // 아이템 검증·명령 연결·가드 활성화는 CraftEngine 아이템 로드 뒤 (CustomItems.afterItemsLoaded).
        CustomItems.afterItemsLoaded(plugin, yaml.getStringList("rods").getFirst(), () -> {
            try {
                var module = FishingModule.prepare(plugin, yaml, licenses, tasks, gate);
                new LivingJobCommands(plugin, profile, storage, promotions, currency, tasks, offers, deliveries, gate).enable();
                module.start(guard);
                fishing = module;
                plugin.getLogger().info("낚시를 켰습니다.");
            } catch (RuntimeException error) {
                fishingFailed(file, error);
            }
        });
    }

    /**
     * 농사 (farming.md 3.1): 승급은 {@link LivingJobCommands}(교환·납품 없음), 농지·심기·수확은 {@link FarmingModule}.
     * 설정·테이블은 시작 시점에, 아이템 확인과 활성화는 CraftEngine 아이템 로드 뒤 (낚시와 같은 두 단계).
     */
    private void enableFarming(DataSource source, PromotionService promotions, String currency, boolean deliveries,
                               FarmingGuard guard) {
        var profile = LivingJobCommands.Profile.FARMING;
        var file = profile.license().getId() + ".yml";
        FarmingRules rules;
        LivingJobOffers offers;
        var farmStorage = new FarmingStorage(licenses);
        try {
            var yaml = load(file);
            offers = LivingJobOffers.load(yaml);
            rules = FarmingRulesLoader.load(yaml);
            farmStorage.initialize(source);
        } catch (IOException | SQLException | RuntimeException error) {
            farmingFailed(file, error);
            return;
        }
        CustomItems.afterItemsLoaded(plugin, rules.crops().values().iterator().next().seed(), () -> {
            try {
                var module = FarmingModule.prepare(plugin, rules, farmStorage, licenses, tasks, gate);
                module.start(guard, () -> new LivingJobCommands(plugin, profile, storage, promotions, currency, tasks, offers,
                        deliveries, gate).enable());
            } catch (RuntimeException error) {
                farmingFailed(file, error);
            }
        });
    }

    private void farmingFailed(String file, Exception error) {
        plugin.getLogger().log(Level.SEVERE, "농사를 켜지 못했습니다 (" + file
                + " 확인). 농사 심기·수확은 차단되며 다른 생활 직업은 그대로 동작합니다.", error);
    }

    private void fishingFailed(String file, Exception error) {
        plugin.getLogger().log(Level.SEVERE, "낚시를 켜지 못했습니다 (" + file
                + " 확인). 낚시 보상은 차단되며 다른 생활 직업은 그대로 동작합니다.", error);
    }

    /** 기존 벌목 납품 기록 복사가 실패하면 하루 1회 보장을 확인할 수 없으므로 납품 기능을 켜지 않는다. */
    private boolean prepareDeliveries(DataSource source) {
        try {
            int copied = storage.copyWoodcuttingDeliveries(source);
            if (copied > 0) {
                plugin.getLogger().info("기존 벌목 납품 기록 " + copied + "건을 life_deliveries로 복사했습니다.");
            }
            return true;
        } catch (SQLException | RuntimeException error) {
            plugin.getLogger().log(Level.SEVERE, "기존 벌목 납품 기록을 복사하지 못해 일일 납품을 비활성화합니다.", error);
            return false;
        }
    }

    private YamlConfiguration load(String name) throws IOException {
        var path = plugin.getDataFolder().toPath().resolve(name);
        if (Files.notExists(path)) {
            plugin.saveResource(name, false);
        }
        var yaml = new YamlConfiguration();
        try {
            yaml.load(path.toFile());
        } catch (org.bukkit.configuration.InvalidConfigurationException error) {
            throw new IOException("직업 설정을 읽을 수 없습니다: " + name, error);
        }
        return yaml;
    }

    /** 설정 검증과 명령 연결이 모두 성공한 뒤에만 도구를 등록한다 (일부만 켜진 직업을 만들지 않음). */
    private void enableJob(LivingJobCommands.Profile profile, YamlConfiguration yaml, PromotionService promotions,
                           String currency, boolean deliveries, ServiceGate gate) {
        var rules = ResourceNodeRulesLoader.load(profile.license(), yaml);
        var offers = LivingJobOffers.load(yaml);
        for (String tool : rules.tools().keySet()) {
            if (rulesByTool.containsKey(tool)) {
                throw new IllegalArgumentException("여러 직업에 등록된 도구: " + tool);
            }
        }
        new LivingJobCommands(plugin, profile, storage, promotions, currency, tasks, offers, deliveries, gate).enable();
        for (String tool : rules.tools().keySet()) {
            rulesByTool.put(tool, rules);
        }
    }

    /** 결과 콜백이 아직 끝나지 않은 DB 작업 수 (안전 종료 대기 조건). */
    public int pendingTasks() {
        return tasks.pending();
    }

    public void close() {
        if (fishing != null) {
            fishing.close();
        }
        harvests.values().forEach(Harvest::removeDisplay);
        harvests.clear();
        respawns.savePending();
    }

    private void tickPlayers() {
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
                deny(player, "이 작업에 필요한 라이센스가 없습니다.");
                return;
            }
            int grade = result.get().grade();
            ItemDisplay display = rules.progressPrefix() == null ? null : spawnDisplay(player, node.getLocation());
            harvests.put(playerId, new Harvest(nodeId, tool, grade, tick, rules.duration(grade, rules.tools().get(tool)), display));
        }, () -> deny(player, "생활 라이센스를 확인하지 못했습니다."));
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
                player.sendActionBar(Component.text("채취 중 · " + elapsed * 100 / harvest.duration() + "%"));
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
                deny(player, "채취 경험치를 저장하지 못했습니다.");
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
                recipient.sendActionBar(Component.text("채취 " + quantity + "개 · " + xp + " XP · 남은 횟수 " + left));
            }
        }, () -> {
            rewardingNodes.remove(node.getUniqueId());
            deny(player, "채취 보상을 저장하지 못했습니다.");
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
        if (player.isOnline()) {
            requireRelease.add(player.getUniqueId());
            player.sendActionBar(Component.text(message));
        }
    }

    private void cancel(Player player) {
        var harvest = harvests.remove(player.getUniqueId());
        if (harvest != null) {
            harvest.removeDisplay();
            player.sendActionBar(Component.text("채취 취소"));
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
