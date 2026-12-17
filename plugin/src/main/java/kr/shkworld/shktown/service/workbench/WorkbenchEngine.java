package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.config.cooking.ExtraCooking;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.common.QuickAccess;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.core.workbench.Blueprints;
import kr.shkworld.shktown.core.workbench.ClickCounter;
import kr.shkworld.shktown.core.workbench.CraftRoll;
import kr.shkworld.shktown.core.workbench.Production;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.QuickAccessStorage;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.persistence.living.DexContent;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.service.living.DexRecorder;
import net.milkbowl.vault.economy.Economy;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * 공통 작업대 생산 엔진 (S16, workbench.md). 레시피를 고르고 시작하면 화로처럼 주기마다 인벤토리에서 재료를 차감하고
 * 결과물을 지급한다. 화면({@link WorkbenchView})·재료 공급·결과 지급을 분리하고, 상태는 {@link #status}로 내보낸다.
 *
 * <p>작업대 이용 자격(라이선스 장착, 작업대 최소 등급)이 없으면 열지 않는다. 레시피 제작 자격은 따로 보며, 모자란 품목은
 * 잠금 표시로 보이고 생산할 수 없다. 즐겨찾기·최근 사용은 플레이어와 작업대 유형({@code stations} 항목)마다 DB에 보관한다.
 * 설치 위치와는 무관하다 (최근 사용은 생산을 실제로 시작할 때 기록).
 *
 * <p>정합성: 한 주기의 확인 → 이용료 → 차감 → 지급은 메인 스레드의 한 호출 안에서 끝난다. 그 사이 다른 클릭·명령이
 * 끼어들 수 없고, 화면은 아이템을 보관하지 않으므로 화면을 닫거나 접속을 끊어도 복제·유실 경로가 없다. 경험치(DB)와
 * 이용료 국고 기록만 비동기다 (실패해도 아이템은 이미 확정, 로그를 남긴다).
 */
public final class WorkbenchEngine {
    private final JavaPlugin plugin;
    private final WorkbenchConfig config;
    private final Map<String, ProfessionConfig> professions;
    private final DataSource database;
    private final ProfessionalProgressRepository progress;
    private final TreasuryStorage treasury;
    private final QuickAccessStorage quickStorage;
    private final Map<String, QuickAccess> quickCache = new ConcurrentHashMap<>();
    private final Object quickWrite = new Object();
    private final ServiceGate gate;
    private final Messages messages;
    private final BlueprintItems blueprints;
    private final Map<UUID, WorkbenchSession> sessions = new HashMap<>();
    private final Map<UUID, WorkbenchStatus> statuses = new ConcurrentHashMap<>();
    private final Map<UUID, WorkbenchMaterials> materials = new ConcurrentHashMap<>();
    private final Map<String, WorkbenchMaterials.Look> looks = new HashMap<>();
    private final AtomicInteger pending = new AtomicInteger();
    private BukkitTask ticker;
    /** 버프 값을 읽는 창구 (능력치 기능이 꺼졌으면 NONE). 판정하는 순간 읽는다 (COOK-REQ-042·044). */
    private BuffLookup buffs = BuffLookup.NONE;
    /** 알파 플레이 기록 (alpha-data.md): 생산 결과·멈춘 이유. 꺼져 있으면 NONE. */
    private volatile PlayEvents events = PlayEvents.NONE;
    /** 클릭 조리 중 재료 부족 등으로 클릭이 막힌 것을 이번 생산에서 이미 기록한 플레이어 (메인 스레드). 클릭마다 남기지 않는다. */
    private final java.util.Set<UUID> clickBlockNoted = new java.util.HashSet<>();
    /** 제작·가공·제련 파괴 방지 버프를 반영할지 (COOK-REQ-042 적용안이라 설정 스위치, 기본 꺼짐). */
    private boolean buffProtection;
    /** 요리 추가 획득 대상이면 추가 1회분 (COOK-REQ-044). 요리가 꺼졌으면 항상 비어 있다. */
    private Function<Recipe, Optional<ExtraCooking.Batch>> extraCooking = recipe -> Optional.empty();
    /** 생활 도감 기록 창구 (core/life-dex.md). 지정하지 않으면 기록하지 않는다. */
    private DexRecorder dex = DexRecorder.NONE;

    public void dex(DexRecorder dex) {
        this.dex = dex == null ? DexRecorder.NONE : dex;
    }

    public WorkbenchEngine(JavaPlugin plugin, WorkbenchConfig config, Map<String, ProfessionConfig> professions,
                           DataSource database, ProfessionalProgressRepository progress, TreasuryStorage treasury,
                           QuickAccessStorage quickStorage, ServiceGate gate, Messages messages) {
        this.plugin = plugin;
        this.config = config;
        this.professions = Map.copyOf(professions);
        this.database = database;
        this.progress = progress;
        this.treasury = treasury;
        this.quickStorage = quickStorage;
        this.gate = gate;
        this.messages = messages;
        this.blueprints = new BlueprintItems(messages);
    }

    /** 알파 플레이 기록 창구를 연결한다 (alpha-data.md). */
    public void playEvents(PlayEvents events) {
        this.events = java.util.Objects.requireNonNull(events);
    }

    /** 버프 연동 (COOK-REQ-042·044). 시작할 때 한 번 연결한다. */
    public void buffs(BuffLookup buffs, boolean buffProtection, Function<Recipe, Optional<ExtraCooking.Batch>> extraCooking) {
        this.buffs = buffs == null ? BuffLookup.NONE : buffs;
        this.buffProtection = buffProtection;
        this.extraCooking = extraCooking;
    }

    public void enable() {
        ticker = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, config.tickInterval(),
                config.tickInterval());
    }

    public WorkbenchConfig config() {
        return config;
    }

    /** 진행 중인 비동기 기록 수 (안전 종료 대기용). */
    public int pendingTasks() {
        return pending.get();
    }

    /** placeholder용 읽기 전용 상태. 아무 스레드에서나 부를 수 있다. */
    public WorkbenchStatus status(UUID playerId) {
        return statuses.getOrDefault(playerId, WorkbenchStatus.closed());
    }

    /** placeholder용 재료·결과 표시값. 아무 스레드에서나 부를 수 있다. */
    public WorkbenchMaterials materials(UUID playerId) {
        return materials.getOrDefault(playerId, WorkbenchMaterials.EMPTY);
    }

    public Optional<WorkbenchSession> session(UUID playerId) {
        return Optional.ofNullable(sessions.get(playerId));
    }

    /**
     * 작업대를 연다: 라이선스 장착·등급과 즐겨찾기·최근 사용을 비동기로 읽은 뒤 메인 스레드에서 세션을 만든다. 이용
     * 자격이 모자라면 필요 조건을 알리고 열지 않는다.
     *
     * @param anchor 거리 기준 위치 (작업대 블록, 없으면 연 자리)
     */
    public void open(Player player, String stationId, Location anchor, WorkbenchView view) {
        if (!gate.accepting()) {
            player.sendMessage(gate.refusal());
            return;
        }
        var placed = config.station(stationId).orElse(null);
        var profession = placed == null ? null : professions.get(placed.station().profession());
        if (placed == null || profession == null) {
            player.sendMessage(messages.get("workbench.unknown-station"));
            return;
        }
        close(player.getUniqueId(), StopReason.CLOSED, true);
        var id = player.getUniqueId();
        var key = quickKey(id, stationId);
        async(() -> {
            try (var c = database.getConnection()) {
                var found = progress.find(c, id, profession.license());
                // 읽기에 실패하면 빈 목록을 보관하지 않고 열기를 거절한다 (저장된 즐겨찾기를 덮어쓰지 않게).
                var quick = quickCache.get(key);
                if (quick == null) {
                    var loaded = quickStorage.load(c, id, scope(stationId));
                    quick = Optional.ofNullable(quickCache.putIfAbsent(key, loaded)).orElse(loaded);
                }
                return new Opening(found.filter(p -> p.active()).map(p -> p.grade()).orElse(null), quick);
            }
        }, opening -> {
            if (!player.isOnline()) {
                return;
            }
            if (!eligible(player, placed, profession, opening.grade())) {
                return;
            }
            var session = new WorkbenchSession(id, placed, profession, anchor.clone(), view, opening.grade());
            session.quick(opening.quick());
            if (sessions.containsKey(id) || full(placed)) {
                player.sendMessage(messages.get("workbench.station-busy", "station", placed.station().name()));
                return;
            }
            sessions.put(id, session);
            var quickFirst = session.quickRecipes(config.layout(placed.station().profession()).production().quick().size());
            quickFirst.stream().filter(session::unlocked).findFirst()
                    .or(() -> session.recipes().stream().filter(session::unlocked).findFirst())
                    .or(() -> quickFirst.stream().findFirst())
                    .ifPresent(r -> session.production().select(r, session.cycleTicks(r)));
            publish(session);
            view.open(player, session);
            view.update(player, session, session.status());
        }, () -> player.sendMessage(messages.get("workbench.unavailable")));
    }

    private record Opening(ProfessionalGrade grade, QuickAccess quick) {}

    private boolean full(WorkbenchConfig.Placed placed) {
        int max = placed.station().maxUsers();
        return max > 0 && sessions.values().stream()
                .filter(s -> s.placed().station().id().equals(placed.station().id())).count() >= max;
    }

    /** 작업대 이용 자격. 없으면 필요한 조건을 모두 알린다. {@code grade}가 null이면 라이선스를 장착하지 않은 것이다. */
    private boolean eligible(Player player, WorkbenchConfig.Placed placed, ProfessionConfig profession,
                             ProfessionalGrade grade) {
        var station = placed.station();
        if (grade != null && station.usableBy(grade.number())) {
            return true;
        }
        if (grade == null) {
            player.sendMessage(messages.get("workbench.license-required", "license", profession.name()));
        }
        if (station.minRank() != Recipe.ANY_RANK) {
            player.sendMessage(messages.get("workbench.station-locked", "station", station.name(),
                    "grade", ProfessionalGrade.ofNumber(station.minRank()).label()));
        }
        return false;
    }

    private void refuseLocked(Player player, Recipe recipe) {
        player.sendMessage(messages.get("workbench.recipe-locked", "recipe", recipe.name(),
                "grade", ProfessionalGrade.ofNumber(recipe.unlockRank()).label()));
    }

    /**
     * 레시피 선택. 진행 중에 다른 품목을 고르면 먼저 멈춘다. 같은 품목이면 그대로다. 잠긴 품목은 상세를 볼 수 있게
     * 선택하되 false를 돌려주고, 생산 중이면 선택을 바꾸지 않는다.
     */
    public boolean select(Player player, String recipeId) {
        var session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage(messages.get("workbench.not-open"));
            return false;
        }
        var recipe = session.recipes().stream().filter(r -> r.id().equalsIgnoreCase(recipeId)).findFirst();
        if (recipe.isEmpty()) {
            player.sendMessage(messages.get("workbench.unknown-recipe", "recipe", recipeId));
            return false;
        }
        boolean unlocked = session.unlocked(recipe.get());
        if (session.production().recipe().filter(r -> r == recipe.get()).isEmpty()) {
            if (!unlocked && session.production().state() == Production.State.RUNNING) {
                player.sendMessage(messages.get("workbench.recipe-locked-running", "recipe", recipe.get().name()));
                return false;
            }
            session.production().stop(StopReason.STOPPED);
            session.production().select(recipe.get(), session.cycleTicks(recipe.get()));
        }
        if (!unlocked) {
            refuseLocked(player, recipe.get());
        }
        refresh(player, session);
        return unlocked;
    }

    /** 즐겨찾기 등록·해제. 빠른 접근 칸 수를 넘겨 등록할 수 없다. */
    public boolean toggleFavorite(Player player, String recipeId) {
        var session = sessions.get(player.getUniqueId());
        var recipe = favoriteTarget(player, session, recipeId);
        if (recipe == null) {
            return false;
        }
        boolean removing = session.quick().favorite(recipe.id());
        if (!removing && favoritesFull(player, session)) {
            return false;
        }
        saveQuick(player, session, session.quick().toggleFavorite(recipe.id()));
        player.sendMessage(messages.get(removing ? "workbench.favorite-removed" : "workbench.favorite-added",
                "recipe", recipe.name()));
        return true;
    }

    /**
     * 즐겨찾기 순서를 바꾼다. 즐겨찾기가 아니면 먼저 등록한다.
     *
     * @param position 0부터. 범위를 벗어나면 맨 앞·맨 뒤
     */
    public boolean moveFavorite(Player player, String recipeId, int position) {
        var session = sessions.get(player.getUniqueId());
        var recipe = favoriteTarget(player, session, recipeId);
        if (recipe == null) {
            return false;
        }
        var access = session.quick();
        if (!access.favorite(recipe.id())) {
            if (favoritesFull(player, session)) {
                return false;
            }
            access = access.toggleFavorite(recipe.id());
        }
        var moved = access.moveFavorite(recipe.id(), position);
        saveQuick(player, session, moved);
        player.sendMessage(messages.get("workbench.favorite-moved", "recipe", recipe.name(),
                "position", moved.favorites().indexOf(recipe.id()) + 1));
        return true;
    }

    private Recipe favoriteTarget(Player player, WorkbenchSession session, String recipeId) {
        if (session == null) {
            player.sendMessage(messages.get("workbench.not-open"));
            return null;
        }
        var recipe = session.recipes().stream().filter(r -> r.id().equalsIgnoreCase(recipeId)).findFirst();
        if (recipe.isEmpty()) {
            player.sendMessage(messages.get("workbench.unknown-recipe", "recipe", recipeId));
        }
        return recipe.orElse(null);
    }

    private boolean favoritesFull(Player player, WorkbenchSession session) {
        int max = config.layout(session.placed().station().profession()).production().quick().size();
        if (session.quick().favorites().stream().filter(id -> session.recipes().stream()
                .anyMatch(r -> r.id().equals(id))).count() < max) {
            return false;
        }
        player.sendMessage(messages.get("workbench.favorite-full", "max", max));
        return true;
    }

    private static String scope(String stationId) {
        return "workbench:" + stationId;
    }

    private static String quickKey(UUID playerId, String stationId) {
        return playerId + "/" + stationId;
    }

    /** 메모리에 먼저 반영하고 비동기로 저장한다. 저장은 한 번에 하나씩, 항상 최신 값을 써서 순서가 뒤바뀌지 않는다. */
    private void saveQuick(Player player, WorkbenchSession session, QuickAccess access) {
        var id = session.playerId();
        var stationId = session.placed().station().id();
        var key = quickKey(id, stationId);
        session.quick(access);
        quickCache.put(key, access);
        async(() -> {
            synchronized (quickWrite) {
                var latest = quickCache.get(key);
                return JdbcTransaction.run(database, c -> {
                    quickStorage.save(c, id, scope(stationId), latest);
                    return null;
                });
            }
        }, ignored -> {}, () -> plugin.getLogger().warning("작업대 즐겨찾기·최근 사용 저장 실패: player=" + id
                + ", station=" + stationId));
        refresh(player, session);
    }

    /** 생산 시작. 바로 시작할 수 없는 조건(재료·공간·도구·잔액)이면 이유를 알리고 시작하지 않는다. */
    public boolean start(Player player) {
        var session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage(messages.get("workbench.not-open"));
            return false;
        }
        var recipe = session.production().recipe();
        if (recipe.isEmpty()) {
            player.sendMessage(messages.get("workbench.no-recipe"));
            return false;
        }
        if (!gate.accepting()) {
            player.sendMessage(gate.refusal());
            return false;
        }
        if (!session.unlocked(recipe.get())) {
            refuseLocked(player, recipe.get());
            events.record(player, "craft_refuse", detail(recipe.get().id(), LOCKED));
            return false;
        }
        var blocked = blocker(player, session, recipe.get());
        if (blocked.isPresent()) {
            events.record(player, "craft_refuse", stopDetail(recipe.get().id(), blocked.get()));
            player.sendMessage(messages.get("workbench.stop." + key(blocked.get())));
            session.production().refuse(blocked.get());
            refresh(player, session);
            return false;
        }
        boolean wasRunning = session.production().state() == Production.State.RUNNING;
        session.production().start();
        if (wasRunning) {
            refresh(player, session);
        } else {
            saveQuick(player, session, session.quick().used(recipe.get().id()));
        }
        if (session.clickCooking()) {
            beginClicks(player, session, recipe.get());
        }
        return true;
    }

    /**
     * 클릭 조리(도마·믹싱볼, COOK-REQ-010) 시작: 횟수를 0으로 두고 화면을 닫는다 (작업대 블록을 좌클릭해야 하므로). 재료는 여기서
     * 빼지 않고 판정 순간에 한 번에 차감한다. 그래서 중간에 취소·접속 종료·이동으로 세션이 닫혀도 돌려줄 투입물이 없고,
     * 새로 시작하면 클릭 수는 0부터다.
     */
    private void beginClicks(Player player, WorkbenchSession session, Recipe recipe) {
        clickBlockNoted.remove(player.getUniqueId());
        session.clicks().reset();
        player.sendMessage(messages.get("workbench.click.armed", "recipe", recipe.name(),
                "clicks", session.clicks().required()));
        plugin.getServer().getScheduler().runTask(plugin, () -> player.closeInventory());
        clickStatus(player, session, recipe);
    }

    /**
     * 화면이 닫혔다. 클릭 조리 중이면 세션을 유지한다 (작업대를 클릭하려고 화면을 닫은 것이다). 그 밖에는 세션을 닫는다.
     * 클릭 조리는 작업대를 다시 우클릭해 화면을 열거나 멀어지거나 접속을 끊으면 끝나고, 클릭 수는 이어받지 않는다.
     */
    public void screenClosed(UUID playerId) {
        var session = sessions.get(playerId);
        if (session != null && session.clickCooking() && session.production().state() == Production.State.RUNNING) {
            return;
        }
        close(playerId, StopReason.CLOSED, false);
    }

    /**
     * 클릭 조리 작업대를 좌클릭했다. 재료가 갖춰진 클릭만 세고, 정해진 횟수째에 한 회차를 판정한다 ({@link ClickCounter}).
     *
     * @param stationId 클릭한 블록의 작업대 ID. 내 세션의 작업대와 다르면 무시한다
     * @return 이 클릭을 처리했으면 true (호출자가 이벤트를 취소한다)
     */
    public boolean click(Player player, String stationId) {
        var session = sessions.get(player.getUniqueId());
        if (session == null || !session.clickCooking() || !session.placed().station().id().equals(stationId)
                || session.production().state() != Production.State.RUNNING) {
            return false;
        }
        var recipe = session.production().recipe().orElseThrow();
        if (!gate.accepting()) {
            halt(player, session, StopReason.SHUTDOWN);
            return true;
        }
        var blocked = blocker(player, session, recipe);
        switch (session.clicks().click(plugin.getServer().getCurrentTick(), blocked.isEmpty())) {
            case TOO_FAST -> { }
            case BLOCKED -> {
                if (clickBlockNoted.add(player.getUniqueId())) {
                    events.record(player, "craft_refuse", stopDetail(recipe.id(), blocked.orElseThrow()));
                }
                player.sendActionBar(messages.get("workbench.click.blocked",
                        "reason", messages.get("workbench.stop." + key(blocked.orElseThrow()))));
            }
            case COUNTED -> clickStatus(player, session, recipe);
            case COMPLETE -> {
                int rounds = session.production().produced() + session.production().failed();
                try {
                    cycle(player, session);
                } catch (RuntimeException e) {
                    plugin.getLogger().log(Level.SEVERE, "작업대 클릭 조리 처리 오류: player=" + session.playerId(), e);
                    halt(player, session, StopReason.ERROR);
                    return true;
                }
                if (session.production().state() == Production.State.RUNNING) {
                    clickStatus(player, session, recipe);
                }
                if (session.production().produced() + session.production().failed() > rounds) {
                    boolean success = session.production().lastSuccess().orElse(false);
                    player.sendMessage(messages.get(success ? "workbench.click.success" : "workbench.click.failure",
                            "recipe", recipe.name()));
                }
            }
        }
        return true;
    }

    /** 진행 재료와 현재 클릭 횟수 (액션바). */
    private void clickStatus(Player player, WorkbenchSession session, Recipe recipe) {
        var materials = WorkbenchMaterials.of(recipe, ownedCounts(player), this::look);
        var text = new StringBuilder();
        for (var entry : materials.inputs()) {
            text.append(text.isEmpty() ? "" : ", ").append(entry.look().name()).append(' ').append(entry.owned())
                    .append('/').append(entry.required());
        }
        player.sendActionBar(messages.get("workbench.click.progress", "recipe", recipe.name(), "materials", text.toString(),
                "count", session.clicks().count(), "clicks", session.clicks().required()));
    }

    /**
     * 도면 보호권 사용을 켜고 끈다 ([임시, CRAFT-OPEN-001 개발자 확인 대기]). 켜 두면 실패할 때 도면 기회를 지키려고 보호권을
     * 1개 쓴다. 보호권이 없으면 도면 기회를 잃기 전에 생산이 멈춘다.
     */
    public boolean toggleProtection(Player player) {
        var session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage(messages.get("workbench.not-open"));
            return false;
        }
        boolean on = session.toggleProtect();
        player.sendMessage(messages.get(on ? "workbench.blueprint.protect-on" : "workbench.blueprint.protect-off"));
        refresh(player, session);
        return on;
    }

    /** 선택한 레시피가 도면을 쓰면 인벤토리의 도면·보호권 현황 (화면 표시용, 메인 스레드). */
    public Optional<BlueprintItems.Status> blueprintStatus(Player player, WorkbenchSession session) {
        var recipe = session.production().recipe();
        var rules = session.profession().blueprint();
        if (recipe.isEmpty() || recipe.get().blueprint().isEmpty() || rules.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(blueprints.status(player, recipe.get().blueprint().get(), rules.get()));
    }

    public void stop(Player player) {
        var session = sessions.get(player.getUniqueId());
        if (session != null) {
            session.production().stop(StopReason.STOPPED);
            refresh(player, session);
        }
    }

    /**
     * 세션을 닫는다 (진행 중인 주기는 버린다. 아직 아무것도 차감하지 않았다).
     *
     * @param notifyView 화면이 스스로 닫혀 알린 경우 false
     */
    public void close(UUID playerId, StopReason reason, boolean notifyView) {
        var session = sessions.remove(playerId);
        clickBlockNoted.remove(playerId);
        statuses.remove(playerId);
        materials.remove(playerId);
        if (session == null) {
            return;
        }
        session.production().stop(reason);
        var player = plugin.getServer().getPlayer(playerId);
        if (player != null && notifyView) {
            session.view().close(player, reason);
        }
    }

    /** 라이선스 해제 등으로 이 직업 작업대를 모두 닫는다. */
    public void closeProfession(UUID playerId, String profession, StopReason reason) {
        var session = sessions.get(playerId);
        if (session != null && session.profession().license().getId().equals(profession)) {
            notify(playerId, reason);
            close(playerId, reason, true);
        }
    }

    /** 생산 중 제자리 이동을 막는 콘텐츠(lock-movement)에서 지금 생산 중인가. */
    public boolean movementLocked(UUID playerId) {
        var session = sessions.get(playerId);
        return session != null && session.profession().lockMovement()
                && session.production().state() == Production.State.RUNNING;
    }

    /** 피격: 피격 취소 콘텐츠(재활용)에서 생산 중이면 멈춘다. 진행 중인 주기는 버리므로 아무것도 소모하지 않는다. */
    public void damaged(Player player) {
        var session = sessions.get(player.getUniqueId());
        if (session != null && session.profession().cancelOnDamage()
                && session.production().state() == Production.State.RUNNING) {
            halt(player, session, StopReason.DAMAGED);
        }
    }

    /** 승급 뒤 등급을 다시 읽는다 (해금·성공률 반영). */
    public void refreshGrade(UUID playerId, LicenseType license) {
        var session = sessions.get(playerId);
        if (session == null || session.profession().license() != license) {
            return;
        }
        async(() -> {
            try (var c = database.getConnection()) {
                return progress.find(c, playerId, license);
            }
        }, found -> {
            if (sessions.get(playerId) != session) {
                return;
            }
            if (found.isEmpty() || !found.get().active()) {
                closeProfession(playerId, license.getId(), StopReason.NO_LICENSE);
                return;
            }
            var player = plugin.getServer().getPlayer(playerId);
            if (player != null && !eligible(player, session.placed(), session.profession(), found.get().grade())) {
                close(playerId, StopReason.CLOSED, true);
                return;
            }
            session.grade(found.get().grade());
            if (player != null) {
                refresh(player, session);
            }
        }, () -> {});
    }

    public void closeAll(StopReason reason) {
        for (var id : new ArrayList<>(sessions.keySet())) {
            close(id, reason, true);
        }
    }

    /** 주기 저장 시간 통계 (메인 스레드). */
    private long saveCount;
    private long saveTotalMicros;
    private long saveMaxMicros;
    private long saveSlow;

    /** 주기 저장 통계 "횟수,평균us,최대us,10ms초과" (메인 스레드, 플레이스홀더 shkworkbench_save_stats). */
    public String saveStats() {
        return saveCount + "," + (saveCount == 0 ? 0 : saveTotalMicros / saveCount) + "," + saveMaxMicros + "," + saveSlow;
    }

    public void disable() {
        if (ticker != null) {
            ticker.cancel();
        }
        if (saveCount > 0) {
            plugin.getLogger().info("[작업대] 주기 저장 " + saveCount + "회, 평균 " + saveTotalMicros / saveCount + "us, 최대 "
                    + saveMaxMicros + "us, 10ms 초과 " + saveSlow + "회");
        }
        closeAll(StopReason.SHUTDOWN);
    }

    private void tick() {
        boolean accepting = gate.accepting();
        for (var session : new ArrayList<>(sessions.values())) {
            var player = plugin.getServer().getPlayer(session.playerId());
            if (player == null) {
                close(session.playerId(), StopReason.QUIT, false);
                continue;
            }
            if (!near(player, session.anchor())) {
                notify(session.playerId(), StopReason.MOVED_AWAY);
                close(session.playerId(), StopReason.MOVED_AWAY, true);
                continue;
            }
            var production = session.production();
            if (production.state() != Production.State.RUNNING) {
                // 대기 중에도 보유 수량 표시는 인벤토리를 따라간다.
                publishMaterials(player, session);
                continue;
            }
            if (!accepting) {
                halt(player, session, StopReason.SHUTDOWN);
                continue;
            }
            if (session.clickCooking()) {
                // 시간이 아니라 클릭으로 진행한다. 안내(액션바)만 1초마다 다시 보여 준다.
                if (session.hudDue(Math.max(1, 20 / config.tickInterval()))) {
                    clickStatus(player, session, production.recipe().orElseThrow());
                }
                continue;
            }
            if (production.advance(config.tickInterval())) {
                try {
                    cycle(player, session);
                } catch (RuntimeException e) {
                    plugin.getLogger().log(Level.SEVERE, "작업대 생산 처리 오류: player=" + session.playerId(), e);
                    halt(player, session, StopReason.ERROR);
                    continue;
                }
            }
            refresh(player, session);
        }
    }

    private boolean near(Player player, Location anchor) {
        return player.getWorld().equals(anchor.getWorld())
                && player.getLocation().distanceSquared(anchor) <= config.maxDistance() * config.maxDistance();
    }

    /** 한 주기: 확인 → 이용료 → 판정 → 차감 → 지급. 모두 이 호출 안에서 끝난다. */
    private void cycle(Player player, WorkbenchSession session) {
        var recipe = session.production().recipe().orElseThrow();
        var blocked = blocker(player, session, recipe);
        if (blocked.isPresent()) {
            halt(player, session, blocked.get());
            return;
        }
        long cycleId = session.nextCycle();
        if (recipe.fee() > 0 && !chargeFee(player, recipe, cycleId)) {
            halt(player, session, StopReason.NO_MONEY);
            return;
        }
        boolean success;
        var produced = new java.util.TreeMap<String, Integer>(); // 도감에 남길, 실제로 지급한 산출물
        if (recipe.rewardTable()) {
            // 보상표(재활용): 대상·망치는 결과와 관계없이 소모하고, 보상마다 독립 판정한 것만 준다. 하나라도 얻으면 성공.
            var got = CraftRoll.rollRewards(recipe, session.rewardBonus(), ThreadLocalRandom.current());
            CustomItems.take(player, new HashMap<>(recipe.inputs()));
            for (var stack : stacks(got)) {
                CustomItems.give(player, stack);
            }
            success = !got.isEmpty();
            if (!success) {
                player.sendMessage(messages.get("workbench.reward-failed"));
            }
        } else if (CraftRoll.roll(recipe, buffedSuccessRate(player, session, recipe), buffedProtection(player, session),
                ThreadLocalRandom.current()) instanceof CraftRoll.Outcome.Failure failure) {
            success = false;
            if (!failure.destroy().isEmpty()) {
                CustomItems.take(player, new HashMap<>(failure.destroy()));
            }
        } else {
            success = true;
            CustomItems.take(player, new HashMap<>(recipe.inputs()));
            for (var stack : outputs(recipe)) {
                CustomItems.give(player, stack);
            }
            recipe.successItems().forEach((id, amount) -> produced.merge(id, amount, Integer::sum));
            giveExtraCooking(player, recipe).forEach((id, amount) -> produced.merge(id, amount, Integer::sum));
        }
        recipe.tool().ifPresent(tool -> wearTool(player, tool));
        if (CraftRoll.hammerConsumed(recipe, success, ThreadLocalRandom.current())) {
            CustomItems.take(player, new HashMap<>(Map.of(recipe.hammer().orElseThrow().item(), 1)));
        }
        if (recipe.blueprint().isPresent()) {
            useBlueprint(player, session, recipe, success);
        }
        // 재료 소모·결과물 지급·도구 마모를 바로 저장한다 (DEC-008, 코드 리뷰 R0-②): 이용료 출금·국고·경험치는 DB에 바로
        // 남으므로, 다음 자동 저장 전에 서버가 죽으면 결과물만 사라지는 일을 막는다. 주기(수 초)마다 한 번이라 부담은 작다.
        // 시간을 모아 종료 때 요약하고, 10ms를 넘으면 바로 경고한다 (QA G-4 측정).
        long saveStart = System.nanoTime();
        player.saveData();
        long saveMicros = (System.nanoTime() - saveStart) / 1000;
        saveCount++;
        saveTotalMicros += saveMicros;
        saveMaxMicros = Math.max(saveMaxMicros, saveMicros);
        if (saveMicros > 10_000) {
            saveSlow++;
            plugin.getLogger().warning("[작업대] 주기 저장이 느림: player=" + player.getUniqueId() + ", " + saveMicros / 1000 + "ms");
        }
        session.production().completeCycle(success);
        events.record(player, success ? "craft_ok" : "craft_fail", recipe.id());
        int xp = success ? recipe.successXp() : recipe.failureXp();
        if (xp > 0) {
            grantXp(session, xp);
        }
        // 도감: 한 주기가 시도 1회다 (대상 콘텐츠는 DexContent.of: 지금은 요리). 지급이 끝난 뒤 한 번만 기록한다
        DexContent.of(session.profession().license())
                .ifPresent(content -> dex.record(player.getUniqueId(), content, success, produced));
        if (!session.profession().repeat()) {
            halt(player, session, StopReason.COMPLETED);
            return;
        }
        if (session.clickCooking()) {
            return; // 클릭 조리는 다음 클릭에서 재료를 다시 확인한다. 모자라면 클릭이 세어지지 않을 뿐 세션은 유지한다.
        }
        // 다음 주기를 못 하면 기다리게 하지 않고 바로 멈춘다.
        blocker(player, session, recipe).ifPresent(reason -> halt(player, session, reason));
    }

    /** 성공률 버프 (COOK-REQ-042): 레시피·등급·작업대 성공률에 이 직업의 성공률 버프 %p를 더한다. 판정하는 순간 읽는다. */
    private double buffedSuccessRate(Player player, WorkbenchSession session, Recipe recipe) {
        double rate = session.successRate(recipe);
        var effect = switch (session.profession().license()) {
            case CRAFTING -> BuffEffect.SUCCESS_CRAFT;
            case WOODWORKING -> BuffEffect.SUCCESS_PROCESS;
            case SMELTING -> BuffEffect.SUCCESS_SMELT;
            default -> null;
        };
        return effect == null ? rate : BuffMath.successRate(rate, buffs.total(player.getUniqueId(), effect));
    }

    /** 파괴 방지 버프 %p (COOK-REQ-042). 설정 스위치가 꺼져 있거나 해당 직업이 아니면 0. */
    private double buffedProtection(Player player, WorkbenchSession session) {
        if (!buffProtection) {
            return 0;
        }
        var effect = switch (session.profession().license()) {
            case CRAFTING -> BuffEffect.PROTECT_CRAFT;
            case WOODWORKING -> BuffEffect.PROTECT_PROCESS;
            case SMELTING -> BuffEffect.PROTECT_SMELT;
            default -> null;
        };
        return effect == null ? 0 : buffs.total(player.getUniqueId(), effect);
    }

    /**
     * 요리 추가 획득 (COOK-REQ-044): 완성 음식 성공 회차마다 EXTRA_COOKING% 확률로 같은 음식 1개를 더 준다. 추가분은 석탄·
     * 그릇을 1개씩 더 쓰고, 재료가 없거나 받을 자리가 없으면 기본 산출만 한다. 경험치는 다시 주지 않는다.
     *
     * @return 추가로 지급한 산출물 (지급하지 않았으면 빈 맵)
     */
    private Map<String, Integer> giveExtraCooking(Player player, Recipe recipe) {
        var batch = extraCooking.apply(recipe);
        if (batch.isEmpty() || !BuffMath.chance(buffs.total(player.getUniqueId(), BuffEffect.EXTRA_COOKING),
                ThreadLocalRandom.current())) {
            return Map.of();
        }
        var extra = batch.get();
        var stacks = stacks(extra.outputs());
        if (!CustomItems.has(player, extra.inputs()) || !CustomItems.canReceive(player, stacks.toArray(ItemStack[]::new))) {
            return Map.of();
        }
        CustomItems.take(player, new HashMap<>(extra.inputs()));
        stacks.forEach(stack -> CustomItems.give(player, stack));
        return extra.outputs();
    }

    /**
     * 제작 결과에 따라 도면을 처리한다 (CRAFT-REQ-014·017, {@link Blueprints#apply}). 쓸 도면은 인벤토리에서 자동으로 고른다
     * ([임시, CRAFT-OPEN-001 개발자 확인 대기]). 한 칸에 여러 장이면 한 장만 처리하고 기회가 줄어든 도면은 따로 돌려준다.
     */
    private void useBlueprint(Player player, WorkbenchSession session, Recipe recipe, boolean success) {
        var rules = session.profession().blueprint().orElseThrow();
        var itemId = recipe.blueprint().orElseThrow();
        var found = Blueprints.select(blueprints.candidates(player, itemId, rules.chances()), rules.pick());
        if (found.isEmpty()) {
            return; // 시작 전에 확인했으므로 거의 없다. 도면 없이 성공/실패가 이미 났으니 더 처리할 것이 없다.
        }
        var picked = found.get();
        boolean protect = session.protect() && CustomItems.has(player, Map.of(rules.protectionItem(), 1));
        var use = Blueprints.apply(picked.chances(), success, protect);
        var inventory = player.getInventory();
        var stack = inventory.getItem(picked.slot());
        switch (use) {
            case Blueprints.Use.Consumed ignored -> removeOne(inventory, picked.slot(), stack);
            case Blueprints.Use.Destroyed ignored -> {
                removeOne(inventory, picked.slot(), stack);
                player.sendMessage(messages.get("workbench.blueprint.destroyed", "recipe", recipe.name()));
            }
            case Blueprints.Use.Protected ignored -> {
                CustomItems.take(player, new HashMap<>(Map.of(rules.protectionItem(), 1)));
                player.sendMessage(messages.get("workbench.blueprint.protected", "recipe", recipe.name(),
                        "chances", picked.chances()));
            }
            case Blueprints.Use.Lowered lowered -> {
                var worn = blueprints.withChances(stack, rules.chances(), lowered.remaining());
                if (stack.getAmount() > 1) {
                    removeOne(inventory, picked.slot(), stack);
                    worn.setAmount(1);
                    CustomItems.give(player, worn);
                } else {
                    inventory.setItem(picked.slot(), worn);
                }
                player.sendMessage(messages.get("workbench.blueprint.lowered", "recipe", recipe.name(),
                        "chances", lowered.remaining()));
            }
        }
    }

    private static void removeOne(org.bukkit.inventory.PlayerInventory inventory, int slot, ItemStack stack) {
        if (stack.getAmount() > 1) {
            stack.setAmount(stack.getAmount() - 1);
            inventory.setItem(slot, stack);
        } else {
            inventory.clear(slot);
        }
    }

    /** 지금 한 주기를 할 수 없는 이유. 이용료는 잔액만 본다 (실제 출금은 주기에서). */
    private Optional<StopReason> blocker(Player player, WorkbenchSession session, Recipe recipe) {
        if (recipe.tool().isPresent() && findTool(player, recipe.tool().get().item()) == null) {
            return Optional.of(StopReason.NO_TOOL);
        }
        if (recipe.hammer().isPresent() && !CustomItems.has(player, Map.of(recipe.hammer().get().item(), 1))) {
            return Optional.of(StopReason.NO_HAMMER);
        }
        if (recipe.blueprint().isPresent()) {
            var rules = session.profession().blueprint().orElseThrow();
            if (blueprints.candidates(player, recipe.blueprint().get(), rules.chances()).isEmpty()) {
                return Optional.of(StopReason.NO_BLUEPRINT);
            }
            // 보호권을 켜 두고 보호권이 없으면, 모르는 사이 도면 기회를 잃지 않도록 멈춘다.
            if (session.protect() && !CustomItems.has(player, Map.of(rules.protectionItem(), 1))) {
                return Optional.of(StopReason.NO_PROTECTION);
            }
        }
        if (!CustomItems.has(player, recipe.inputs())) {
            return Optional.of(StopReason.NO_MATERIALS);
        }
        // 성공하면 결과물만, 실패하면 기회가 준 도면 1장만 받으므로 따로 확인한다 (QA C-5 참고).
        if (!CustomItems.canReceive(player, outputs(recipe).toArray(ItemStack[]::new))
                || wornBlueprint(player, session, recipe).filter(worn -> !CustomItems.canReceive(player, worn)).isPresent()) {
            return Optional.of(StopReason.NO_SPACE);
        }
        if (recipe.fee() > 0) {
            var economy = economy();
            if (economy == null || !economy.has(player, recipe.fee())) {
                return Optional.of(StopReason.NO_MONEY);
            }
        }
        return Optional.empty();
    }

    /**
     * 여러 장 쌓인 도면이 실패로 기회가 줄면 묶음에서 떼어 따로 돌려줄 1장 (QA C-5). 기회 수가 달라 기존 묶음에 들어가지 않을 수
     * 있어 별도 칸을 확인한다. 공간이 없으면 바닥에 떨어뜨리지 않고 멈춘다. 떼어 줄 일이 없으면 비어 있다.
     */
    private Optional<ItemStack> wornBlueprint(Player player, WorkbenchSession session, Recipe recipe) {
        if (recipe.blueprint().isEmpty()) {
            return Optional.empty();
        }
        var rules = session.profession().blueprint().orElseThrow();
        return Blueprints.select(blueprints.candidates(player, recipe.blueprint().get(), rules.chances()), rules.pick())
                .filter(picked -> picked.chances() > 1)
                .flatMap(picked -> {
                    var stack = player.getInventory().getItem(picked.slot());
                    if (stack == null || stack.getAmount() <= 1) {
                        return Optional.empty();
                    }
                    var worn = blueprints.withChances(stack, rules.chances(), picked.chances() - 1);
                    worn.setAmount(1);
                    return Optional.of(worn);
                });
    }

    /**
     * 한 주기에 받을 수 있는 최대 결과물 (보상표면 모든 판정이 성공한 경우)과 성공 시 돌려받는 아이템({@link Recipe#returns()},
     * 스토브 그릇). 공간 확인과 고정 결과물 지급에 쓴다.
     */
    private static List<ItemStack> outputs(Recipe recipe) {
        return stacks(recipe.successItems());
    }

    private static List<ItemStack> stacks(Map<String, Integer> items) {
        var stacks = new ArrayList<ItemStack>();
        items.forEach((id, amount) -> {
            var sample = CustomItems.create(id, 1);
            int left = amount;
            while (left > 0) {
                int n = Math.min(left, sample.getMaxStackSize());
                stacks.add(CustomItems.create(id, n));
                left -= n;
            }
        });
        return stacks;
    }

    private boolean chargeFee(Player player, Recipe recipe, long cycleId) {
        var economy = economy();
        if (economy == null) {
            return false;
        }
        boolean paid = kr.shkworld.shktown.service.bank.LedgerHook.of(plugin).move(player.getUniqueId(), kr.shkworld.shktown.core.bank.LedgerKind.WORKBENCH_FEE, -recipe.fee(), null,
                recipe.profession() + " " + recipe.id(), () -> {
                    var response = economy.withdrawPlayer(player, recipe.fee());
                    return response != null && response.transactionSuccess();
                });
        if (!paid) {
            return false;
        }
        var ref = "workbench:" + player.getUniqueId() + ":" + System.currentTimeMillis() + ":" + cycleId;
        var account = config.feeAccount();
        long fee = recipe.fee();
        async(() -> JdbcTransaction.run(database, c -> treasury.deposit(c, account, fee, TreasuryTypes.Kind.DEPOSIT, ref,
                "workbench", recipe.profession() + " " + recipe.id(), System.currentTimeMillis())), ignored -> {},
                () -> plugin.getLogger().severe("작업대 이용료 국고 기록 실패(플레이어 출금은 완료): ref=" + ref
                        + ", account=" + account + ", amount=" + fee));
        return true;
    }

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        return registration == null ? null : registration.getProvider();
    }

    private ItemStack findTool(Player player, String item) {
        for (var stack : player.getInventory().getStorageContents()) {
            // 고장 난(내구도 0) 도구는 쓸 수 없다: 수리를 받아야 다시 쓴다 (REPAIR-REQ-050).
            if (item.equals(CustomItems.id(stack)) && !kr.shkworld.shktown.service.repair.RepairItems.broken(stack)) {
                return stack;
            }
        }
        return null;
    }

    private void wearTool(Player player, Recipe.ToolUse tool) {
        if (tool.durability() == 0) {
            return;
        }
        var stack = findTool(player, tool.item());
        if (stack == null || !(stack.getItemMeta() instanceof Damageable meta)) {
            return;
        }
        int max = meta.hasMaxDamage() ? meta.getMaxDamage() : stack.getType().getMaxDurability();
        if (max <= 0) {
            return;
        }
        int damage = meta.getDamage() + tool.durability();
        // 내구도가 0이 되면 도구는 사라지지 않고 고장 상태로 남는다 (수리 기획서 REPAIR-REQ-050/051).
        meta.setDamage(Math.min(damage, max));
        stack.setItemMeta(meta);
        kr.shkworld.shktown.service.repair.RepairItems.refreshLore(stack);
        if (damage >= max) {
            player.sendMessage(messages.get("workbench.tool-broken"));
        }
    }

    private void grantXp(WorkbenchSession session, int xp) {
        var id = session.playerId();
        var license = session.profession().license();
        // 현재 등급의 승급 기준까지만 쌓인다(ProfessionBootstrap에서 상한 등록). 장착 해제면 false
        async(() -> JdbcTransaction.run(database, c -> progress.addExperience(c, id, license, xp)), added -> {
            if (!added) {
                // 그 사이 라이선스를 해제했다: 더 생산하지 않는다.
                closeProfession(id, license.getId(), StopReason.NO_LICENSE);
            }
        }, () -> plugin.getLogger().warning("작업대 경험치 기록 실패: player=" + id + ", license=" + license.getId()
                + ", xp=" + xp));
    }

    private void halt(Player player, WorkbenchSession session, StopReason reason) {
        // 어디서 막히는지 (재료·돈·공간·도구 등): 레시피와 이유를 함께 남긴다 (alpha-data.md)
        session.production().recipe().ifPresent(recipe -> events.record(player, "craft_stop",
                stopDetail(recipe.id(), reason)));
        session.production().stop(reason);
        notify(player.getUniqueId(), reason);
        refresh(player, session);
    }

    /** 알파 기록 {@code craft_refuse}의 잠긴 레시피 이유. */
    static final String LOCKED = "locked";

    /** 알파 기록 {@code craft_stop}·{@code craft_refuse}의 세부: {@code <레시피 ID>:<이유 소문자>} (조회 SQL이 ':'로 나눈다). */
    static String stopDetail(String recipeId, StopReason reason) {
        return detail(recipeId, reason.name().toLowerCase(java.util.Locale.ROOT));
    }

    static String detail(String recipeId, String reason) {
        return recipeId + ":" + reason;
    }

    private void notify(UUID playerId, StopReason reason) {
        var player = plugin.getServer().getPlayer(playerId);
        if (player != null && reason != StopReason.STOPPED && reason != StopReason.CLOSED && reason != StopReason.QUIT) {
            player.sendMessage(messages.get("workbench.stop." + key(reason)));
        }
    }

    private static String key(StopReason reason) {
        return reason.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
    }

    private void refresh(Player player, WorkbenchSession session) {
        publish(session);
        session.view().update(player, session, statuses.get(session.playerId()));
    }

    private void publish(WorkbenchSession session) {
        statuses.put(session.playerId(), session.status());
        var player = plugin.getServer().getPlayer(session.playerId());
        if (player != null) {
            publishMaterials(player, session);
        }
    }

    private void publishMaterials(Player player, WorkbenchSession session) {
        var recipe = session.production().recipe();
        if (recipe.isEmpty()) {
            materials.remove(session.playerId());
            return;
        }
        materials.put(session.playerId(), WorkbenchMaterials.of(recipe.get(), ownedCounts(player), this::look));
    }

    private static Map<String, Integer> ownedCounts(Player player) {
        var owned = new HashMap<String, Integer>();
        for (var stack : player.getInventory().getStorageContents()) {
            var id = CustomItems.id(stack);
            if (!id.isEmpty()) {
                owned.merge(id, stack.getAmount(), Integer::sum);
            }
        }
        return owned;
    }

    private WorkbenchMaterials.Look look(String id) {
        var cached = looks.get(id);
        if (cached != null) {
            return cached;
        }
        try {
            var item = CustomItems.create(id, 1);
            var look = new WorkbenchMaterials.Look(item.getType().name(),
                    PlainTextComponentSerializer.plainText().serialize(item.effectiveName()));
            looks.put(id, look);
            return look;
        } catch (RuntimeException e) {
            return new WorkbenchMaterials.Look(Material.PAPER.name(), id);
        }
    }

    private interface Query<T> {
        T get() throws Exception;
    }

    /**
     * DB 작업을 비동기로 하고 결과를 메인 스레드에서 받는다. PlayerTasks와 같은 규칙 (T-CORE-022): 대기 수는 결과 콜백이
     * 끝난 뒤에 줄고(안전 종료가 후속 처리까지 기다린다), 종료 중이라 후속 처리를 하지 못한 결과는 로그로 남긴다.
     */
    private <T> void async(Query<T> query, java.util.function.Consumer<T> success, Runnable failure) {
        pending.incrementAndGet();
        try {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
                T value = null;
                boolean ok;
                try {
                    value = query.get();
                    ok = true;
                } catch (Exception e) {
                    ok = false;
                    plugin.getLogger().log(Level.WARNING, "작업대 DB 작업 실패", e);
                }
                T result = value;
                boolean succeeded = ok;
                if (!plugin.isEnabled()) {
                    dropped(succeeded);
                    pending.decrementAndGet();
                    return;
                }
                try {
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        try {
                            if (!plugin.isEnabled()) {
                                dropped(succeeded);
                            } else if (succeeded) {
                                success.accept(result);
                            } else {
                                failure.run();
                            }
                        } finally {
                            pending.decrementAndGet();
                        }
                    });
                } catch (RuntimeException e) {
                    dropped(succeeded); // 그 사이 플러그인이 꺼져 예약이 거부됨
                    pending.decrementAndGet();
                }
            });
        } catch (RuntimeException e) {
            pending.decrementAndGet();
            throw e;
        }
    }

    /** DB 작업은 끝났지만 종료 중이라 메인 스레드 후속 처리(안내·재료 반환 등)를 하지 않았다. 운영자가 대조할 수 있게 남긴다. */
    private void dropped(boolean succeeded) {
        plugin.getLogger().warning("종료 중이라 작업대 DB 작업 결과의 후속 처리를 하지 않았습니다: 작업 " + (succeeded ? "성공" : "실패"));
    }
}
