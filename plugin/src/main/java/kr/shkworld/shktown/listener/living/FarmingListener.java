package kr.shkworld.shktown.listener.living;

import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.persistence.living.FarmingStorage;
import kr.shkworld.shktown.service.living.PlotDeeds;

import kr.shkworld.shktown.persistence.living.FarmingStorage.CropRecord;
import kr.shkworld.shktown.persistence.living.FarmingStorage.Owner;
import kr.shkworld.shktown.persistence.living.FarmingStorage.Pos;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.momirealms.customcrops.api.BukkitCustomCropsPlugin;
import net.momirealms.customcrops.api.core.block.BreakReason;
import net.momirealms.customcrops.api.core.block.CropBlock;
import net.momirealms.customcrops.api.core.world.Pos3;
import net.momirealms.customcrops.api.event.BoneMealUseEvent;
import net.momirealms.customcrops.api.event.CropBreakEvent;
import net.momirealms.customcrops.api.event.CropPlantEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Clock;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 농사 흐름 (farming.md 3장, FARMING-DEC-001). CustomCrops는 작물 블록·심기·외형을, Core는 농지·권한·재배 기록·성장
 * 판정·수확 보상을 맡는다. CustomCrops 자체 성장은 끄고(작물 설정 ignore-*-tick) Core가 심은 시각으로 외형 단계를 맞춘다.
 * 모든 상태(캐시)는 메인 스레드에서만 다룬다.
 */
public final class FarmingListener implements Listener {
    static final String BYPASS = "shktown.farming.bypass";

    private final JavaPlugin plugin;
    private final FarmingRules rules;
    private final FarmingStorage storage;
    private final LifeLicenseRepository licenses;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final PlotDeeds deeds;
    private final Clock clock;
    /** 밭 ID → 소유자. */
    public final Map<String, Owner> owners = new HashMap<>();
    /** 작물 위치 → 재배 기록. */
    public final Map<Pos, CropRecord> crops = new HashMap<>();
    private final Map<UUID, Integer> grades = new HashMap<>();
    private final Set<UUID> loading = new HashSet<>();

    public FarmingListener(JavaPlugin plugin, FarmingRules rules, FarmingStorage storage, LifeLicenseRepository licenses,
                    PlayerTasks tasks, ServiceGate gate, Clock clock) {
        this.plugin = plugin;
        this.rules = rules;
        this.storage = storage;
        this.licenses = licenses;
        this.tasks = tasks;
        this.gate = gate;
        this.deeds = new PlotDeeds(plugin, rules);
        this.clock = clock;
    }

    public PlotDeeds deeds() {
        return deeds;
    }

