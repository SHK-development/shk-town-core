package kr.shkworld.shktown.listener.theft;

import kr.shkworld.shktown.config.location.LocationRefs;
import kr.shkworld.shktown.config.theft.TheftSettings;
import kr.shkworld.shktown.config.theft.TheftSiteList;
import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.theft.Facility;
import kr.shkworld.shktown.core.theft.Omen;
import kr.shkworld.shktown.core.theft.PendingRewards;
import kr.shkworld.shktown.core.theft.ReportCountdown;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.core.civil.PoliceAlertRecipients;
import kr.shkworld.shktown.core.civil.SystemCrimeGate;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import javax.sql.DataSource;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * 3급 자판기 절도 (절도 기획서 §3.라·마·카·타·파, 최초 적용 범위). 운영자가 등록한 블록만 절도 대상이다.
 *
 * <p>흐름: 낡은 락픽을 들고 우클릭 → 3초간 제자리(이동·피격 시 취소, 락픽 소모 없음) → 락픽 1개 소모, 등급별 성공률 판정 →
 * 성공하면 5분 개방, 흉조 15분, 신고 대기 60초. 개방된 자판기를 우클릭하면 미니게임 → 성공 시 공유 기회 1회 차감 후 실제
 * 절도 판정(성공·실패 모두 경험치) → 성공이면 7분 뒤 비닐봉지 지급. 다른 사람이 연 자판기에서 시도하면 즉시 흉조·신고.
 * 비닐봉지는 전당포에서 무료로 연다(D-015).
 *
 * <p>상태(개방·흉조·신고·대기 보상)는 메모리에만 둔다: 재시작이면 대기 보상은 기획서대로 소멸하고, 개방 중인 자판기는 닫힌다.
 * 미니게임·경찰 알림·공간 부족 재시도는 기획서 미정 항목의 임시안이다(theft.yml provisional).
 */
public final class VendingTheft implements Listener {
    private static final String SITES_FILE = "theft-sites.yml";

    private final JavaPlugin plugin;
    private final Messages messages;
    private final ServiceGate gate;
    private TheftSettings settings;
    private TheftSettings.Site vending;
    private final DataSource database;
    private final Supplier<ProfessionalProgressRepository> progress;
    private final PlayerTasks tasks;
    private final boolean enabled;

    /** 등록된 자판기: 블록 키 → 상태. */
    private final Map<String, Facility> sites = new LinkedHashMap<>();
    private LocationRefs refs;
    /** theft-sites.yml에 {ref: 지점 id}로 적힌 항목: 지점 id 목록(풀리지 않은 것 포함)과 풀린 블록 키 → id. 저장할 때 ref 그대로 되돌려 쓴다. */
    private List<String> siteRefs = List.of();
    private Map<String, String> siteRefKeys = Map.of();
    private final Map<UUID, Omen> omens = new HashMap<>();
    /** 범죄자·시설별 신고 대기. */
    private final Map<UUID, Map<String, ReportCountdown>> reports = new HashMap<>();
    private final PendingRewards rewards = new PendingRewards();
    private final Map<UUID, Picking> picking = new HashMap<>();
    private BukkitTask ticker;
    /** 버프 값을 읽는 창구 (COOK-REQ-043). 능력치 기능이 꺼졌으면 NONE. */
    private java.util.function.Predicate<Player> personFirst = player -> false;
    private BuffLookup buffs = BuffLookup.NONE;
    /** 알파 플레이 기록 (alpha-data.md): 락픽·미니게임·절도 판정 결과. */
    private PlayEvents events = PlayEvents.NONE;
    /**
     * 시스템 범죄 인원 조건 (CIVIL-REQ-029, POL-099 D-030). 경찰 기능이 꺼져 연결되지 않으면 출근 경찰이 0명인 것과 같아 막는다.
     */
    private SystemCrimeGate police = SystemCrimeGate.CLOSED;
    /** 신고를 받을 근무 중 경찰 (theft.md T-3). 경찰 기능이 꺼져 연결되지 않았으면 비어 있다. */
    private Supplier<? extends Collection<UUID>> policeOnDuty = Set::of;

