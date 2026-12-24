package kr.shkworld.shktown.listener.living;

import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.core.living.fishing.FishingRules;
import kr.shkworld.shktown.core.living.fishing.Stacks;
import kr.shkworld.shktown.service.living.FloatMode;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.momirealms.customfishing.api.event.FishingEffectApplyEvent;
import net.momirealms.customfishing.api.event.FishingResultEvent;
import net.momirealms.customfishing.api.event.RodCastEvent;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

/**
 * 낚시 흐름 (fishing.md 3.2, DEC-001). CustomFishing은 던지기·대기·미니게임을, Core는 시작 허용·낚시찌·보상·경험치를 맡는다.
 *
 * <ul>
 *   <li>{@link RodCastEvent}: 드레인·처리 중·낚싯대·라이선스 확인. 통과하면 세션(등급, 낚시찌 사용 모드)을 만든다.</li>
 *   <li>{@link FishingEffectApplyEvent} FISHING 단계 (찌가 물에 들어가 대기가 시작될 때): 등급별 대기 보정, 낚시찌 1개 소모.
 *       CustomFishing은 이 이벤트 직후 같은 효과 객체로 대기시간을 정한다 (2.3.28 바이트코드 확인).</li>
 *   <li>{@link FishingResultEvent}: SUCCESS는 항상 취소해 CustomFishing 지급을 막고, 세션을 꺼내(1회) 경험치 저장 후 지급한다.</li>
 * </ul>
 * 모든 상태는 메인 스레드에서만 다룬다.
 */
public final class FishingListener implements Listener {
    private final JavaPlugin plugin;
    /** 다시 읽기(/shktown reload fishing)로 바뀐다. */
    private volatile FishingRules rules;
    private final LifeLicenseRepository licenses;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final FloatMode floatMode;
    private final Messages messages;
    /** 성공 연출 효과음 (A안, fishing.yml catch.sound). 비어 있으면 소리 없이 제목만 보여 준다. */
    private String catchSound;
    /** 도감 기록. 테이블을 만들지 못했으면 null (낚시는 그대로 한다). */
    private final kr.shkworld.shktown.persistence.living.LifeRecords records;
    private static final kr.shkworld.shktown.persistence.living.DexContent DEX = kr.shkworld.shktown.persistence.living.DexContent.FISHING;
    private final Map<UUID, Session> sessions = new HashMap<>();
    /** 낚시 등급 캐시 (대기시간용). 확률 판정은 보상 시점의 DB 등급을 쓴다. 라이선스 없음은 캐시하지 않는다. */
    private final Map<UUID, Integer> grades = new HashMap<>();
    private final Set<UUID> loading = new HashSet<>();
    /** DB에서 확인한 결과 낚시 라이센스가 없는 플레이어 (확인 중과 구분한다, CORE-08). */
    private final Set<UUID> unlicensed = new HashSet<>();
    private final Set<String> missingItems = new HashSet<>();

    /** 한 번의 던지기. hook은 FISHING 단계에서 처음 본 찌 엔티티로 고정한다. */
    private static final class Session {
        final int grade;
        final boolean wantsFloat;
        final String rod;
        UUID hook;
        boolean floatChecked;
        boolean floatUsed;

        Session(int grade, boolean wantsFloat, String rod) {
            this.grade = grade;
            this.wantsFloat = wantsFloat;
            this.rod = rod;
        }
    }

    private kr.shkworld.shktown.core.common.Preferences preferences = kr.shkworld.shktown.core.common.Preferences.DEFAULTS;
    /** 버프 값을 읽는 창구 (COOK-REQ-040~041). 능력치 기능이 꺼졌으면 NONE. 판정하는 순간 읽는다. */
    private kr.shkworld.shktown.core.vitals.BuffLookup buffs = kr.shkworld.shktown.core.vitals.BuffLookup.NONE;

    /** 버프 연동. 지정하지 않으면 버프 없음. */
    public void buffs(kr.shkworld.shktown.core.vitals.BuffLookup buffs) {
        this.buffs = buffs == null ? kr.shkworld.shktown.core.vitals.BuffLookup.NONE : buffs;
    }

    /** 대기·보상은 판정하는 순간의 규칙을 쓴다. 이미 던진 낚시에도 바로 적용된다. */
    public void rules(FishingRules rules, String catchSound) {
        this.rules = rules;
        this.catchSound = catchSound;
    }

    /** 개인 설정(효과음)을 읽을 곳. 지정하지 않으면 기본값(켜짐). */
    public void preferences(kr.shkworld.shktown.core.common.Preferences preferences) {
        this.preferences = preferences;
    }