    public void register(Map<String, Owner> loadedOwners, List<CropRecord> loadedCrops) {
        owners.putAll(loadedOwners);
        loadedCrops.forEach(record -> crops.put(record.pos(), record));
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getOnlinePlayers().forEach(player -> loadGrade(player));
        long period = 20L * rules.syncSeconds();
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::syncVisuals, period, period);
    }

    // ---------- 등급 캐시 (심기 허용 판정용. 수확 보상은 DB 등급을 쓴다) ----------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        loadGrade(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        grades.remove(event.getPlayer().getUniqueId());
    }

    public void loadGrade(Player player) {
        var id = player.getUniqueId();
        if (!loading.add(id)) {
            return;
        }
        tasks.run(id, connection -> licenses.findProgress(connection, id, LicenseType.FARMING), progress -> {
            loading.remove(id);
            progress.ifPresentOrElse(p -> grades.put(id, p.grade()), () -> grades.remove(id));
        }, () -> loading.remove(id));
    }

    // ---------- 심기 (FARMING-REQ-003·004) ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlant(CropPlantEvent event) {
        var player = event.getPlayer();
        var id = player.getUniqueId();
        var pos = pos(event.location());
        var crop = rules.crop(event.cropConfig().id());
        if (crop.isEmpty()) {
            refuse(event, player, "SHK 농작물만 심을 수 있습니다.");
            return;
        }
        var plot = rules.plotAt(pos.world(), pos.x(), pos.y(), pos.z());
        if (plot.isEmpty() || pos.y() != plot.get().y() + 1) {
            refuse(event, player, "농사 구역의 내 농지에서만 심을 수 있습니다.");
            return;
        }
        var owner = owners.get(plot.get().id());
        if (owner == null || !owner.player().equals(id)) {
            refuse(event, player, "본인 소유 농지에서만 심을 수 있습니다.");
            return;
        }
        if (!gate.accepting()) {
            refuse(event, player, ServiceGate.REFUSAL);
            return;
        }
        if (tasks.busy(id)) {
            refuse(event, player, "이전 요청이 처리 중입니다.");
            return;
        }
        Integer grade = grades.get(id);
        if (grade == null) {
            loadGrade(player);
            refuse(event, player, "농사 라이센스를 확인하는 중입니다. 잠시 후 다시 심어주세요.");
            return;
        }
        if (!FarmingRules.canPlant(grade, crop.get())) {
            // 승급 직후일 수 있으므로 등급을 다시 읽는다.
            loadGrade(player);
            refuse(event, player, "농사 " + crop.get().grade() + "급부터 재배할 수 있는 작물입니다.");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlanted(CropPlantEvent event) {
        var player = event.getPlayer();
        var pos = pos(event.location());
        var plot = rules.plotAt(pos.world(), pos.x(), pos.y(), pos.z()).orElseThrow();
        var record = new CropRecord(pos, plot.id(), player.getUniqueId(), event.cropConfig().id(), clock.millis());
        crops.put(pos, record);
        var seed = rules.crop(record.crop()).orElseThrow().seed();
        tasks.run(player, connection -> {
            storage.plant(connection, record);
            return true;
        }, ok -> {}, () -> {
            // 기록하지 못한 작물은 보상 근거가 없으므로 되돌린다: 작물 제거, 씨앗 반환 (farming.md 3.4).
            if (record.equals(crops.get(pos))) {
                crops.remove(pos);
                remove(pos);
            }
            var online = plugin.getServer().getPlayer(record.player());
            if (online != null) {
                CustomItems.give(online, CustomItems.create(seed, 1));
                online.sendActionBar(Component.text("심기를 기록하지 못해 되돌렸습니다. 씨앗을 돌려드렸습니다."));
            }
        });
    }

    private static void refuse(CropPlantEvent event, Player player, String message) {
        event.setCancelled(true);
        player.sendActionBar(Component.text(message));
    }

    // ---------- 수확 (FARMING-REQ-005·006) ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(CropBreakEvent event) {
        var pos = pos(event.location());
        var record = crops.get(pos);
        boolean protectedSpot = record != null || rules.inZone(pos.world(), pos.x(), pos.y(), pos.z());
        if (!protectedSpot) {
            return;
        }
        if (event.reason() != BreakReason.BREAK || !(event.entityBreaker() instanceof Player player)) {
            // 밟기·폭발·물리(아래 블록 파괴 등)로 작물이 없어지지 않게 한다.
            event.setCancelled(true);
            return;
        }
        var id = player.getUniqueId();
        if (record == null) {
            // 기록 없는 작물 (심기 저장 실패 후 되돌리지 못한 것 등): 밭 주인·운영진만 보상 없이 정리할 수 있다.
            var plot = rules.plotAt(pos.world(), pos.x(), pos.y(), pos.z());
            var owner = plot.map(p -> owners.get(p.id())).orElse(null);
            if ((owner == null || !owner.player().equals(id)) && !player.hasPermission(BYPASS)) {
                deny(event, player, "본인 소유 농지의 작물만 수확할 수 있습니다.");
            } else {
                player.sendActionBar(Component.text("기록이 없는 작물을 정리했습니다 (보상 없음)."));
            }
            return;
        }
        if (!record.player().equals(id)) {
            deny(event, player, "다른 플레이어의 작물은 수확하거나 부술 수 없습니다.");
            return;
        }
        if (!gate.accepting()) {
            deny(event, player, ServiceGate.REFUSAL);
            return;
        }
        if (tasks.busy(id)) {
            deny(event, player, "이전 요청이 처리 중입니다.");
            return;
        }
        if (!rules.isSickle(CustomItems.id(player.getInventory().getItemInMainHand()))) {
            deny(event, player, "농작물은 낫으로 수확합니다. (/농사 낫구매)");
            return;
        }
        var crop = rules.crop(record.crop());
        if (crop.isEmpty()) {
            deny(event, player, "설정에서 빠진 작물이라 수확할 수 없습니다. 운영진에게 알려주세요.");
            return;
        }
        long now = clock.millis();
        if (!FarmingRules.ripe(record.plantedAt(), now, crop.get())) {
            long left = FarmingRules.remainingSeconds(record.plantedAt(), now, crop.get());
            deny(event, player, "아직 자라는 중입니다. 남은 시간 " + format(left));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBroken(CropBreakEvent event) {
        var pos = pos(event.location());
        var record = crops.get(pos);
        if (record == null || !(event.entityBreaker() instanceof Player player)
                || !record.player().equals(player.getUniqueId())) {
            return;
        }
        // 캐시에서 먼저 빼 같은 작물의 두 번째 수확을 막는다. DB 기록 삭제(1행)가 최종 방지선이다.
        crops.remove(pos);
        var crop = rules.crop(record.crop()).orElseThrow();
        String sickle = CustomItems.id(player.getInventory().getItemInMainHand());
        var location = event.location();
        tasks.run(player, connection -> storage.harvest(connection, record, crop.xp()), progress -> {
            var online = plugin.getServer().getPlayer(record.player());
            if (progress.isEmpty()) {
                if (online != null) {
                    online.sendActionBar(Component.text("이미 수확했거나 기록이 없는 작물입니다."));
                }
                return;
            }
            int grade = progress.get().grade();
            if (online == null) {
                // 경험치는 저장됐다. 접속을 끊은 뒤 끝난 드문 경우라 아이템은 지급하지 않는다 (FARMING-RISK-003).
                plugin.getLogger().warning("농사 수확 보상 미지급(오프라인): player=" + record.player() + ", crop="
                        + record.crop() + ", pos=" + record.pos());
                return;
            }
            grades.put(online.getUniqueId(), grade);
            int amount = rules.amount(grade, sickle, ThreadLocalRandom.current());
            CustomItems.give(online, CustomItems.create(crop.item(), amount));
            online.playSound(location, org.bukkit.Sound.BLOCK_CROP_BREAK, 0.7f, 1.0f);
            online.sendActionBar(Component.text("수확 " + amount + "개 · " + crop.xp() + " XP"));
        }, () -> {
            var online = plugin.getServer().getPlayer(record.player());
            if (online != null) {
                online.sendActionBar(Component.text("수확을 저장하지 못했습니다."));
            }
        });
    }

    private static void deny(CropBreakEvent event, Player player, String message) {
        event.setCancelled(true);
        player.sendActionBar(Component.text(message));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBoneMeal(BoneMealUseEvent event) {
        // 기획에 없는 성장 가속 (FARMING-DEC-005). 성장은 Core 시각 기준이라 외형만 바뀌는 것도 막는다.
        event.setCancelled(true);
    }

    // ---------- 농지 구매 서류 사용 (FARMING-REQ-002, DEC-004) ----------

    @EventHandler(priority = EventPriority.HIGH)
    public void onDeed(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND
                || event.getClickedBlock() == null) {
            return;
        }
        var player = event.getPlayer();
        var deed = deeds.read(player.getInventory().getItemInMainHand());
        if (deed.isEmpty()) {
            return;
        }
        event.setCancelled(true);
        var id = player.getUniqueId();
        if (!id.equals(deed.get().owner())) {
            player.sendMessage("본인이 구매한 농지 구매 서류만 쓸 수 있습니다.");
            return;
        }
        if (!gate.accepting()) {
            player.sendMessage(ServiceGate.REFUSAL);
            return;
        }
        if (tasks.busy(id)) {
            player.sendMessage("이전 요청이 처리 중입니다.");
            return;
        }
        var block = event.getClickedBlock();
        var plot = rules.plotAtColumn(block.getWorld().getName(), block.getX(), block.getZ());
        if (plot.isEmpty()) {
            player.sendMessage("농사 구역의 농지 안에서 사용해주세요.");
            return;
        }
        if (owners.containsKey(plot.get().id())) {
            player.sendMessage("이미 주인이 있는 농지입니다.");
            return;
        }
        int slot = deed.get().slot();
        if (ownedSlot(id, slot).isPresent()) {
            player.sendMessage("이미 " + slot + "번째 농지를 가지고 있습니다.");
            return;
        }
        var rule = rules.deeds().get(slot);
        String plotId = plot.get().id();
        tasks.run(player, connection -> storage.claim(connection, plotId, id, slot, rule.grade(), clock.millis()),
                result -> {
                    if (result == FarmingStorage.Claim.CLAIMED) {
                        owners.put(plotId, new Owner(id, slot));
                    }
                    var online = plugin.getServer().getPlayer(id);
                    if (online == null) {
                        return;
                    }
                    switch (result) {
                        case CLAIMED -> {
                            // 등록이 끝난 뒤에만 서류를 쓴다. 실패하면 서류는 그대로 (개발자 결정: 사용 실패 시 유지).
                            if (!deeds.takeOne(online, slot)) {
                                plugin.getLogger().warning("농지 등록 후 서류를 찾지 못함: player=" + id + ", plot=" + plotId);
                            }
                            online.saveData();
                            online.sendMessage("농지 " + plotId + "을(를) 구매했습니다. 이 농지에서 작물을 재배할 수 있습니다.");
                        }
                        case NO_LICENSE -> online.sendMessage("농사 라이센스가 필요합니다.");
                        case LOW_GRADE -> online.sendMessage("농사 " + rule.grade() + "급 이상이어야 이 서류를 쓸 수 있습니다.");
                        case PLOT_TAKEN -> online.sendMessage("이미 주인이 있는 농지입니다.");
                        case SLOT_USED -> online.sendMessage("이미 " + slot + "번째 농지를 가지고 있습니다.");
                    }
                }, () -> {
                    var online = plugin.getServer().getPlayer(id);
                    if (online != null) {
                        online.sendMessage("농지 구매를 처리하지 못했습니다. 서류는 그대로입니다. 잠시 후 다시 시도해주세요.");
                    }
                });
    }

    public Optional<String> ownedSlot(UUID player, int slot) {
        return owners.entrySet().stream().filter(e -> e.getValue().player().equals(player) && e.getValue().slot() == slot)
                .map(Map.Entry::getKey).findFirst();
    }

    // ---------- 농사 구역 보호 (FARMING-REQ-007, DEC-002) ----------

    private boolean inZone(Block block) {
        return rules.inZone(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    /** 이 플레이어가 이 블록을 바꿀 수 있는가: 운영진 우회 또는 그 블록이 본인 밭 안. */
    private boolean mayEdit(Player player, Block block) {
        if (player.hasPermission(BYPASS)) {
            return true;
        }
        var plot = rules.plotAt(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        var owner = plot.map(p -> owners.get(p.id())).orElse(null);
        return owner != null && owner.player().equals(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        var block = event.getBlock();
        if (!inZone(block)) {
            return;
        }
        var player = event.getPlayer();
        if (!mayEdit(player, block)) {
            event.setCancelled(true);
            player.sendActionBar(Component.text("농사 구역은 보호되어 있습니다."));
            return;
        }
        // 작물이 있는 경작지를 부수면 작물이 떨어져 재배 기록과 어긋난다.
        var above = pos(block.getLocation().add(0, 1, 0));
        if (crops.containsKey(above) && !player.hasPermission(BYPASS)) {
            event.setCancelled(true);
            player.sendActionBar(Component.text("작물을 먼저 수확해주세요."));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (inZone(event.getBlock()) && !mayEdit(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(Component.text("농사 구역은 보호되어 있습니다."));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        var block = event.getClickedBlock();
        if (block == null || !inZone(block)) {
            return;
        }
        if (event.getAction() == Action.PHYSICAL && block.getType() == Material.FARMLAND) {
            event.setCancelled(true);
            return;
        }
        var item = event.getItem();
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && item != null && Tag.ITEMS_HOES.isTagged(item.getType())
                && !mayEdit(event.getPlayer(), block)) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(Component.text("본인 소유 농지에서만 땅을 갈 수 있습니다."));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent event) {
        if (inZone(event.getBlock()) && !(event.getEntity() instanceof Player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFade(BlockFadeEvent event) {
        // 물이 없어도 경작지가 흙으로 돌아가지 않게 한다 (CustomCrops 물 조건을 쓰지 않음, DEC-005).
        if (event.getBlock().getType() == Material.FARMLAND && inZone(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent event) {
        if (inZone(event.getToBlock()) && !inZone(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (inZone(event.getBlock().getRelative(event.getDirection()))
                || event.getBlocks().stream().anyMatch(b -> inZone(b) || inZone(b.getRelative(event.getDirection())))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (event.getBlocks().stream().anyMatch(this::inZone)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::inZone);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::inZone);
    }

    @EventHandler
    public void onConsume(PlayerItemConsumeEvent event) {
        // 생활 자원 전용 농작물은 먹지 않는다 (FARMING-DEC-010). CraftEngine 설정으로 막지만 재질이 바뀌어도 막히게 한다.
        String id = CustomItems.id(event.getItem());
        if (rules.crops().values().stream().anyMatch(crop -> crop.item().equals(id))) {
            event.setCancelled(true);
        }
    }

    // ---------- 외형 단계 동기화 (DEC-001) ----------

    /** 불러온 청크의 작물만, 외형 단계가 Core 기준보다 늦으면 따라가게 한다 (앞서는 일은 없다: CustomCrops 자체 성장 꺼짐). */
    public void syncVisuals() {
        var api = BukkitCustomCropsPlugin.getInstance();
        long now = clock.millis();
        for (var record : crops.values()) {
            var world = plugin.getServer().getWorld(record.pos().world());
            if (world == null || !world.isChunkLoaded(record.pos().x() >> 4, record.pos().z() >> 4)) {
                continue;
            }
            var crop = rules.crop(record.crop());
            var ccWorld = api.getWorldManager().getWorld(world);
            if (crop.isEmpty() || ccWorld.isEmpty()) {
                continue;
            }
            var pos3 = new Pos3(record.pos().x(), record.pos().y(), record.pos().z());
            var state = ccWorld.get().getLoadedBlockState(pos3);
            if (state.isEmpty() || !(state.get().type() instanceof CropBlock block)) {
                continue;
            }
            int current = block.point(state.get());
            int target = FarmingRules.visualPoint(record.plantedAt(), now, crop.get(), block.config(state.get()).maxPoints());
            if (target > current) {
                api.getAPI().addPointToCrop(location(record.pos()), target - current);
            }
        }
    }

    /** 현재 외형 점수 (S8 확인용). 없으면 -1. */
    public int visualPoint(Pos pos) {
        var world = plugin.getServer().getWorld(pos.world());
        if (world == null) {
            return -1;
        }
        var ccWorld = BukkitCustomCropsPlugin.getInstance().getWorldManager().getWorld(world);
        var state = ccWorld.flatMap(w -> w.getLoadedBlockState(new Pos3(pos.x(), pos.y(), pos.z())));
        if (state.isEmpty() || !(state.get().type() instanceof CropBlock block)) {
            return -1;
        }
        return block.point(state.get());
    }

    // ---------- 작물 제거 (심기 저장 실패, 농지 회수) ----------

    /** CustomCrops 데이터와 블록을 함께 지운다. 이미 없으면 아무것도 하지 않는다. */
    public void remove(Pos pos) {
        var world = plugin.getServer().getWorld(pos.world());
        if (world == null) {
            return;
        }
        var ccWorld = BukkitCustomCropsPlugin.getInstance().getWorldManager().getWorld(world);
        var pos3 = new Pos3(pos.x(), pos.y(), pos.z());
        ccWorld.ifPresent(w -> w.removeBlockState(pos3));
        var block = world.getBlockAt(pos.x(), pos.y(), pos.z());
        if (CraftEngineBlocks.isCustomBlock(block)) {
            CraftEngineBlocks.remove(block);
        } else if (!block.getType().isAir() && !block.getType().isSolid()) {
            block.setType(Material.AIR);
        }
    }

    /** 농지 회수 뒤: 그 밭의 작물 층 25칸에서 기록·실제 작물을 모두 없앤다 (기록 없는 작물 포함). */
    public void clearPlot(FarmingRules.Plot plot) {
        crops.values().removeIf(record -> record.plot().equals(plot.id()));
        var world = plugin.getServer().getWorld(plot.world());
        if (world == null) {
            return;
        }
        var ccWorld = BukkitCustomCropsPlugin.getInstance().getWorldManager().getWorld(world);
        for (int dx = 0; dx < FarmingRules.PLOT_SIZE; dx++) {
            for (int dz = 0; dz < FarmingRules.PLOT_SIZE; dz++) {
                var pos = new Pos(plot.world(), plot.x() + dx, plot.y() + 1, plot.z() + dz);
                world.getChunkAt(pos.x() >> 4, pos.z() >> 4).load();
                var state = ccWorld.flatMap(w -> w.getBlockState(new Pos3(pos.x(), pos.y(), pos.z())));
                if (state.isPresent() && state.get().type() instanceof CropBlock) {
                    remove(pos);
                }
            }
        }
    }

    // ---------- 도우미 ----------

    public static Pos pos(Location location) {
        return new Pos(location.getWorld().getName(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    private Location location(Pos pos) {
        return new Location(plugin.getServer().getWorld(pos.world()), pos.x(), pos.y(), pos.z());
    }

    public static String format(long seconds) {
        long minutes = seconds / 60;
        return minutes > 0 ? minutes + "분 " + (seconds % 60) + "초" : seconds + "초";
    }
}