    private record Picking(String site, Location start, BukkitTask task) {}

    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public VendingTheft(JavaPlugin plugin, Messages messages, ServiceGate gate, TheftSettings settings, DataSource database,
                        Supplier<ProfessionalProgressRepository> progress, boolean enabled,
                        kr.shkworld.shktown.service.audit.AdminAudit audit, LocationRefs refs) {
        this.audit = audit;
        this.refs = refs;
        this.plugin = plugin;
        this.messages = messages;
        this.gate = gate;
        this.settings = settings;
        this.vending = settings.vending();
        this.database = database;
        this.progress = progress;
        this.tasks = new PlayerTasks(plugin, database);
        this.enabled = enabled;
    }

    /** 알파 플레이 기록 창구를 연결한다 (alpha-data.md). */
    public void playEvents(PlayEvents events) {
        this.events = java.util.Objects.requireNonNull(events);
    }

    /** 경찰 인원 조건 연동. 지정하지 않거나 null이면 늘 막는다. */
    public void police(SystemCrimeGate police) {
        this.police = police == null ? SystemCrimeGate.CLOSED : police;
    }

    /** 신고를 받을 근무 중 경찰을 알려 주는 곳. 지정하지 않거나 null이면 권한 보유자에게만 간다. */
    public void policeOnDuty(Supplier<? extends Collection<UUID>> onDuty) {
        this.policeOnDuty = onDuty == null ? Set::of : onDuty;
    }

    /** 자판기 앞에 선 사람을 누른 우클릭이면 자판기는 반응하지 않는다 (프로필). */
    public void personFirst(java.util.function.Predicate<Player> personFirst) {
        this.personFirst = personFirst;
    }

    /** 버프 연동. 지정하지 않으면 버프 없음. */
    public void buffs(BuffLookup buffs) {
        this.buffs = buffs == null ? BuffLookup.NONE : buffs;
    }