    public FishingListener(JavaPlugin plugin, FishingRules rules, LifeLicenseRepository licenses, PlayerTasks tasks,
                    ServiceGate gate, Messages messages, String catchSound,
                    kr.shkworld.shktown.persistence.living.LifeRecords records) {
        this.catchSound = catchSound;
        this.records = records;
        this.plugin = plugin;
        this.rules = rules;
        this.licenses = licenses;
        this.tasks = tasks;
        this.gate = gate;
        this.floatMode = new FloatMode(plugin);
        this.messages = messages;
    }

    public void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getOnlinePlayers().forEach(player -> loadGrade(player, false));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        loadGrade(event.getPlayer(), false);
    }

    @EventHandler
    public void onGradeChanged(LicenseGradeChangedEvent event) {
        var player = event.license() == LicenseType.FISHING ? plugin.getServer().getPlayer(event.player()) : null;
        if (player != null) {
            grades.remove(event.player());
            loadGrade(player, false);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        // CustomFishing은 퇴장 시 훅을 지우고 결과 이벤트를 보내지 않는다. 이미 쓴 낚시찌는 돌려주지 않는다 (POL-030, RISK-001).
        var id = event.getPlayer().getUniqueId();
        sessions.remove(id);
        grades.remove(id);
        unlicensed.remove(id);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCast(RodCastEvent event) {
        var player = event.getPlayer();
        var id = player.getUniqueId();
        if (!gate.accepting()) {
            refuse(event, Component.text(gate.refusal()));
            return;
        }
        if (tasks.busy(id)) {
            refuse(event, messages.get("common.busy"));
            return;
        }
        var hand = event.getBukkitPlayerFishEvent().getHand();
        var rod = hand == null ? player.getInventory().getItemInMainHand() : player.getInventory().getItem(hand);
        if (!rules.rods().contains(CustomItems.id(rod))) {
            refuse(event, messages.get("living.fishing.rod-required"));
            return;
        }
        // S13 확정 정책: 시작 전에 공간이 없으면 낚시찌를 쓰기 전에(캐스팅 단계에서) 막는다. 기준은 빈 칸 1개 이상 (보상 종류는 미리 알 수 없다).
        if (java.util.Arrays.stream(player.getInventory().getStorageContents()).noneMatch(stack -> stack == null || stack.isEmpty())) {
            refuse(event, messages.get("living.fishing.no-space"));
            return;
        }
        var grade = grades.get(id);
        if (grade == null) {
            if (unlicensed.contains(id)) {
                // 이미 없다고 확인했다: "다시 던지라"가 아니라 취득 방법을 안내한다. 혹시 모를 변경에 대비해 다시 읽어 둔다.
                loadGrade(player, false);
                refuse(event, messages.get("living.job.how-to-get.tutorial", "job", "낚시"));
                return;
            }
            loadGrade(player, true);
            refuse(event, messages.get("living.fishing.checking-license"));
            return;
        }
        if (!LivingWorkEvent.start(player, kr.shkworld.shktown.core.vitals.Work.FISHING, CustomItems.id(rod))) {
            // 능력치가 0이면 던지지 않는다 (POL-089). 안내는 능력치 쪽이 띄운다
            event.setCancelled(true);
            event.getBukkitPlayerFishEvent().setCancelled(true);
            return;
        }
        sessions.put(id, new Session(grade, floatMode.enabled(rod), CustomItems.id(rod)));
    }

    @EventHandler
    public void onEffect(FishingEffectApplyEvent event) {
        if (event.getStage() != FishingEffectApplyEvent.Stage.FISHING) {
            return;
        }
        var hook = event.getHook();
        if (!(hook.getContext().holder() instanceof Player player)) {
            return;
        }
        var session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        var hookId = hook.getHookEntity().getUniqueId();
        if (session.hook == null) {
            session.hook = hookId;
        } else if (!session.hook.equals(hookId)) {
            return;
        }
        var effect = event.getEffect();
        // 등급 가감과 대기 시간 감소 버프 (core/buffs.md): 미니게임이 뜨기까지의 대기만 줄이고 미니게임 제한 시간(gameTime)은
        // 건드리지 않는다. CustomFishing 2.3.28 VanillaMechanic은 대기를 max(100, 기본×배율 + 가산)틱으로 정한다.
        effect.waitTimeAdder(rules.waitAdder(session.grade, effect.waitTimeMultiplier(), effect.waitTimeAdder(),
                WorkBuffs.of(buffs, player.getUniqueId(), LicenseType.FISHING)));
        // 시간 배율은 버프 계산 뒤에 건다: 대기(기본 + 등급 가감 − 버프)에만 곱하고 미니게임 제한 시간은 건드리지 않는다. 대기는 CustomFishing config의
        // final-min-wait-time 밑으로는 내려가지 않는다.
        double scale = TimeSettings.factor("fishing");
        if (scale != 1.0) {
            effect.waitTimeMultiplier(effect.waitTimeMultiplier() * scale);
            effect.waitTimeAdder(effect.waitTimeAdder() * scale);
        }
        if (session.wantsFloat && !session.floatChecked) {
            session.floatChecked = true;
            // CustomFishing 2.3.28은 이 이벤트를 메인 스레드 반복 작업(sync().runRepeating)에서 보낸다 (jar 확인).
            useFloat(player, session);
        }
    }

    /** 낚시 시작 시 낚시찌 1개 소모 (POL-030). 부족하면 일반 낚시로 진행한다. */
    private void useFloat(Player player, Session session) {
        var cost = new HashMap<String, Integer>();
        cost.put(rules.floatItem(), 1);
        if (!CustomItems.has(player, cost)) {
            player.sendActionBar(messages.get("living.fishing.float-missing"));
            return;
        }
        CustomItems.take(player, cost);
        player.saveData();
        session.floatUsed = true;
        player.sendActionBar(messages.get("living.fishing.float-used", "factor", rules.floatFactor()));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onResult(FishingResultEvent event) {
        boolean success = event.getResult() == FishingResultEvent.Result.SUCCESS;
        if (success) {
            // CustomFishing의 전리품 지급·액션을 항상 막는다. 보상은 Core만 준다 (DEC-001).
            event.setCancelled(true);
        }
        var player = event.getPlayer();
        var id = player.getUniqueId();
        var session = sessions.get(id);
        var hookId = event.getFishHook() == null ? null : event.getFishHook().getUniqueId();
        if (session == null || (session.hook != null && hookId != null && !session.hook.equals(hookId))) {
            if (success) {
                plugin.getLogger().warning("낚시 세션 없이 성공 결과가 왔습니다 (보상 없음): " + player.getName());
            }
            return;
        }
        // 세션은 결과마다 한 번만 꺼낸다: 같은 훅의 결과가 다시 와도 보상하지 않는다 (중복 지급 방지).
        sessions.remove(id);
        if (!success) {
            player.sendActionBar(messages.get(session.floatUsed ? "living.fishing.missed-float" : "living.fishing.missed"));
            if (records != null) {
                tasks.run(id, connection -> {
                    records.attempt(connection, id, DEX, false);
                    return null;
                }, ignored -> { }, () -> plugin.getLogger().warning("낚시 기록 저장 실패: " + id));
            }
            return;
        }
        reward(player, session.floatUsed, session.rod);
    }

    /** 경험치 저장(비동기)이 성공한 뒤에만 지급한다. 판정은 저장과 같은 시점의 DB 등급을 쓴다. */
    private void reward(Player player, boolean withFloat, String rod) {
        var id = player.getUniqueId();
        int requested = WorkBuffs.of(buffs, id, LicenseType.FISHING).experience(rules.experience());
        // 실제 적립량(현재 등급 승급 기준을 넘지 않는다)을 함께 읽는다. 라이센스가 없으면 빈 값
        record Saved(int granted, LifeLicenseRepository.Progress progress) {}
        tasks.run(player, connection -> {
            if (records != null) {
                // 도감 기록: 경험치와 같은 시점에 남긴다 (기록 실패가 보상을 막지 않도록 따로 잡는다)
                try {
                    records.attempt(connection, id, DEX, true);
                } catch (java.sql.SQLException e) {
                    plugin.getLogger().warning("낚시 기록 저장 실패: " + id + " " + e);
                }
            }
            int granted = licenses.grantExperience(connection, id, LicenseType.FISHING, requested);
            return granted < 0 ? Optional.<Saved>empty()
                    : licenses.findProgress(connection, id, LicenseType.FISHING).map(p -> new Saved(granted, p));
        }, saved -> {
            var progress = saved.map(Saved::progress);
            int xp = saved.map(Saved::granted).orElse(0);
            var target = plugin.getServer().getPlayer(id);
            if (progress.isEmpty()) {
                plugin.getLogger().warning("낚시 경험치 저장 실패(라이선스 없음): " + id);
                if (target != null) {
                    target.sendActionBar(messages.get("living.fishing.no-license-reward"));
                }
                return;
            }
            int grade = progress.get().grade();
            if (target == null) {
                // D6 (개발자 수용 2026-12-09): 경험치만 남고 아이템은 지급하지 않는다.
                plugin.getLogger().warning("낚시 보상 직전 접속 종료, 경험치만 저장하고 아이템은 지급하지 않음: " + id);
                return;
            }
            grades.put(id, grade);
            var rewards = rules.roll(grade, withFloat, WorkBuffs.of(buffs, id, LicenseType.FISHING),
                    ThreadLocalRandom.current());
            int given = 0;
            var caught = new java.util.HashMap<String, Integer>();
            for (var item : rewards) {
                if (give(target, item)) {
                    given++;
                    caught.merge(item.item(), item.amount(), Integer::sum);
                }
            }
            if (records != null && !caught.isEmpty()) {
                tasks.run(id, connection -> {
                    records.caught(connection, id, DEX, caught);
                    return null;
                }, ignored -> { }, () -> plugin.getLogger().warning("낚시 획득 기록 저장 실패: " + id + " " + caught));
            }
            // 성공 연출: CustomFishing 성공 액션은 결과 취소로 실행되지 않으므로 Core가 지급 직후 직접 보여 준다.
            // 반복 콘텐츠라 화면 가운데 타이틀 대신 액션바 한 줄 (공동 검수 반복 피드백 축소). 경험치 팝업이 뜨면 겹치므로 생략한다.
            if (xp <= 0 || !kr.shkworld.shktown.service.living.JobXpHud.shows(plugin, preferences, id)) {
                target.sendActionBar(xp > 0 ? messages.get("living.fishing.caught", "kinds", given, "xp", xp)
                        : messages.get("living.fishing.caught-no-xp", "kinds", given));
            }
            if (!catchSound.isBlank() && preferences.enabled(id, kr.shkworld.shktown.core.common.Preference.SFX)) {
                target.playSound(target.getLocation(), catchSound, 0.8f, 1.2f);
            }
            if (xp > 0) {
                plugin.getServer().getPluginManager().callEvent(new LifeExperienceGainedEvent(id, LicenseType.FISHING, xp));
            }
            LivingWorkEvent.done(target, kr.shkworld.shktown.core.vitals.Work.FISHING, rod);
        }, () -> {
            var target = plugin.getServer().getPlayer(id);
            if (target != null) {
                target.sendActionBar(messages.get("living.fishing.save-failed"));
            }
        });
    }

    private boolean give(Player player, FishingRules.Reward reward) {
        try {
            int maxStack = CustomItems.create(reward.item(), 1).getMaxStackSize();
            for (int part : Stacks.split(reward.amount(), maxStack)) {
                CustomItems.give(player, CustomItems.create(reward.item(), part));
            }
            return true;
        } catch (IllegalStateException error) {
            if (missingItems.add(reward.item())) {
                plugin.getLogger().log(Level.SEVERE, "등록되지 않은 낚시 보상 아이템을 건너뜁니다 (이후 같은 경고 생략): "
                        + reward.item());
            }
            return false;
        }
    }

    /** 인벤토리에서 빈 커서로 낚싯대를 우클릭하면 낚시찌 사용 모드를 전환한다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || event.getClick() != ClickType.RIGHT
                || (player.getGameMode() != GameMode.SURVIVAL && player.getGameMode() != GameMode.ADVENTURE)
                || event.getClickedInventory() != player.getInventory()
                || (event.getCursor() != null && !event.getCursor().isEmpty())) {
            return;
        }
        var rod = event.getCurrentItem();
        if (!rules.rods().contains(CustomItems.id(rod))) {
            return;
        }
        event.setCancelled(true);
        boolean on = floatMode.toggle(rod);
        event.setCurrentItem(rod);
        player.sendActionBar(on ? messages.get("living.fishing.float-on", "factor", rules.floatFactor())
                : messages.get("living.fishing.float-off"));
    }

    private void loadGrade(Player player, boolean notify) {
        var id = player.getUniqueId();
        if (!loading.add(id)) {
            return;
        }
        tasks.run(player, connection -> licenses.findProgress(connection, id, LicenseType.FISHING), progress -> {
            loading.remove(id);
            if (progress.isPresent()) {
                grades.put(id, progress.get().grade());
                unlicensed.remove(id);
            } else {
                grades.remove(id);
                unlicensed.add(id);
                if (notify && player.isOnline()) {
                    messages.send(player, "living.job.how-to-get.tutorial", "job", "낚시");
                }
            }
        }, () -> loading.remove(id));
    }

    private static void refuse(RodCastEvent event, Component message) {
        event.setCancelled(true);
        event.getBukkitPlayerFishEvent().setCancelled(true);
        event.getPlayer().sendActionBar(message);
    }

    public void close() {
        sessions.clear();
    }
}
