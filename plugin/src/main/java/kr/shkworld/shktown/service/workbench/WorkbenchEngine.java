package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.config.cooking.ExtraCooking;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.common.QuickAccess;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import kr.shkworld.shktown.core.workbench.ClickCounter;
import kr.shkworld.shktown.core.workbench.CraftRoll;
import kr.shkworld.shktown.core.workbench.CycleResult;
import kr.shkworld.shktown.core.workbench.Production;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.QuickAccessStorage;
import kr.shkworld.shktown.persistence.storage.WorkbenchCustodyStorage;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.persistence.living.DexContent;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.service.living.DexRecorder;
import kr.shkworld.shktown.service.profession.Certificates;
import net.milkbowl.vault.economy.Economy;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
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
    /** 다시 읽기(/shktown reload)로 바뀐다. 이미 열린 작업대는 열 때의 작업대·레시피로 끝난다. */
    private volatile WorkbenchConfig config;
    private Map<String, ProfessionConfig> professions;
    private final DataSource database;
    private final ProfessionalProgressRepository progress;
    private final TreasuryStorage treasury;
    private final WorkbenchQuickStore quick;
    private final ServiceGate gate;
    private final Messages messages;
    private final BlueprintItems blueprints;
    private final WorkbenchItems items;
    private final WorkbenchTasks tasks;
    private final CustodyJournal journal;
    /** 한 회차의 결과를 화면에 보이는 시간. */
    private static final long RESULT_TICKS = 60;

    private final Map<UUID, WorkbenchSession> sessions = new HashMap<>();
    private final Map<UUID, WorkbenchStatus> statuses = new ConcurrentHashMap<>();
    private final Map<UUID, WorkbenchMaterials> materials = new ConcurrentHashMap<>();
    private final Map<String, WorkbenchMaterials.Look> looks = new HashMap<>();
    private BukkitTask ticker;
    /** 버프 값을 읽는 창구 (능력치 기능이 꺼졌으면 NONE). 판정하는 순간 읽는다 (core/buffs.md). */
    private BuffLookup buffs = BuffLookup.NONE;
    /** 알파 플레이 기록 (alpha-data.md): 생산 결과·멈춘 이유. 꺼져 있으면 NONE. */
    private volatile PlayEvents events = PlayEvents.NONE;
    /** 클릭 조리 중 재료 부족 등으로 클릭이 막힌 것을 이번 생산에서 이미 기록한 플레이어 (메인 스레드). 클릭마다 남기지 않는다. */
    private final java.util.Set<UUID> clickBlockNoted = new java.util.HashSet<>();
    /** 실패할 때 재료 파괴 확률을 줄이는 버프를 반영할지 (workbench.yml buff-protection). */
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
                           QuickAccessStorage quickStorage, WorkbenchCustodyStorage custodyStorage, ServiceGate gate,
                           Messages messages) {
        this.plugin = plugin;
        this.config = config;
        this.professions = Map.copyOf(professions);
        this.database = database;
        this.progress = progress;
        this.treasury = treasury;
        this.gate = gate;
        this.messages = messages;
        this.blueprints = new BlueprintItems(messages);
        this.items = new WorkbenchItems(messages, blueprints);
        this.tasks = new WorkbenchTasks(plugin);
        this.quick = new WorkbenchQuickStore(plugin, database, quickStorage, tasks);
        this.journal = new CustodyJournal(plugin, database, tasks, custodyStorage, messages);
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

    /** workbench.yml을 다시 읽었다. 진행 주기가 바뀌면 점검 작업도 새 주기로 다시 건다. */
    public void config(WorkbenchConfig next) {
        boolean interval = next.tickInterval() != config.tickInterval();
        config = next;
        if (interval && ticker != null) {
            ticker.cancel();
            schedule();
        }
    }

    /** 직업 설정을 다시 읽었다. 다음에 여는 작업대부터 새 레시피를 쓴다. */
    public void professions(Map<String, ProfessionConfig> next) {
        professions = Map.copyOf(next);
    }

    public void buffProtection(boolean enabled) {
        buffProtection = enabled;
    }

    private void schedule() {
        ticker = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, config.tickInterval(),
                config.tickInterval());
    }

    public void enable() {
        schedule();
        plugin.getServer().getOnlinePlayers().forEach(journal::restore); // 플러그인만 다시 켠 경우 (접속 이벤트가 없다)
    }

    /** 접속: 조리대에 남은 투입물이 있으면 돌려준다. 끝나기 전에는 새 투입을 받지 않는다. */
    public void joined(Player player) {
        journal.restore(player);
    }

    /**
     * 부활: 죽어 있는 동안 못 돌려준 투입물을 돌려준다. 부활 이벤트 시점엔 아직 살아 있지 않으므로 다음 틱에 확인한다.
     * 사망 없이 부활하는 경우(엔드 귀환)에 투입 세션이 열려 있으면 그 투입물을 돌려주지 않는다 (복제 방지).
     */
    public void respawned(Player player) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            var session = sessions.get(player.getUniqueId());
            if (player.isOnline() && (session == null || session.stock() == null)) {
                journal.restore(player);
            }
        });
    }

    /** 접속 종료: 세션을 닫아 투입물을 돌려주고(접속 중일 때) 반환 확인 상태를 지운다. */
    public void quit(UUID playerId) {
        close(playerId, StopReason.QUIT, false);
        journal.quit(playerId);
    }

    /**
     * 요리 조리대 투입물을 이 플레이어의 세션에 연결한다. 이후 재료·결과물은 플레이어 인벤토리 대신 이 투입물을 쓰고, 칸이
     * 바뀔 때마다 DB에 기록된다 (비정상 종료 대비). 세션이 없거나 접속 직후 반환 확인이 끝나지 않았으면 연결하지 않고(안내도
     * 보내지 않는다) false를 돌려준다. 세션이 닫히면 투입물은 자동으로 비워져 플레이어에게 돌아간다.
     */
    public boolean attachStock(Player player, SlotStock stock) {
        var id = player.getUniqueId();
        var session = sessions.get(id);
        if (session == null || !journal.ready(id)) {
            return false;
        }
        var stationId = session.placed().station().id();
        session.stock(stock);
        stock.onChange(moved -> journal.record(id, stationId, journal.custody(id, stock), moved));
        journal.record(id, stationId, journal.custody(id, stock));
        return true;
    }

    /** 이 플레이어 세션에 연결된 투입물. */
    public Optional<SlotStock> stock(UUID playerId) {
        return Optional.ofNullable(sessions.get(playerId)).map(WorkbenchSession::stock);
    }

    /** 세션의 재료·결과물 보관처: 연결된 투입물, 없으면 플레이어 인벤토리. */
    private WorkbenchStock stock(Player player, WorkbenchSession session) {
        return session.stock() != null ? session.stock() : new PlayerStock(player);
    }

    public WorkbenchConfig config() {
        return config;
    }

    /** 진행 중인 비동기 기록 수 (안전 종료 대기용). */
    public int pendingTasks() {
        return tasks.pending();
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
            messages.show(player, gate.refusal());
            return;
        }
        var placed = config.station(stationId).orElse(null);
        var profession = placed == null ? null : professions.get(placed.station().profession());
        if (placed == null || profession == null) {
            messages.send(player, "workbench.unknown-station");
            return;
        }
        close(player.getUniqueId(), StopReason.CLOSED, true);
        var id = player.getUniqueId();
        tasks.async(() -> {
            try (var c = database.getConnection()) {
                var found = progress.find(c, id, profession.license());
                // 읽기에 실패하면 빈 목록을 보관하지 않고 열기를 거절한다 (저장된 즐겨찾기를 덮어쓰지 않게).
                var access = quick.load(c, id, stationId);
                return new Opening(found.filter(p -> p.active()).map(p -> p.grade()).orElse(null), access);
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
            session.work(() -> WorkBuffs.of(buffs, id, profession.license()));
            if (sessions.containsKey(id) || full(placed, anchor)) {
                messages.send(player, "workbench.station-busy", "station", placed.station().name());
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
        }, () -> messages.send(player, "workbench.unavailable"));
    }

    private record Opening(ProfessionalGrade grade, QuickAccess quick) {}

    /** 이용 인원은 작업대 한 대(블록)마다 센다. 블록 없이 연 작업대(명령)는 같은 종류끼리 센다. */
    boolean full(WorkbenchConfig.Placed placed, Location anchor) {
        int max = placed.station().maxUsers();
        var bench = bench(placed, anchor);
        return max > 0 && sessions.values().stream()
                .filter(s -> s.placed().station().id().equals(placed.station().id()))
                .filter(s -> bench.equals(bench(placed, s.anchor())))
                .count() >= max;
    }

    private static String bench(WorkbenchConfig.Placed placed, Location at) {
        return placed.benchAt(at.getWorld().getName(), at.getBlockX(), at.getBlockY(), at.getBlockZ());
    }

    /** 작업대 이용 자격. 없으면 필요한 조건을 모두 알린다. {@code grade}가 null이면 라이선스를 장착하지 않은 것이다. */
    private boolean eligible(Player player, WorkbenchConfig.Placed placed, ProfessionConfig profession,
                             ProfessionalGrade grade) {
        var station = placed.station();
        if (grade != null && station.usableBy(grade.number())) {
            return true;
        }
        if (grade == null) {
            // 산 자격증을 아직 쓰지 않은 사람에게는 장착하는 방법을 알린다
            boolean bought = Arrays.stream(player.getInventory().getStorageContents())
                    .anyMatch(item -> Certificates.usable(item, profession, player.getUniqueId()));
            messages.send(player, bought ? "workbench.certificate-unused" : "workbench.license-required",
                    "license", profession.name());
        }
        if (station.minRank() != Recipe.ANY_RANK) {
            messages.send(player, "workbench.station-locked", "station", station.name(),
                    "grade", ProfessionalGrade.ofNumber(station.minRank()).label());
        }
        return false;
    }

    public void refuseLocked(Player player, Recipe recipe) {
        messages.send(player, "workbench.recipe-locked", "recipe", recipe.name(),
                "grade", ProfessionalGrade.ofNumber(recipe.unlockRank()).label());
    }

    /**
     * 레시피 선택. 진행 중에 다른 품목을 고르면 먼저 멈춘다. 같은 품목이면 그대로다. 잠긴 품목은 상세를 볼 수 있게
     * 선택하되 false를 돌려주고, 생산 중이면 선택을 바꾸지 않는다.
     */
    public boolean select(Player player, String recipeId) {
        var session = sessions.get(player.getUniqueId());
        if (session == null) {
            messages.send(player, "workbench.not-open");
            return false;
        }
        var recipe = session.recipes().stream().filter(r -> r.id().equalsIgnoreCase(recipeId)).findFirst();
        if (recipe.isEmpty()) {
            messages.send(player, "workbench.unknown-recipe", "recipe", recipeId);
            return false;
        }
        boolean unlocked = session.unlocked(recipe.get());
        if (session.production().recipe().filter(r -> r == recipe.get()).isEmpty()) {
            if (!unlocked && session.production().state() == Production.State.RUNNING) {
                messages.send(player, "workbench.recipe-locked-running", "recipe", recipe.get().name());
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
        messages.send(player, removing ? "workbench.favorite-removed" : "workbench.favorite-added",
                "recipe", recipe.name());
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
        messages.send(player, "workbench.favorite-moved", "recipe", recipe.name(),
                "position", moved.favorites().indexOf(recipe.id()) + 1);
        return true;
    }

    private Recipe favoriteTarget(Player player, WorkbenchSession session, String recipeId) {
        if (session == null) {
            messages.send(player, "workbench.not-open");
            return null;
        }
        var recipe = session.recipes().stream().filter(r -> r.id().equalsIgnoreCase(recipeId)).findFirst();
        if (recipe.isEmpty()) {
            messages.send(player, "workbench.unknown-recipe", "recipe", recipeId);
        }
        return recipe.orElse(null);
    }

    private boolean favoritesFull(Player player, WorkbenchSession session) {
        int max = config.layout(session.placed().station().profession()).production().quick().size();
        if (session.quick().favorites().stream().filter(id -> session.recipes().stream()
                .anyMatch(r -> r.id().equals(id))).count() < max) {
            return false;
        }
        messages.send(player, "workbench.favorite-full", "max", max);
        return true;
    }

    /** 메모리에 먼저 반영하고 비동기로 저장한 뒤 화면을 갱신한다. */
    private void saveQuick(Player player, WorkbenchSession session, QuickAccess access) {
        quick.save(session, access);
        refresh(player, session);
    }

    /** 생산 시작. 바로 시작할 수 없는 조건(재료·공간·도구·잔액)이면 이유를 알리고 시작하지 않는다. */
    public boolean start(Player player) {
        var session = sessions.get(player.getUniqueId());
        if (session == null) {
            messages.send(player, "workbench.not-open");
            return false;
        }
        var recipe = session.production().recipe();
        if (recipe.isEmpty()) {
            messages.send(player, "workbench.no-recipe");
            return false;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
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
            messages.send(player, blocked.get() == StopReason.NO_PROTECTION ? "workbench.blueprint.protect-none"
                    : "workbench.stop." + key(blocked.get()));
            session.production().refuse(blocked.get());
            refresh(player, session);
            return false;
        }
        boolean wasRunning = session.production().state() == Production.State.RUNNING;
        session.production().start();
        session.production().cycleTicks(session.cycleTicks(recipe.get()));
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
        messages.send(player, "workbench.click.armed", "recipe", recipe.name(),
                "clicks", session.clicks().required());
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
     * @param placed 클릭한 블록의 작업대
     * @param at     클릭한 블록. 내가 연 작업대가 아니면(같은 종류의 옆 작업대 포함) 무시한다
     * @return 이 클릭을 처리했으면 true (호출자가 이벤트를 취소한다)
     */
    public boolean click(Player player, WorkbenchConfig.Placed placed, Location at) {
        var session = sessions.get(player.getUniqueId());
        if (session == null || !session.clickCooking() || !session.placed().station().id().equals(placed.station().id())
                || session.production().state() != Production.State.RUNNING) {
            return false;
        }
        var mine = bench(placed, session.anchor());
        if (!mine.isEmpty() && !mine.equals(bench(placed, at))) {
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
            }
        }
        return true;
    }

    /** 진행 재료와 현재 클릭 횟수 (액션바). */
    private void clickStatus(Player player, WorkbenchSession session, Recipe recipe) {
        var materials = WorkbenchMaterials.of(recipe, stock(player, session).owned(), this::look);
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
            messages.send(player, "workbench.not-open");
            return false;
        }
        boolean on = session.toggleProtect();
        boolean none = on && blueprintStatus(player, session).filter(status -> status.tickets() == 0).isPresent();
        messages.send(player, none ? "workbench.blueprint.protect-none"
                : on ? "workbench.blueprint.protect-on" : "workbench.blueprint.protect-off");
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
        if (session.stock() != null) {
            // 화면을 닫기 전에 투입물을 정리한다 (화면 닫힘 이벤트가 칸을 건드리기 전에). 접속이 끊겼거나 죽어 있으면 기록이 남는다.
            journal.release(player, playerId, session.placed().station().id(), session.stock());
            session.stock(null);
        }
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
        tasks.async(() -> {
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
        var stock = stock(player, session);
        var work = session.work();
        var random = ThreadLocalRandom.current();
        boolean success;
        CycleResult result;
        var produced = new java.util.TreeMap<String, Integer>(); // 도감에 남길, 실제로 지급한 산출물
        if (recipe.rewardTable()) {
            // 보상표(재활용): 대상·망치는 결과와 관계없이 소모하고, 보상마다 독립 판정한 것만 준다. 하나라도 얻으면 성공.
            var got = CraftRoll.rollRewards(recipe, session.rewardBonus(), random);
            stock.take(recipe.inputs());
            var doubled = work.doubled(got, random);
            var given = receivable(stock, doubled) ? doubled : got;
            give(stock, given);
            success = !got.isEmpty();
            result = success ? CycleResult.succeeded(given) : CycleResult.failed(recipe.inputs(), recipe.inputs());
        } else if (CraftRoll.roll(recipe, session.successRate(recipe),
                buffProtection ? work.value(WorkBuffs.Part.PROTECT) : 0, random) instanceof CraftRoll.Outcome.Failure failure) {
            success = false;
            if (!failure.destroy().isEmpty()) {
                stock.take(failure.destroy());
            }
            result = CycleResult.failed(recipe.inputs(), failure.destroy());
        } else {
            success = true;
            stock.take(CraftRoll.consumed(recipe.inputs(), work.value(WorkBuffs.Part.KEEP), random));
            produced.putAll(giveProducts(session, stock, recipe, work, random));
            result = CycleResult.succeeded(produced);
        }
        recipe.tool().ifPresent(tool -> items.wearTool(player, tool));
        if (CraftRoll.hammerConsumed(recipe, success, work.value(WorkBuffs.Part.PROTECT_TOOL), random)) {
            var hammer = recipe.hammer().orElseThrow().item();
            CustomItems.take(player, new HashMap<>(Map.of(hammer, 1)));
            if (!success) {
                result = result.alsoLost(hammer, 1);
            }
        }
        if (recipe.blueprint().isPresent() && items.useBlueprint(player, session, recipe, success)) {
            result = result.blueprintLost(recipe.blueprint().get());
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
        showResult(player, session, result);
        // 세부 {@code <레시피 ID>:<1회 생산 틱 수>} (시간 배율 적용): 생산 횟수 x 틱으로 작업대에서 보낸 시간을 계산한다
        events.record(player, success ? "craft_ok" : "craft_fail", recipe.id() + ":" + session.production().cycleTicks());
        session.production().cycleTicks(session.cycleTicks(recipe)); // 다음 주기부터 지금 버프로 줄인 시간을 쓴다
        int xp = work.experience(success ? recipe.successXp() : recipe.failureXp());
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

    /** 결과를 화면에 알리고, 잠시 뒤 다음 결과가 오지 않았으면 원래 표시로 돌린다. */
    private void showResult(Player player, WorkbenchSession session, CycleResult result) {
        session.result(result);
        session.view().finished(player, session, result);
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (session.result().orElse(null) == result) {
                session.result(null);
                if (sessions.get(player.getUniqueId()) == session) {
                    refresh(player, session);
                }
            }
        }, RESULT_TICKS);
    }

    /**
     * 성공 산출물을 준다 (core/buffs.md): 추가 획득으로 기본 결과물 1개를 더한 뒤 종류마다 2배를 판정한다. 요리의 추가 획득은
     * 완성 음식만이고 석탄·그릇을 1개씩 더 쓴다 (COOK-REQ-044). 늘어난 수량을 받을 자리가 없으면 기본 수량만 준다.
     *
     * @return 실제로 지급한 산출물
     */
    private Map<String, Integer> giveProducts(WorkbenchSession session, WorkbenchStock stock, Recipe recipe, WorkBuffs work,
                                              RandomGenerator random) {
        var items = new LinkedHashMap<>(recipe.maxOutputs());
        Map<String, Integer> extraInputs = Map.of();
        if (work.extra(random)) {
            if (session.profession().license() == LicenseType.COOKING) {
                var batch = extraCooking.apply(recipe).filter(extra -> stock.has(extra.inputs()));
                if (batch.isPresent()) {
                    extraInputs = batch.get().inputs();
                    batch.get().outputs().forEach((id, amount) -> items.merge(id, amount, Integer::sum));
                }
            } else {
                items.merge(items.firstEntry().getKey(), 1, Integer::sum);
            }
        }
        var bonus = work.doubled(items, random);
        recipe.returns().forEach((id, amount) -> bonus.merge(id, amount, Integer::sum)); // 돌려받는 그릇은 늘지 않는다
        var base = recipe.successItems();
        if (bonus.equals(base) || !receivable(stock, bonus)) {
            give(stock, base);
            return base;
        }
        if (!extraInputs.isEmpty()) {
            stock.take(extraInputs);
        }
        give(stock, bonus);
        return bonus;
    }

    private static boolean receivable(WorkbenchStock stock, Map<String, Integer> items) {
        return stock.canReceive(WorkbenchItems.stacks(items).toArray(ItemStack[]::new));
    }

    private static void give(WorkbenchStock stock, Map<String, Integer> items) {
        WorkbenchItems.stacks(items).forEach(stock::give);
    }

    /**
     * 고른 레시피로 지금 한 주기를 시작할 수 없는 이유 (조리대 화면이 시작 전에 안내하려고 쓴다). 레시피를 고르지 않았거나 세션이
     * 없으면 비어 있다. 아무것도 바꾸지 않고 메시지도 보내지 않는다.
     */
    public Optional<StopReason> blockedReason(Player player) {
        var session = sessions.get(player.getUniqueId());
        return session == null ? Optional.empty()
                : session.production().recipe().flatMap(recipe -> blocker(player, session, recipe));
    }

    /** {@link #blockedReason}과 같은 확인으로 모자란 것을 모두 돌려준다 (시작 버튼 설명). */
    public List<StopReason> blockedReasons(Player player) {
        var session = sessions.get(player.getUniqueId());
        return session == null ? List.of()
                : session.production().recipe().map(recipe -> blockers(player, session, recipe)).orElse(List.of());
    }

    private Optional<StopReason> blocker(Player player, WorkbenchSession session, Recipe recipe) {
        return blockers(player, session, recipe).stream().findFirst();
    }

    /** 지금 한 주기를 할 수 없는 이유, 먼저 알릴 것부터. 이용료는 잔액만 본다 (실제 출금은 주기에서). */
    private List<StopReason> blockers(Player player, WorkbenchSession session, Recipe recipe) {
        var reasons = new ArrayList<StopReason>();
        if (recipe.tool().isPresent() && items.findTool(player, recipe.tool().get().item()) == null) {
            reasons.add(StopReason.NO_TOOL);
        }
        if (recipe.hammer().isPresent() && !CustomItems.has(player, Map.of(recipe.hammer().get().item(), 1))) {
            reasons.add(StopReason.NO_HAMMER);
        }
        if (recipe.blueprint().isPresent()) {
            var rules = session.profession().blueprint().orElseThrow();
            if (blueprints.candidates(player, recipe.blueprint().get(), rules.chances()).isEmpty()) {
                reasons.add(StopReason.NO_BLUEPRINT);
            }
            // 보호권을 켜 두고 보호권이 없으면, 모르는 사이 도면 기회를 잃지 않도록 멈춘다.
            if (session.protect() && !CustomItems.has(player, Map.of(rules.protectionItem(), 1))) {
                reasons.add(StopReason.NO_PROTECTION);
            }
        }
        var stock = stock(player, session);
        if (!stock.has(recipe.inputs())) {
            reasons.add(StopReason.NO_MATERIALS);
        }
        // 성공하면 결과물만, 실패하면 기회가 준 도면 1장만 받으므로 따로 확인한다 (QA C-5 참고).
        if (!stock.canReceive(WorkbenchItems.outputs(recipe).toArray(ItemStack[]::new))
                || items.wornBlueprint(player, session, recipe).filter(worn -> !CustomItems.canReceive(player, worn)).isPresent()) {
            reasons.add(StopReason.NO_SPACE);
        }
        if (recipe.fee() > 0) {
            var economy = economy();
            if (economy == null || !economy.has(player, recipe.fee())) {
                reasons.add(StopReason.NO_MONEY);
            }
        }
        return reasons;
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
        tasks.async(() -> JdbcTransaction.run(database, c -> treasury.deposit(c, account, fee, TreasuryTypes.Kind.DEPOSIT, ref,
                "workbench", recipe.profession() + " " + recipe.id(), System.currentTimeMillis())), ignored -> {},
                () -> plugin.getLogger().severe("작업대 이용료 국고 기록 실패(플레이어 출금은 완료): ref=" + ref
                        + ", account=" + account + ", amount=" + fee));
        return true;
    }

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        return registration == null ? null : registration.getProvider();
    }

    private void grantXp(WorkbenchSession session, int xp) {
        var id = session.playerId();
        var license = session.profession().license();
        // 현재 등급의 승급 기준까지만 쌓인다(ProfessionBootstrap에서 상한 등록). 장착 해제면 false
        tasks.async(() -> JdbcTransaction.run(database, c -> progress.addExperience(c, id, license, xp)), added -> {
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
            messages.send(player, "workbench.stop." + key(reason));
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
        materials.put(session.playerId(), WorkbenchMaterials.of(recipe.get(), stock(player, session).owned(), this::look));
    }

    /** 이 세션이 쓰는 보관처의 아이템 ID별 보유 수량 (메인 스레드). */
    public Map<String, Integer> owned(Player player, WorkbenchSession session) {
        return stock(player, session).owned();
    }

    /** 올려 둔 것과 가방의 것을 합친 아이템 ID별 수량 (메인 스레드). */
    public Map<String, Integer> ownedWithBag(Player player, WorkbenchSession session) {
        if (session.stock() == null) {
            return owned(player, session);
        }
        var all = new HashMap<>(session.stock().owned());
        WorkbenchItems.ownedCounts(player).forEach((id, count) -> all.merge(id, count, Integer::sum));
        return all;
    }

    /** 아이템의 표시 이름 (꾸밈 없는 글자, 메인 스레드). */
    public String itemName(String id) {
        return look(id).name();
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
}