    /** 다시 읽은 theft.yml과 자판기 위치(theft-sites.yml)로 바꾸는 일을 준비한다. 이미 열린 자판기는 그 회차의 시간·기회로 끝난다. */
    public Runnable prepareReload(TheftSettings settings, LocationRefs refs)
            throws IOException, org.bukkit.configuration.InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        var file = new File(plugin.getDataFolder(), SITES_FILE);
        if (file.exists()) {
            yaml.load(file);
        }
        return () -> {
            this.settings = settings;
            this.vending = settings.vending();
            this.refs = refs;
            loadSites(yaml);
        };
    }

    public void enable() {
        loadSites(YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), SITES_FILE)));
        var command = plugin.getCommand("shktheft");
        if (command != null) {
            command.setExecutor(this::command);
        }
        if (!enabled) {
            plugin.getLogger().info("[절도] theft.enabled=false라 자판기 절도를 끕니다 (관리 명령만 동작).");
            return;
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        ticker = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20, 20);
        plugin.getLogger().info("[절도] 자판기 " + sites.size() + "대로 시작합니다.");
    }

    // ---------------------------------------------------------------- 상호작용

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND
                || event.getClickedBlock() == null) {
            return;
        }
        String key = key(event.getClickedBlock());
        var site = sites.get(key);
        if (site == null || personFirst.test(event.getPlayer())) {
            return;
        }
        event.setCancelled(true);
        var player = event.getPlayer();
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        if (picking.containsKey(player.getUniqueId()) || tasks.busy(player.getUniqueId())) {
            return;
        }
        long now = System.currentTimeMillis();
        switch (site.state(now)) {
            case REGENERATING -> messages.show(player, Component.text(vending.regeneratingMessage()));
            case READY -> {
                if (!vending.lockpickItem().equals(CustomItems.id(player.getInventory().getItemInMainHand()))) {
                    messages.send(player, "theft.need-lockpick", "item", CustomItems.displayName(vending.lockpickItem()));
                    return;
                }
                withLicense(player, () -> {
                    // 시스템 범죄 인원 조건: 새로 털기 시작할 때만 본다. 이미 열린 자판기(OPEN)와 진행 중인 락픽은 인원이 줄어도 계속한다.
                    if (!police.canStart()) {
                        // 경찰 기능이 꺼져 연결되지 않았으면 인원 안내("0명 이상") 대신 일시 불가 안내를 쓴다.
                        messages.show(player, police == SystemCrimeGate.CLOSED
                                ? messages.get("theft.unavailable")
                                : messages.get("theft.police-short", "count", police.required()));
                        return;
                    }
                    startLockpick(player, key);
                });
            }
            case OPEN -> withLicense(player, () -> attempt(player, key));
        }
    }

    /** 절도 라이센스를 장착하고 요구 등급 이상이면 다음 단계로 (비동기 확인). */
    private void withLicense(Player player, Runnable next) {
        var repository = progress.get();
        if (repository == null) {
            messages.send(player, "theft.unavailable");
            return;
        }
        var id = player.getUniqueId();
        tasks.run(player, c -> repository.find(c, id, LicenseType.THEFT), found -> {
            if (!player.isOnline()) {
                return;
            }
            var license = found.filter(p -> p.owned() && p.active());
            if (license.isEmpty()) {
                messages.send(player, "theft.no-license");
            } else if (license.get().grade().number() > vending.requiredGrade().number()) {
                messages.send(player, "theft.grade-low", "grade", vending.requiredGrade().label());
            } else {
                grades.put(id, license.get().grade());
                next.run();
            }
        }, () -> messages.send(player, "theft.unavailable"));
    }

    /** 마지막으로 확인한 등급 (성공률 계산용). */
    private final Map<UUID, kr.shkworld.shktown.core.license.ProfessionalGrade> grades = new HashMap<>();

    private void startLockpick(Player player, String key) {
        var id = player.getUniqueId();
        player.sendActionBar(messages.get("theft.lockpicking"));
        var task = plugin.getServer().getScheduler().runTaskLater(plugin, () -> finishLockpick(player, key),
                work(id).ticks((int) Math.max(1, settings.lockpickMillis() / 50)));
        picking.put(id, new Picking(key, player.getLocation(), task));
    }

    private WorkBuffs work(UUID player) {
        return WorkBuffs.of(buffs, player, LicenseType.THEFT);
    }

    private void finishLockpick(Player player, String key) {
        var id = player.getUniqueId();
        if (picking.remove(id) == null || !player.isOnline()) {
            return;
        }
        var site = sites.get(key);
        long now = System.currentTimeMillis();
        if (site == null || !site.lockable(now)) {
            // 그 사이 다른 사람이 열었다: 락픽을 쓰지 않는다
            messages.send(player, "theft.already-open");
            return;
        }
        if (CustomItems.count(player, vending.lockpickItem()) < 1) {
            messages.send(player, "theft.need-lockpick", "item", CustomItems.displayName(vending.lockpickItem()));
            return;
        }
        // 성공·실패와 관계없이 판정이 끝나면 락픽 1개 소모
        CustomItems.take(player, new HashMap<>(Map.of(vending.lockpickItem(), 1)));
        player.saveData();
        var grade = grades.getOrDefault(id, kr.shkworld.shktown.core.license.ProfessionalGrade.GRADE_3);
        if (!settings.odds().roll(grade, work(id).value(WorkBuffs.Part.SUCCESS), ThreadLocalRandom.current())) {
            events.record(player, "theft", "lockpick_fail");
            messages.send(player, "theft.lockpick-failed");
            return;
        }
        site.open(id, now);
        events.record(player, "theft", "opened");
        crime(player, now);
        reports.computeIfAbsent(id, k -> new HashMap<>()).put(key, new ReportCountdown(vending.reportMillis(), now));
        plugin.getLogger().info("[절도] 자판기 개방: player=" + id + ", site=" + key);
        messages.send(player, "theft.opened", "chances", site.chancesLeft(now),
                "minutes", vending.timing().openMillis() / 60_000);
    }

    /** 흉조 부여·갱신 (긴 쪽 유지). 표시용으로 바닐라 Bad Omen I을 남은 시간만큼 준다. */
    private void crime(Player player, long now) {
        var omen = omens.computeIfAbsent(player.getUniqueId(), k -> new Omen());
        omen.apply(vending.omenMillis(), now);
        int ticks = (int) Math.min(Integer.MAX_VALUE, omen.remaining(now) / 50);
        player.addPotionEffect(new PotionEffect(PotionEffectType.BAD_OMEN, ticks, 0, false, false, true));
    }

    private void attempt(Player player, String key) {
        var site = sites.get(key);
        long now = System.currentTimeMillis();
        if (site == null || site.state(now) != Facility.State.OPEN) {
            return;
        }
        if (site.chancesLeft(now) <= 0) {
            messages.send(player, "theft.no-chances");
            return;
        }
        var id = player.getUniqueId();
        var own = reports.getOrDefault(id, Map.of()).get(key);
        if (own == null) {
            // 다른 사람이 연 자판기: 즉시 흉조·신고 (신고 유예 없음)
            crime(player, now);
            var countdown = new ReportCountdown(0, now);
            reports.computeIfAbsent(id, k -> new HashMap<>()).put(key, countdown);
            if (countdown.dueNow(now)) {
                report(player, key);
            }
        }
        new Minigame(player, key).open();
    }

    private void resolve(Player player, String key, boolean won) {
        var id = player.getUniqueId();
        long now = System.currentTimeMillis();
        var countdown = reports.getOrDefault(id, Map.of()).get(key);
        var random = ThreadLocalRandom.current();
        if (!won) {
            if (countdown != null) {
                countdown.reduce(vending.reduceOnFail());
            }
            events.record(player, "theft", "minigame_fail");
            messages.send(player, "theft.minigame-failed");
            return;
        }
        if (countdown != null) {
            boolean alreadyReported = countdown.reported();
            countdown.reduce(random.nextLong(vending.reduceMin(), vending.reduceMax() + 1));
            if (alreadyReported) {
                // [임시] 최초 신고 이후 추가 절도는 미니게임 성공 시점에 재신고 (기획서 §8: 정확한 시점 미정)
                report(player, key);
            }
        }
        var site = sites.get(key);
        if (site == null || !site.useChance(now)) {
            // 그 사이 기회가 소진됐다: 경험치·판정 없음 (신고시간 감소는 적용)
            messages.send(player, "theft.no-chances");
            return;
        }
        var grade = grades.getOrDefault(id, kr.shkworld.shktown.core.license.ProfessionalGrade.GRADE_3);
        var work = work(id);
        boolean stolen = settings.odds().roll(grade, work.value(WorkBuffs.Part.SUCCESS), random);
        events.record(player, "theft", stolen ? "stolen" : "steal_fail");
        grantXp(id, work.experience(stolen ? vending.xpSuccess() : vending.xpFailure()));
        if (stolen) {
            // 추가 획득(+1) 뒤 2배 획득을 판정한다. 성공했을 때만 판정하며 같은 보상의 수량만 늘린다 (core/buffs.md).
            int amount = work.doubled(vending.rewardAmount() + (work.extra(random) ? 1 : 0), random);
            long rewardDelay = TimeSettings.millis("theft-reward", vending.rewardDelayMillis());
            rewards.add(id, vending.rewardItem(), amount, now + rewardDelay);
            plugin.getLogger().info("[절도] 자판기 절도 성공: player=" + id + ", site=" + key);
            messages.send(player, "theft.stolen", "minutes", Math.max(1, (rewardDelay + 59_999) / 60_000));
        } else {
            messages.send(player, "theft.steal-failed");
        }
    }

    private void grantXp(UUID id, int xp) {
        var repository = progress.get();
        if (xp <= 0 || repository == null) {
            return;
        }
        tasks.run(id, c -> JdbcTransaction.run(c, tx -> repository.addExperience(tx, id, LicenseType.THEFT, xp)),
                ignored -> {}, () -> plugin.getLogger().warning("[절도] 경험치 기록 실패: player=" + id + ", xp=" + xp));
    }

    // ---------------------------------------------------------------- 매초

    private void tick() {
        long now = System.currentTimeMillis();
        for (var entry : new ArrayList<>(reports.entrySet())) {
            var player = plugin.getServer().getPlayer(entry.getKey());
            for (var site : entry.getValue().entrySet()) {
                if (site.getValue().dueNow(now) && player != null) {
                    report(player, site.getKey());
                }
            }
        }
        for (var id : rewards.players()) {
            var player = plugin.getServer().getPlayer(id);
            if (player == null) {
                rewards.voidAll(id);
                continue;
            }
            for (var reward : rewards.due(id, now)) {
                var stack = CustomItems.create(reward.item(), reward.amount());
                if (!CustomItems.canReceive(player, stack)) {
                    // [임시] 공간이 부족하면 지급을 미룬다 (기획서 §8 미정)
                    rewards.add(id, reward.item(), reward.amount(), now + settings.provisional().rewardRetryMillis());
                    messages.send(player, "theft.reward-no-space");
                    continue;
                }
                CustomItems.give(player, stack);
                player.saveData();
                plugin.getLogger().info("[절도] 보상 지급: player=" + id + ", item=" + reward.item());
                messages.send(player, "theft.reward", "item", CustomItems.displayName(reward.item()));
            }
        }
        // 닫힌 자판기의 신고 대기는 신고가 끝났거나 개방이 끝나면 정리한다 (신고 자체는 위에서 이미 처리)
        reports.values().removeIf(map -> {
            map.entrySet().removeIf(e -> e.getValue().reported() && sites.containsKey(e.getKey())
                    && sites.get(e.getKey()).state(now) != Facility.State.OPEN);
            return map.isEmpty();
        });
        omens.values().removeIf(omen -> !omen.active(now));
    }

    /**
     * 경찰 신고 (theft.md T-3): 지금 근무 중인 경찰 기관 소속원과 신고 권한 보유자에게 채팅으로 알린다 (경찰 전용 채팅 전). 위치는 시설 좌표.
     * 두 조건을 모두 만족해도 한 번만 보낸다. 받을 사람이 없어도 범죄는 신고된 것으로 진행한다.
     */
    private void report(Player criminal, String key) {
        var alert = messages.get("theft.police-alert", "crime", "자판기 절도", "location", key);
        var permission = settings.provisional().policeAlertPermission();
        var online = plugin.getServer().getOnlinePlayers().stream().collect(
                java.util.stream.Collectors.toMap(Player::getUniqueId, p -> p, (a, b) -> a, java.util.LinkedHashMap::new));
        var recipients = PoliceAlertRecipients.of(online.keySet(), policeOnDuty.get(),
                id -> online.get(id).hasPermission(permission));
        for (var id : recipients) {
            online.get(id).sendMessage(alert);
        }
        int sent = recipients.size();
        criminal.sendActionBar(messages.get("theft.reported"));
        plugin.getLogger().info("[절도] 경찰 신고: player=" + criminal.getUniqueId() + ", site=" + key + ", 수신 " + sent + "명");
    }

    // ---------------------------------------------------------------- 취소·소멸

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        var pick = picking.get(event.getPlayer().getUniqueId());
        if (pick != null && event.hasChangedPosition()
                && event.getTo().distanceSquared(pick.start()) > 0.09) {
            cancelPick(event.getPlayer(), true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            cancelPick(player, true);
        }
    }

    private void cancelPick(Player player, boolean tell) {
        var pick = picking.remove(player.getUniqueId());
        if (pick != null) {
            pick.task().cancel();
            if (tell) {
                player.sendActionBar(messages.get("theft.lockpick-cancelled"));
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        cancelPick(event.getPlayer(), false);
        voidRewards(id, "접속 종료");
        grades.remove(id);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        cancelPick(event.getPlayer(), false);
        voidRewards(event.getPlayer().getUniqueId(), "사망");
    }

    private int voidRewards(UUID id, String why) {
        int voided = rewards.voidAll(id);
        if (voided > 0) {
            plugin.getLogger().info("[절도] 대기 보상 소멸(" + why + "): player=" + id + ", " + voided + "건");
        }
        return voided;
    }

    /** 지금 흉조 상태인지 (절도 대상 주택 안에서 멈춘 흉조도 든다). 메인 스레드에서만. */
    public boolean omened(UUID player) {
        var omen = omens.get(player);
        return omen != null && omen.active(System.currentTimeMillis());
    }

    /** 체포: 흉조와 대기 보상을 없애고, 하던 절도를 그만두게 한다. 아직 하지 않은 신고도 취소한다 (CIVIL-REQ-032). */
    public void arrested(Player player) {
        var id = player.getUniqueId();
        cancelPick(player, false);
        voidRewards(id, "체포");
        reports.remove(id);
        omens.remove(id);
        player.removePotionEffect(PotionEffectType.BAD_OMEN);
    }

    /** 흉조를 표시용 Bad Omen으로 주므로 마을 습격(Raid Omen)으로 바뀌지 않게 막는다. */
    @EventHandler(ignoreCancelled = true)
    public void onRaidOmen(EntityPotionEffectEvent event) {
        if (event.getEntity() instanceof Player player && event.getNewEffect() != null
                && event.getNewEffect().getType().equals(PotionEffectType.RAID_OMEN)
                && omens.containsKey(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    // ---------------------------------------------------------------- 미니게임 [임시]

    /** 9칸 줄에서 움직이는 표시가 목표 칸에 있을 때 클릭하면 성공. 닫으면 시도하지 않은 것으로 본다(결과 없음). */
    private final class Minigame implements InventoryHolder {
        private final Player player;
        private final String key;
        private final Inventory inventory;
        private final int target = ThreadLocalRandom.current().nextInt(9);
        private int marker;
        private int direction = 1;
        private boolean done;
        private BukkitTask task;

        Minigame(Player player, String key) {
            this.player = player;
            this.key = key;
            this.inventory = plugin.getServer().createInventory(this, 9, messages.get("theft.minigame-title"));
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }

        void open() {
            draw();
            player.openInventory(inventory);
            // 제목은 띠 폭에 맞춰 짧게 두고 방법은 여기서 알린다 (QA L4-9)
            player.sendActionBar(messages.get("theft.minigame-howto"));
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
                if (marker + direction < 0 || marker + direction > 8) {
                    direction = -direction;
                }
                marker += direction;
                draw();
            }, settings.provisional().minigameStepTicks(), settings.provisional().minigameStepTicks());
        }

        private void draw() {
            for (int i = 0; i < 9; i++) {
                Material material = i == marker ? Material.LIME_STAINED_GLASS_PANE
                        : i == target ? Material.RED_STAINED_GLASS_PANE : Material.GRAY_STAINED_GLASS_PANE;
                var pane = new ItemStack(material);
                // 액션바를 놓친 사람도 칸에 마우스를 올리면 방법을 본다 (QA L4-9 L1 권고)
                pane.editMeta(meta -> meta.displayName(messages.get("theft.minigame-howto")
                        .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false)));
                inventory.setItem(i, pane);
            }
        }

        void click() {
            if (done) {
                return;
            }
            done = true;
            task.cancel();
            boolean won = marker == target;
            player.closeInventory();
            resolve(player, key, won);
        }

        void closed() {
            if (!done) {
                done = true;
                task.cancel();
            }
        }
    }

    @EventHandler
    public void onMinigameClick(InventoryClickEvent event) {
        if (event.getInventory().getHolder() instanceof Minigame game) {
            event.setCancelled(true);
            if (event.getClickedInventory() == game.getInventory()) {
                game.click();
            }
        }
    }

    @EventHandler
    public void onMinigameDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Minigame) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onMinigameClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Minigame game) {
            game.closed();
        }
    }

    // ---------------------------------------------------------------- 등록 (운영자) [임시: 위치 미정]

    private boolean command(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("shktown.theft.admin")) {
            sender.sendMessage(Component.text("권한이 없습니다.", NamedTextColor.RED));
            return true;
        }
        String sub = args.length == 0 ? "list" : args[0];
        switch (sub) {
            case "add", "remove" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("플레이어만 쓸 수 있습니다 (바라보는 블록을 등록).");
                    return true;
                }
                var block = player.getTargetBlockExact(5);
                if (block == null) {
                    sender.sendMessage("5칸 안의 블록을 바라보세요.");
                    return true;
                }
                String key = key(block);
                var ref = siteRefKeys.get(key);
                if (ref != null) {
                    sender.sendMessage("이 자판기는 theft-sites.yml에 지점 " + ref + "(locations.yml)로 적혀 있어 명령으로 "
                            + (sub.equals("add") ? "등록" : "해제") + "할 수 없습니다. 파일을 고친 뒤 /shktown reload theft 를 실행하세요.");
                    return true;
                }
                var request = audit.request(sender, "theft." + sub, args, 1);
                if (request == null) {
                    return true;
                }
                boolean before = sites.containsKey(key);
                if (sub.equals("add")) {
                    sites.putIfAbsent(key, newFacility(key));
                } else {
                    sites.remove(key);
                }
                saveSites();
                audit.recordAsync(request.done(null, key, "절도 자판기 " + (sub.equals("add") ? "등록" : "해제"),
                        before ? "등록됨" : "미등록", sites.containsKey(key) ? "등록됨" : "미등록"));
                sender.sendMessage("자판기 " + (sub.equals("add") ? "등록" : "해제") + ": " + key + " (전체 " + sites.size() + "대)");
            }
            case "void" -> {
                // [임시] 체포 연동 전: 운영진이 대기 보상을 소멸시킨다 (경찰 체포 시스템이 생기면 그쪽에서 호출)
                var target = args.length > 1 ? plugin.getServer().getPlayerExact(args[1]) : null;
                if (target == null) {
                    sender.sendMessage("/shktheft void <접속 중인 플레이어> <사유...>");
                    return true;
                }
                var request = audit.request(sender, "theft.void", args, 2);
                if (request == null) {
                    return true;
                }
                int voided = voidRewards(target.getUniqueId(), "체포");
                audit.recordAsync(request.done(target.getUniqueId(), target.getName(), "절도 대기 보상 소멸",
                        voided + "건", "0건"));
                sender.sendMessage(target.getName() + "의 대기 보상을 소멸했습니다.");
            }
            default -> {
                long now = System.currentTimeMillis();
                sender.sendMessage("자판기 " + sites.size() + "대:");
                sites.forEach((key, site) -> sender.sendMessage(" - " + key + " " + site.state(now)
                        + (site.state(now) == Facility.State.OPEN ? " 남은 기회 " + site.chancesLeft(now) : "")));
            }
        }
        return true;
    }

    /** 재생성 대기시간에 time.yml scale.vending-regen을 곱하는 자판기. */
    private Facility newFacility(String key) {
        return new Facility(key, () -> vending.timing(), () -> TimeSettings.millis("vending-regen", vending.timing().regenMillis()));
    }

    private static String key(Block block) {
        return block.getWorld().getName() + "," + block.getX() + "," + block.getY() + "," + block.getZ();
    }

    private void loadSites(YamlConfiguration yaml) {
        var list = TheftSiteList.parse(yaml.getList("vending", List.of()), refs);
        siteRefs = list.refs();
        siteRefKeys = list.refKeys();
        var before = Map.copyOf(sites);
        sites.clear();
        for (var key : list.keys()) {
            sites.put(key, before.containsKey(key) ? before.get(key) : newFacility(key));
        }
    }

    private void saveSites() {
        var yaml = new YamlConfiguration();
        yaml.set("vending", TheftSiteList.toFile(sites.keySet(), siteRefKeys, siteRefs));
        try {
            yaml.save(new File(plugin.getDataFolder(), SITES_FILE));
        } catch (IOException e) {
            plugin.getLogger().severe("[절도] " + SITES_FILE + " 저장 실패: " + e.getMessage());
        }
    }

    public void disable() {
        if (ticker != null) {
            ticker.cancel();
        }
        Objects.requireNonNull(picking).values().forEach(p -> p.task().cancel());
        picking.clear();
    }
}
