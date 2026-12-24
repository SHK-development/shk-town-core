package kr.shkworld.shktown.listener.living;

import io.papermc.paper.event.player.PlayerOpenSignEvent;
import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.listener.world.SignEdits;
import kr.shkworld.shktown.listener.world.WorldBuildGuard;
import kr.shkworld.shktown.persistence.PlayerSettingsStorage;
import kr.shkworld.shktown.persistence.living.FarmingStorage;
import kr.shkworld.shktown.service.living.PlotDeeds;

import kr.shkworld.shktown.persistence.living.FarmingStorage.CropRecord;
import kr.shkworld.shktown.persistence.living.FarmingStorage.Owner;
import kr.shkworld.shktown.persistence.living.FarmingStorage.Pos;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import kr.shkworld.shktown.message.Messages;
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
import org.bukkit.World;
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
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Clock;
import java.util.logging.Level;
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
    /** 다시 읽기(/shktown reload farming)로 바뀐다. */
    private FarmingRules rules;
    private final FarmingStorage storage;
    private final LifeLicenseRepository licenses;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final PlotDeeds deeds;
    private final Clock clock;
    private final Messages messages;
    private Visuals visuals;
    private org.bukkit.scheduler.BukkitTask syncTask;
    private final PlayerSettingsStorage settings;
    /** 성장 완료 연출을 이미 보여 준 작물 (재시작하면 비워진다). */
    private final Set<Pos> readied = new HashSet<>();
    /** 밭 ID → 소유자. */
    public final Map<String, Owner> owners = new HashMap<>();
    /** 작물 위치 → 재배 기록. */
    public final Map<Pos, CropRecord> crops = new HashMap<>();
    private final Map<UUID, Integer> grades = new HashMap<>();
    private boolean active;
    /** 미성숙 작물 보호 개인 설정 캐시. 값이 없으면(불러오는 중 포함) 기본값 켜짐으로 본다. */
    private final Map<UUID, Boolean> protectUnripe = new java.util.concurrent.ConcurrentHashMap<>();
    /** 성장 중에 부수기로 허용된 작물 위치 (보상 없이 기록만 지운다). 메인 스레드 전용. */
    private final Set<Pos> unripeBreaks = new HashSet<>();
    private final Set<UUID> loading = new HashSet<>();
    /** 바닥 때문에 등록을 거절했다고 콘솔에 알린 농지와 그때의 칸 (서류를 연달아 눌러도 같은 경고를 되풀이하지 않는다). */
    private final Map<String, List<PlotGround.Cell>> reportedRefusals = new HashMap<>();

    public FarmingListener(JavaPlugin plugin, FarmingRules rules, FarmingStorage storage, LifeLicenseRepository licenses,
                    PlayerTasks tasks, ServiceGate gate, Clock clock, Messages messages, Visuals visuals,
                    PlayerSettingsStorage settings) {
        this.plugin = plugin;
        this.rules = rules;
        this.storage = storage;
        this.licenses = licenses;
        this.tasks = tasks;
        this.gate = gate;
        this.deeds = new PlotDeeds(plugin, rules, messages);
        this.clock = clock;
        this.messages = messages;
        this.visuals = visuals;
        this.settings = settings;
        this.signs = new PlotSigns(plugin, messages);
    }

    public PlotDeeds deeds() {
        return deeds;
    }

    /** 소유와 기록을 읽어 농사를 시작했는가. */
    public boolean active() {
        return active;
    }

    /** 농사 등급, 라이센스가 없거나 아직 읽지 않았으면 null. */
    public Integer grade(UUID player) {
        return grades.get(player);
    }

    public void register(Map<String, Owner> loadedOwners, List<CropRecord> loadedCrops) {
        active = true;
        owners.putAll(loadedOwners);
        loadedCrops.forEach(record -> crops.put(record.pos(), record));
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getOnlinePlayers().forEach(player -> {
            loadGrade(player);
            loadProtection(player);
        });
        // 켤 때는 농지 바닥을 확인해 알리기만 하고 블록은 바꾸지 않는다 (CustomCrops·CraftEngine 블록 준비 뒤).
        plugin.getServer().getScheduler().runTask(plugin, this::inspectPlots);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::hintTick, 10L, 5L);
        // 청크가 다시 불려 오면 글자도 다시 만든다
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::updateSigns, 40L, 40L);
        startSync();
    }

    /** 밭 위의 주인 이름을 지금 상태에 맞춘다. */
    public void updateSigns() {
        signs.update(rules.plots(), owners);
    }

    private void startSync() {
        long period = 20L * rules.syncSeconds();
        syncTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::syncVisuals, period, period);
    }

    /**
     * 새 규칙으로 바꿀 수 있는지 확인한다. 이미 주인이 있는 농지를 없애거나 옮기면, 또 심어 둔 작물을 없애면 그 땅과 작물이 주인을
     * 잃으므로 거절한다.
     */
    public void check(FarmingRules next) {
        for (var plotId : owners.keySet()) {
            var before = rules.plot(plotId);
            if (before.isPresent() && !before.equals(next.plot(plotId))) {
                throw new IllegalArgumentException("주인이 있는 농지는 옮기거나 지울 수 없습니다 (먼저 /농지관리 회수): plots." + plotId);
            }
        }
        for (var record : crops.values()) {
            if (rules.crop(record.crop()).isPresent() && next.crop(record.crop()).isEmpty()) {
                throw new IllegalArgumentException("심어진 작물이 있어 지울 수 없습니다: crops." + record.crop());
            }
        }
    }

    /** {@link #check}를 통과한 규칙으로 바꾼다. 성장 시간은 심은 시각을 기준으로 다시 계산하므로 자라던 작물에도 바로 적용된다. */
    public void rules(FarmingRules next, Visuals visuals) {
        boolean period = next.syncSeconds() != rules.syncSeconds();
        this.rules = next;
        this.visuals = visuals;
        deeds.rules(next);
        reportedRefusals.clear();
        inspectPlots();
        if (period && syncTask != null) {
            syncTask.cancel();
            startSync();
        }
    }

    // ---------- 등급 캐시 (심기 허용 판정용. 수확 보상은 DB 등급을 쓴다) ----------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        loadGrade(event.getPlayer());
        loadProtection(event.getPlayer());
    }

    @EventHandler
    public void onGradeChanged(LicenseGradeChangedEvent event) {
        var player = event.license() == LicenseType.FARMING ? plugin.getServer().getPlayer(event.player()) : null;
        if (player != null) {
            loadGrade(player);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        grades.remove(event.getPlayer().getUniqueId());
        protectUnripe.remove(event.getPlayer().getUniqueId());
        hinted.remove(event.getPlayer().getUniqueId());
        if (hintImages != null) {
            hintImages.clear(event.getPlayer());
        }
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

    // ---------- 미성숙 작물 보호 개인 설정 (기본 켜짐) ----------

    public static final String PROTECT_KEY = "farming.protect-unripe";

    public boolean protectsUnripe(UUID player) {
        return protectUnripe.getOrDefault(player, true);
    }

    private void loadProtection(Player player) {
        var id = player.getUniqueId();
        tasks.run(id, connection -> settings.find(connection, id, PROTECT_KEY), value ->
                value.ifPresent(v -> protectUnripe.put(id, !v.equals("false"))), () -> { });
    }

    /** 저장에 성공한 뒤에만 바꾼다 (실패하면 이전 값이 유지되고 알린다). */
    public void setProtection(Player player, boolean on) {
        setProtection(player, on, () -> { });
    }

    /** {@code applied}는 저장·반영에 성공했을 때만 메인 스레드에서 부른다 (설정 메뉴 갱신용). */
    public void setProtection(Player player, boolean on, Runnable applied) {
        var id = player.getUniqueId();
        long now = clock.millis();
        tasks.run(id, connection -> {
            settings.save(connection, id, PROTECT_KEY, String.valueOf(on), now);
            return on;
        }, saved -> {
            protectUnripe.put(id, saved);
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                messages.send(online, saved ? "living.farming.protect-on" : "living.farming.protect-off");
            }
            applied.run();
        }, () -> {
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                messages.send(online, "living.farming.protect-save-failed");
            }
        });
    }

    // ---------- 심기 (FARMING-REQ-003·004) ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlant(CropPlantEvent event) {
        var player = event.getPlayer();
        var id = player.getUniqueId();
        var pos = pos(event.location());
        var crop = rules.crop(event.cropConfig().id());
        if (crop.isEmpty()) {
            refuse(event, player, messages.get("living.farming.plant-not-shk"));
            return;
        }
        var plot = rules.plotAt(pos.world(), pos.x(), pos.y(), pos.z());
        if (plot.isEmpty() || pos.y() != plot.get().y() + 1 || plot.get().waterColumn(pos.x(), pos.z())) {
            refuse(event, player, messages.get("living.farming.plant-outside-plot"));
            return;
        }
        var owner = owners.get(plot.get().id());
        if (owner == null || !owner.player().equals(id)) {
            refuse(event, player, messages.get("living.farming.plant-not-owner"));
            return;
        }
        if (!gate.accepting()) {
            refuse(event, player, Component.text(gate.refusal()));
            return;
        }
        if (tasks.busy(id)) {
            refuse(event, player, messages.get("common.busy"));
            return;
        }
        Integer grade = grades.get(id);
        if (grade == null) {
            loadGrade(player);
            refuse(event, player, messages.get("living.farming.plant-checking-license"));
            return;
        }
        if (!FarmingRules.canPlant(grade, crop.get())) {
            // 승급 직후일 수 있으므로 등급을 다시 읽는다.
            loadGrade(player);
            refuse(event, player, messages.get("living.farming.plant-low-grade", "grade", crop.get().grade()));
            return;
        }
        if (!LivingWorkEvent.start(player, kr.shkworld.shktown.core.vitals.Work.FARMING, "")) {
            event.setCancelled(true); // 능력치가 0이면 심지 않는다 (POL-089). 안내는 능력치 쪽이 띄운다
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlanted(CropPlantEvent event) {
        var player = event.getPlayer();
        var pos = pos(event.location());
        var plot = rules.plotAt(pos.world(), pos.x(), pos.y(), pos.z()).orElseThrow();
        // 씨앗 소모 방지 버프: 심는 순간 판정하고, 심은 기록이 저장된 뒤 씨앗을 돌려준다 (창작 모드는 씨앗이 줄지 않는다)
        boolean keepSeed = player.getGameMode() != org.bukkit.GameMode.CREATIVE && BuffMath.chance(
                work(player.getUniqueId()).value(WorkBuffs.Part.KEEP), ThreadLocalRandom.current());
        var record = new CropRecord(pos, plot.id(), player.getUniqueId(), event.cropConfig().id(), clock.millis(), keepSeed);
        crops.put(pos, record);
        visuals.play(player, location(pos).add(0.5, 0, 0.5), "plant");
        events.record(player, "farm_plant", record.crop());
        LivingWorkEvent.done(player, kr.shkworld.shktown.core.vitals.Work.FARMING, "");
        var seed = rules.crop(record.crop()).orElseThrow().seed();
        tasks.run(player, connection -> {
            storage.plant(connection, record);
            return true;
        }, ok -> {
            var online = keepSeed ? plugin.getServer().getPlayer(record.player()) : null;
            if (online != null) {
                CustomItems.give(online, CustomItems.create(seed, 1));
            }
        }, () -> {
            // 기록하지 못한 작물은 보상 근거가 없으므로 되돌린다: 작물 제거, 씨앗 반환 (farming.md 3.4).
            if (record.equals(crops.get(pos))) {
                crops.remove(pos);
                remove(pos);
            }
            var online = plugin.getServer().getPlayer(record.player());
            if (online != null) {
                CustomItems.give(online, CustomItems.create(seed, 1));
                online.sendActionBar(messages.get("living.farming.plant-record-failed"));
            }
        });
    }

    private static void refuse(CropPlantEvent event, Player player, Component message) {
        event.setCancelled(true);
        player.sendActionBar(message);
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
                deny(event, player, messages.get("living.farming.harvest-not-owner"));
            } else {
                player.sendActionBar(messages.get("living.farming.harvest-unrecorded-cleared"));
            }
            return;
        }
        if (!record.player().equals(id)) {
            deny(event, player, messages.get("living.farming.harvest-other-player"));
            return;
        }
        if (!gate.accepting()) {
            deny(event, player, Component.text(gate.refusal()));
            return;
        }
        if (tasks.busy(id)) {
            deny(event, player, messages.get("common.busy"));
            return;
        }
        unripeBreaks.remove(pos);
        var crop = timedCrop(record.crop());
        if (crop.isEmpty()) {
            deny(event, player, messages.get("living.farming.harvest-unknown-crop"));
            return;
        }
        long now = clock.millis();
        if (!FarmingRules.ripe(record.plantedAt(), now, crop.get())) {
            // 자라는 중인 본인 작물: 보호가 켜져 있으면 Shift+좌클릭으로만, 꺼져 있으면 그냥 보상 없이 부술 수 있다. 낫은 필요 없다.
            if (protectsUnripe(id) && !player.isSneaking()) {
                long left = FarmingRules.remainingSeconds(record.plantedAt(), now, crop.get());
                deny(event, player, messages.get("living.farming.harvest-protected", "time", format(left)));
            } else if (!CustomItems.canReceive(player, CustomItems.create(crop.get().seed(), 1))) {
                // S13: 돌려줄 씨앗을 받을 공간이 없으면 제거하지 않는다 (작물 유지).
                deny(event, player, messages.get("living.farming.no-space"));
            } else {
                unripeBreaks.add(pos);
            }
            return;
        }
        if (!rules.isSickle(CustomItems.id(player.getInventory().getItemInMainHand()))) {
            deny(event, player, messages.get("living.farming.harvest-needs-sickle"));
            return;
        }
        // S13 확정 정책: 수확물을 받을 공간이 없으면 수확을 취소한다 (작물·기록·경험치 유지). 수확량은 최대 4개(낫 추가 ×배수)로 검증한다.
        if (!CustomItems.canReceive(player, CustomItems.create(crop.get().item(), MAX_HARVEST))) {
            deny(event, player, messages.get("living.farming.no-space"));
            return;
        }
        if (!LivingWorkEvent.start(player, kr.shkworld.shktown.core.vitals.Work.FARMING,
                CustomItems.id(player.getInventory().getItemInMainHand()))) {
            event.setCancelled(true); // 능력치가 0이면 수확하지 않는다 (POL-089). 자라던 작물 정리는 작업이 아니라 막지 않는다
        }
    }

    /** 한 번 수확의 최대 수량: (1 + 낫 추가 1) × 배수 2 (FarmingRules.amount). */
    private static final int MAX_HARVEST = 4;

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
        readied.remove(pos);
        if (unripeBreaks.remove(pos)) {
            // 자라던 작물을 부순 것: 경험치·수확물 없이 기록만 지우고 씨앗 1개를 돌려준다 (캐시에서 이미 빼서 한 번만 돌려준다).
            // 심을 때 이미 돌려받은 작물은 다시 주지 않는다: 심고 부수기를 되풀이해 씨앗을 늘릴 수 없다.
            // 파티클은 수확 연출이라 내지 않는다.
            player.swingMainHand();
            events.record(player, "farm_remove", record.crop() + ":" + (clock.millis() - record.plantedAt()));
            if (!record.seedKept()) {
                CustomItems.give(player, CustomItems.create(rules.crop(record.crop()).orElseThrow().seed(), 1));
            }
            player.sendActionBar(messages.get(record.seedKept() ? "living.farming.unripe-removed-kept" : "living.farming.unripe-removed"));
            tasks.run(player, connection -> {
                storage.forget(connection, record);
                return true;
            }, done -> { }, () -> plugin.getLogger().warning("자라던 작물 기록을 지우지 못했습니다: player=" + record.player()
                    + ", crop=" + record.crop() + ", pos=" + record.pos()));
            return;
        }
        var crop = rules.crop(record.crop()).orElseThrow();
        String sickle = CustomItems.id(player.getInventory().getItemInMainHand());
        var location = event.location();
        // 작물 블록이 사라지는 이 틱에 팔 휘두름과 파티클을 낸다 (CropBreakEvent는 CustomCrops가 블록을 지우기 전에 불려 모델이 아직 있다).
        // 부서지는 소리는 CraftEngine 블록 설정(default:sound/crop의 block.crop.break)이 이미 내므로 여기서 또 내지 않는다 (소리 중복 방지).
        // 보상과는 무관한 연출이라 DB 저장을 기다리지 않는다.
        player.swingMainHand();
        visuals.play(player, location.clone().add(0.5, 0, 0.5), "harvest-" + crop.id(), "harvest");
        int xp = work(record.player()).experience(crop.xp());
        tasks.run(player, connection -> storage.harvest(connection, record, xp), harvest -> {
            var online = plugin.getServer().getPlayer(record.player());
            var progress = harvest.map(FarmingStorage.Harvest::progress);
            if (progress.isEmpty()) {
                if (online != null) {
                    online.sendActionBar(messages.get("living.farming.harvest-already"));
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
            // 추가 획득 버프는 낫 확률에, 2배 획득 버프는 등급 확률에 더해 판정한다 (core/buffs.md). 한도 칸은 성공 여부와 관계없이 칸마다 차감한다.
            var playerId = online.getUniqueId();
            int amount = rules.amount(grade, sickle, work(playerId), ThreadLocalRandom.current());
            buffs.spendUse(playerId, BuffEffect.EXTRA_FARM);
            int dropped = CustomItems.give(online, CustomItems.create(crop.item(), amount));
            if (dropped > 0) {
                plugin.getLogger().warning("농사 수확물 지급 중 공간 부족 (초과분 드롭): player=" + record.player() + ", dropped=" + dropped);
            }
            // 도감: 수확 1회가 곧 성공이다 (자라던 작물을 부순 것은 수확이 아니라 세지 않는다)
            dex.record(playerId, kr.shkworld.shktown.persistence.living.DexContent.FARMING, true,
                    java.util.Map.of(crop.item(), amount));
            int granted = harvest.get().granted(); // 승급 기준에 닿아 0이면 획득 표시를 하지 않는다
            events.record(online, "farm_harvest", record.crop() + ":" + (clock.millis() - record.plantedAt()) + ":"
                    + TimeSettings.millis("farming", crop.seconds() * 1000L) + ":" + granted);
            if (granted > 0) {
                plugin.getServer().getPluginManager().callEvent(
                        new LifeExperienceGainedEvent(online.getUniqueId(), LicenseType.FARMING, granted));
            }
            LivingWorkEvent.done(online, kr.shkworld.shktown.core.vitals.Work.FARMING, sickle);
        }, () -> {
            var online = plugin.getServer().getPlayer(record.player());
            if (online != null) {
                online.sendActionBar(messages.get("living.farming.harvest-save-failed"));
            }
        });
    }

    private WorkBuffs work(UUID player) {
        return WorkBuffs.of(buffs, player, LicenseType.FARMING);
    }

    private static void deny(CropBreakEvent event, Player player, Component message) {
        event.setCancelled(true);
        player.sendActionBar(message);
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
            messages.send(player, "living.farming.deed-not-yours");
            return;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        if (tasks.busy(id)) {
            messages.send(player, "common.busy");
            return;
        }
        var block = event.getClickedBlock();
        var plot = rules.plotAtColumn(block.getWorld().getName(), block.getX(), block.getZ());
        if (plot.isEmpty()) {
            messages.send(player, "living.farming.deed-outside-plot");
            return;
        }
        if (owners.containsKey(plot.get().id())) {
            messages.send(player, "living.farming.deed-plot-taken");
            return;
        }
        int slot = deed.get().slot();
        if (ownedSlot(id, slot).isPresent()) {
            messages.send(player, "living.farming.deed-slot-used", "slot", slot);
            return;
        }
        var rule = rules.deeds().get(slot);
        String plotId = plot.get().id();
        // 서류와 소유 기록을 쓰기 전에 바닥을 확인한다. 흙·화분·가운데 물이 아닌 칸이 있으면 아무것도 바꾸지 않는다.
        var blocked = PlotGround.blocked(block.getWorld(), plot.get(), rules);
        if (!blocked.isEmpty()) {
            messages.send(player, "living.farming.deed-plot-blocked");
            if (!blocked.equals(reportedRefusals.put(plotId, blocked))) {
                plugin.getLogger().warning("농지 " + plotId + " 등록을 거절했습니다. 바닥이 흙·화분이 아닌 칸: "
                        + PlotGround.describe(blocked) + ". 맵을 고치거나 farming.yml pot-soil에 블록을 추가하세요.");
            }
            return;
        }
        tasks.run(player, connection -> storage.claim(connection, plotId, id, slot, rule.grade(), clock.millis()),
                result -> {
                    if (result == FarmingStorage.Claim.CLAIMED) {
                        owners.put(plotId, new Owner(id, slot));
                        updateSigns();
                    }
                    var online = plugin.getServer().getPlayer(id);
                    if (online == null) {
                        if (result == FarmingStorage.Claim.CLAIMED) {
                            prepareGround(plotId);
                        }
                        return;
                    }
                    switch (result) {
                        case CLAIMED -> {
                            // 등록이 끝난 뒤에만 서류를 쓴다. 실패하면 서류는 그대로 (개발자 결정: 사용 실패 시 유지).
                            if (!deeds.takeOne(online, slot)) {
                                plugin.getLogger().warning("농지 등록 후 서류를 찾지 못함: player=" + id + ", plot=" + plotId);
                            }
                            online.saveData();
                            messages.send(online, "living.farming.plot-claimed");
                            prepareGround(plotId);
                        }
                        case NO_LICENSE -> messages.send(online, "living.farming.license-required");
                        case LOW_GRADE -> messages.send(online, "living.farming.deed-use-grade", "grade", rule.grade());
                        case PLOT_TAKEN -> messages.send(online, "living.farming.deed-plot-taken");
                        case SLOT_USED -> messages.send(online, "living.farming.deed-slot-used", "slot", slot);
                    }
                }, () -> {
                    var online = plugin.getServer().getPlayer(id);
                    if (online != null) {
                        messages.send(online, "living.farming.claim-failed");
                    }
                });
    }

    public Optional<String> ownedSlot(UUID player, int slot) {
        return owners.entrySet().stream().filter(e -> e.getValue().player().equals(player) && e.getValue().slot() == slot)
                .map(Map.Entry::getKey).findFirst();
    }

    // ---------- 농사 구역 보호 (FARMING-REQ-007, DEC-002) ----------

    /** 성장 시간(seconds)에 시간 배율을 곱한 작물. 익음·남은 시간·외형 단계 판정은 이 값을 쓴다. */
    private java.util.Optional<FarmingRules.Crop> timedCrop(String id) {
        return rules.crop(id).map(crop -> new FarmingRules.Crop(crop.id(), crop.seed(), crop.item(), crop.grade(),
                TimeSettings.seconds("farming", crop.seconds()), crop.xp()));
    }

    private boolean inZone(Block block) {
        return rules.inZone(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    /** 이 플레이어가 이 블록을 바꿀 수 있는가: 운영진 우회 또는 그 블록이 본인 밭 안. 가운데 물 칸은 밭 주인도 바꾸지 못한다. */
    private boolean mayEdit(Player player, Block block) {
        if (player.hasPermission(BYPASS)) {
            return true;
        }
        var plot = rules.plotAt(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        var owner = plot.map(p -> owners.get(p.id())).orElse(null);
        return owner != null && owner.player().equals(player.getUniqueId()) && !isPlotWater(block);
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
            player.sendActionBar(messages.get("living.farming.zone-protected"));
            return;
        }
        // 작물이 있는 경작지를 부수면 작물이 떨어져 재배 기록과 어긋난다.
        var above = pos(block.getLocation().add(0, 1, 0));
        if (crops.containsKey(above) && !player.hasPermission(BYPASS)) {
            event.setCancelled(true);
            player.sendActionBar(messages.get("living.farming.harvest-first"));
            return;
        }
        // 화분은 밭의 바닥이다. 주인이 부수면 그 칸은 자동으로 돌아오지 않고 화분 아이템이 나온다.
        if (rules.plotAt(block.getWorld().getName(), block.getX(), block.getY(), block.getZ())
                .filter(plot -> block.getY() == plot.y()).isPresent()
                && CraftEngineBlocks.isCustomBlock(block) && !player.hasPermission(BYPASS)) {
            event.setCancelled(true);
            player.sendActionBar(messages.get("living.farming.zone-protected"));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (inZone(event.getBlock()) && !mayEdit(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("living.farming.zone-protected"));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        protectFromBucket(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        protectFromBucket(event);
    }

    /** 농사 구역에서는 양동이로 퍼 가거나 부을 수 없다. 농사에 양동이가 필요 없으므로 밭 주인도 막는다 (운영진 우회만 허용). */
    private void protectFromBucket(PlayerBucketEvent event) {
        if (inZone(event.getBlock()) && !event.getPlayer().hasPermission(BYPASS)) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("living.farming.zone-protected"));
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
        if (SignEdits.restyles(event) && !mayEditSign(event.getPlayer(), block)) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("living.farming.zone-protected"));
            return;
        }
        var item = event.getItem();
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && item != null && Tag.ITEMS_HOES.isTagged(item.getType())
                && !mayEdit(event.getPlayer(), block)) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("living.farming.till-not-owner"));
        }
    }

    /** 구역 안 표지판은 밭 주인이 본인 밭의 것만 고친다. 월드 보호(WorldBuildGuard)는 농사 구역을 여기에 맡긴다. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSignOpen(PlayerOpenSignEvent event) {
        var block = event.getSign().getBlock();
        if (SignEdits.opensEditor(event) && inZone(block) && !mayEditSign(event.getPlayer(), block)) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("living.farming.zone-protected"));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        if (inZone(event.getBlock()) && !mayEditSign(event.getPlayer(), event.getBlock())) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(messages.get("living.farming.zone-protected"));
        }
    }

    /** 표지판 글은 맵 안내이므로 월드 보호 예외인 운영진도 고칠 수 있다 (POL-124). */
    private boolean mayEditSign(Player player, Block block) {
        return player.hasPermission(WorldBuildGuard.BYPASS) || mayEdit(player, block);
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
        if (inZone(event.getToBlock()) && !inZone(event.getBlock()) || isPlotWater(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    /** 밭 가운데 물 칸인가. 이 물은 옆이나 아래로 흐르지 않는다 (아래가 비어 있어도 새지 않게). */
    private boolean isPlotWater(Block block) {
        return rules.plotAt(block.getWorld().getName(), block.getX(), block.getY(), block.getZ())
                .filter(plot -> block.getY() == plot.y() && plot.waterColumn(block.getX(), block.getZ())).isPresent();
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

    // ---------- 시선 안내 (공통 시선 힌트: 상호작용 대상을 보면 액션바에 행동을 안내하고, 벗어나면 지운다) ----------

    /** 진행 이미지 단계 수 (node_progress_0~16, 자원 노드 진행 표시와 같은 이미지). */
    private static final int PROGRESS_STAGES = 17;

    private final Set<UUID> hinted = new HashSet<>();
    private HintDisplay hintImages;
    private final PlotSigns signs;
    private kr.shkworld.shktown.core.common.Preferences preferences = kr.shkworld.shktown.core.common.Preferences.DEFAULTS;
    /** 버프 값을 읽는 창구 (COOK-REQ-040~041). 능력치 기능이 꺼졌으면 NONE. 판정하는 순간 읽는다. */
    private kr.shkworld.shktown.core.vitals.BuffLookup buffs = kr.shkworld.shktown.core.vitals.BuffLookup.NONE;

    /** 버프 연동. 지정하지 않으면 버프 없음. */
    public void buffs(kr.shkworld.shktown.core.vitals.BuffLookup buffs) {
        this.buffs = buffs == null ? kr.shkworld.shktown.core.vitals.BuffLookup.NONE : buffs;
    }

    /** 개인 설정(힌트)을 읽을 곳. 지정하지 않으면 기본값(켜짐). */
    public void preferences(kr.shkworld.shktown.core.common.Preferences preferences) {
        this.preferences = preferences;
    }

    private kr.shkworld.shktown.service.living.DexRecorder dex = kr.shkworld.shktown.service.living.DexRecorder.NONE;

    /** 생활 도감 기록 창구 (core/life-dex.md). 지정하지 않으면 기록하지 않는다. */
    public void dex(kr.shkworld.shktown.service.living.DexRecorder dex) {
        this.dex = dex == null ? kr.shkworld.shktown.service.living.DexRecorder.NONE : dex;
    }

    private kr.shkworld.shktown.service.alpha.PlayEvents events = kr.shkworld.shktown.service.alpha.PlayEvents.NONE;

    /**
     * 알파 플레이 이벤트 (alpha-data.md): {@code farm_plant}(작물 ID), {@code farm_harvest}(
     * {@code <작물>:<심고 나서 지난 ms>:<성장 시간 ms(시간 배율 적용)>:<경험치>}), {@code farm_remove}({@code <작물>:<심고 나서 지난 ms>},
     * 자라던 작물을 부숨). 직접 일한 시간은 심기·수확 순간뿐이고 나머지가 성장 대기라, 수확 시각 - 성장 시간이 "익은 뒤 방치"다.
     */
    public void playEvents(kr.shkworld.shktown.service.alpha.PlayEvents events) {
        this.events = events == null ? kr.shkworld.shktown.service.alpha.PlayEvents.NONE : events;
    }

    /** model이 있으면 이미지(+ caption), 없으면 text를 액션바에 보여 준다. */
    private record Hint(Component text, String model, Location at, Component caption) {}

    private void hintTick() {
        if (hintImages == null) {
            hintImages = new HintDisplay(plugin);
        }
        for (var player : plugin.getServer().getOnlinePlayers()) {
            var id = player.getUniqueId();
            var hint = hintFor(player);
            if (hint != null) {
                if (hint.model() != null) {
                    hintImages.show(player, hint.at(), hint.model());
                    if (hint.caption() != null) {
                        hintImages.caption(player, hint.at(), hint.caption(), visuals.captionStyle());
                    } else {
                        hintImages.clearCaption(id);
                    }
                } else {
                    hinted.add(id);
                    hintImages.clear(player);
                    player.sendActionBar(hint.text());
                }
            } else {
                hintImages.clear(player);
                if (hinted.remove(id)) {
                    player.sendActionBar(Component.empty());
                }
            }
        }
    }

    private Hint hintFor(Player player) {
        if (player.isDead() || !grades.containsKey(player.getUniqueId())
                || !preferences.enabled(player.getUniqueId(), kr.shkworld.shktown.core.common.Preference.HINTS)) {
            return null;
        }
        var hit = player.rayTraceBlocks(5.0);
        if (hit == null || hit.getHitBlock() == null) {
            return null;
        }
        var block = hit.getHitBlock();
        var plot = rules.plotAtColumn(block.getWorld().getName(), block.getX(), block.getZ());
        if (plot.isEmpty() || (block.getY() != plot.get().y() && block.getY() != plot.get().y() + 1)) {
            return null;
        }
        var owner = owners.get(plot.get().id());
        if (owner == null || !owner.player().equals(player.getUniqueId())) {
            return null;
        }
        var cropPos = new Pos(plot.get().world(), block.getX(), plot.get().y() + 1, block.getZ());
        var above = new Location(block.getWorld(), block.getX() + 0.5, plot.get().y() + 2.2, block.getZ() + 0.5);
        var record = crops.get(cropPos);
        // 힌트는 들고 있는 아이템과 무관하다. 빈 농지에는 힌트가 없다 (씨앗 우클릭 심기). 수확 조건은 실제 행동 때 검사한다.
        if (record == null) {
            return null;
        }
        var crop = timedCrop(record.crop());
        if (crop.isEmpty() || !record.player().equals(player.getUniqueId())) {
            return null;
        }
        long left = FarmingRules.remainingSeconds(record.plantedAt(), clock.millis(), crop.get());
        if (left <= 0) {
            return new Hint(messages.get("living.farming.hint-harvest"), visuals.hintModel(), above, null);
        }
        long total = crop.get().seconds();
        int stage = (int) Math.min(PROGRESS_STAGES - 2, PROGRESS_STAGES * (total - left) / total);
        // 진행 이미지 바로 아래에 성장 시간만 작게 (60분 미만 mm:ss, 1시간 이상 h:mm:ss). 액션바에는 표시하지 않는다.
        var time = messages.get("living.farming.hint-growing", "time", ClockText.format(left));
        return new Hint(time, visuals.progressPrefix() == null ? null : visuals.progressPrefix() + stage, above, time);
    }

    /** 화분은 외형이다. 배치에 실패해도 등록과 서류 차감에는 영향을 주지 않는다. */
    private void prepareGround(String plotId) {
        try {
            var plot = rules.plot(plotId);
            var world = plot.map(p -> plugin.getServer().getWorld(p.world())).orElse(null);
            if (world != null) {
                PlotGround.prepare(world, plot.get(), rules);
            }
        } catch (RuntimeException | LinkageError error) {
            plugin.getLogger().log(Level.WARNING, "농지 화분 배치 실패: plot=" + plotId, error);
        }
    }

    /** 농지 바닥을 확인해 쓸 수 없는 칸을 콘솔에 알린다. 블록은 바꾸지 않는다. 밭이 많아도 멈추지 않게 청크는 비동기로 불러온다. */
    private void inspectPlots() {
        for (var plot : rules.plots()) {
            var world = plugin.getServer().getWorld(plot.world());
            if (world == null) {
                continue;
            }
            PlotGround.load(world, plot).thenRun(() -> inspect(world, plot));
        }
    }

    private void inspect(World world, FarmingRules.Plot plot) {
        if (owners.containsKey(plot.id())) {
            var cells = PlotGround.unplantable(world, plot);
            if (!cells.isEmpty()) {
                plugin.getLogger().warning("주인이 있는 농지 " + plot.id() + "에 심을 수 없는 칸이 있습니다: "
                        + PlotGround.describe(cells) + ". 블록은 바꾸지 않았습니다.");
            }
            return;
        }
        var cells = PlotGround.blocked(world, plot, rules);
        if (!cells.isEmpty()) {
            plugin.getLogger().warning("농지 " + plot.id() + "은(는) 등록할 수 없습니다. 바닥이 흙·화분이 아닌 칸: "
                    + PlotGround.describe(cells) + ". 블록은 바꾸지 않았습니다.");
        }
    }

    /** 불러온 청크의 작물만, 외형 단계가 Core 기준보다 늦으면 따라가게 한다 (앞서는 일은 없다: CustomCrops 자체 성장 꺼짐). */
    public void syncVisuals() {
        var api = BukkitCustomCropsPlugin.getInstance();
        long now = clock.millis();
        for (var record : crops.values()) {
            var world = plugin.getServer().getWorld(record.pos().world());
            if (world == null || !world.isChunkLoaded(record.pos().x() >> 4, record.pos().z() >> 4)) {
                continue;
            }
            var crop = timedCrop(record.crop());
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
            if (FarmingRules.remainingSeconds(record.plantedAt(), now, crop.get()) == 0 && readied.add(record.pos())) {
                var owner = plugin.getServer().getPlayer(record.player());
                if (owner != null) {
                    visuals.play(owner, location(record.pos()).add(0.5, 0, 0.5), "ready");
                }
            }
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

    /** 그 칸의 작물 데이터와 작물 블록을 지운다. 작물 데이터가 없거나 블록이 그 작물이 아니면(장식·건축 블록) 블록은 남긴다. */
    public void remove(Pos pos) {
        readied.remove(pos);
        var world = plugin.getServer().getWorld(pos.world());
        var ccWorld = world == null ? null
                : BukkitCustomCropsPlugin.getInstance().getWorldManager().getWorld(world).orElse(null);
        if (ccWorld == null) {
            return;
        }
        var pos3 = new Pos3(pos.x(), pos.y(), pos.z());
        var state = ccWorld.getBlockState(pos3).orElse(null);
        if (state == null || !(state.type() instanceof CropBlock cropBlock)) {
            return;
        }
        var config = cropBlock.config(state);
        ccWorld.removeBlockState(pos3);
        var block = world.getBlockAt(pos.x(), pos.y(), pos.z());
        if (config != null && CraftEngineBlocks.isCustomBlock(block) && config.stageIDs().contains(PlotGround.id(block))) {
            CraftEngineBlocks.remove(block);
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
