package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.admin.ProfessionalAdminCommands;
import kr.shkworld.shktown.command.profession.ProfessionCommands;
import kr.shkworld.shktown.command.profession.ProfessionalLicenseCommands;
import kr.shkworld.shktown.command.workbench.WorkbenchCommands;
import kr.shkworld.shktown.config.cooking.CookingConfig;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.config.workbench.ClickBoardSettings;
import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalSlotSettings;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.integration.placeholder.WorkbenchPlaceholders;
import kr.shkworld.shktown.listener.profession.CertificateListener;
import kr.shkworld.shktown.listener.workbench.ClickCookingListener;
import kr.shkworld.shktown.listener.workbench.WorkbenchBlockGuard;
import kr.shkworld.shktown.listener.workbench.WorkbenchListener;
import kr.shkworld.shktown.listener.workbench.WorkbenchMenu;
import kr.shkworld.shktown.listener.workbench.WorkbenchViews;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.QuickAccessStorage;
import kr.shkworld.shktown.persistence.storage.WorkbenchCustodyStorage;
import kr.shkworld.shktown.persistence.license.ProfessionalLicenseSchema;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.service.license.ProfessionalLicenseService;
import kr.shkworld.shktown.service.license.PromotionService;
import kr.shkworld.shktown.service.profession.Certificates;
import kr.shkworld.shktown.service.workbench.ClickCookingBoard;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.logging.Level;

/**
 * 전문 직업(S16: 목공·제련, 재활용)과 공통 작업대. 전문 라이센스 테이블 생성, 자격증 장착, /목공·/제련, /전문라이센스, 작업대 엔진.
 * 직업 설정이 잘못되면 그 직업만 끈다 (다른 직업과 생활 직업은 영향 없음).
 */
public final class ProfessionBootstrap {
    /** S16에서 여는 전문 직업. 설정 파일은 {@code <라이센스ID>.yml}, 명령은 이름. */
    private static final Map<LicenseType, String> COMMANDS = Map.of(LicenseType.WOODWORKING, "목공",
            LicenseType.SMELTING, "제련", LicenseType.CRAFTING, "제작", LicenseType.RECYCLING, "재활용",
            LicenseType.THEFT, "절도", LicenseType.COOKING, "요리", LicenseType.APPRAISAL, "감정");

    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private WorkbenchEngine engine;
    /** 도마·믹싱볼 우클릭 투입 (COOK-REQ-010) */
    private ClickCookingBoard board;
    /** 요리 설정: 조리대·섭취 효과·추가 획득 분류 (cooking.yml을 읽지 못했으면 null) */
    private CookingConfig cooking;
    /** 알파 플레이 기록 (alpha-data.md). 섭취 효과를 켜기 전에 연결한다. */
    private kr.shkworld.shktown.service.alpha.PlayEvents events = kr.shkworld.shktown.service.alpha.PlayEvents.NONE;
    private boolean buffProtection;
    private ProfessionalProgressRepository progress;
    private ProfessionalLicenseService licenses;
    /** 켜진 전문 직업 (라이센스 ID → 설정). */
    private final Map<String, ProfessionConfig> professions = new LinkedHashMap<>();

    /**
     * 라이센스 수첩에 목공·제련 진행도를 올린다 (LICENSE-REQ-032). 생활 직업 상태 값과 같은 키를 쓴다.
     * 내려놓은 전문 라이센스는 미보유로 보인다. 메인 스레드에서 한 번 부른다.
     */
    public void registerStatus(kr.shkworld.shktown.service.living.LivingStatus status) {
        for (var license : new LicenseType[]{LicenseType.WOODWORKING, LicenseType.SMELTING}) {
            var profession = professions.get(license.getId());
            if (profession == null) {
                continue;
            }
            var rules = new HashMap<Integer, kr.shkworld.shktown.service.living.LivingStatus.Rule>();
            profession.promotions().forEach((grade, rule) -> rules.put(grade.number(),
                    new kr.shkworld.shktown.service.living.LivingStatus.Rule(rule.xp(), rule.price(), rule.materials())));
            var repository = progress;
            status.registerProfession(license, rules, (connection, player) -> repository.find(connection, player, license)
                    .filter(ProfessionalProgressRepository.Progress::owned)
                    .map(found -> new kr.shkworld.shktown.service.living.LivingStatus.Progress(found.grade().number(),
                            found.experience())));
        }
    }

    /** 경험치 상한이 등록된 전문 진행 저장소 (초과 경험치 보정 {@code /shkxp}에서 쓴다). */
    private kr.shkworld.shktown.service.license.ProfessionalSlotsFeed slotsFeed;

    /** 수첩 전문 탭 값 (`%shktown_pro_slots_*%`, LICENSE-REQ-033). */
    public kr.shkworld.shktown.service.license.ProfessionalSlotsFeed slotsFeed() {
        return slotsFeed;
    }

    /**
     * 요리 버프 연동 (COOK-REQ-042·044). 제작·가공·제련 성공률·파괴 방지와 요리 추가 획득이 판정하는 순간 값을 읽는다.
     * 버프가 없는 환경(null)이면 버프 없이 동작한다.
     */
    public void buffs(kr.shkworld.shktown.core.vitals.BuffLookup buffs) {
        if (engine == null) {
            return;
        }
        java.util.function.Function<kr.shkworld.shktown.core.workbench.Recipe,
                java.util.Optional<kr.shkworld.shktown.config.cooking.ExtraCooking.Batch>> extra =
                this.cooking == null ? recipe -> java.util.Optional.empty() : this.cooking::extraBatch;
        engine.buffs(buffs, buffProtection, extra);
    }

    /** 생활 도감 기록 창구 (core/life-dex.md): 요리 작업대 조리 결과를 기록한다. */
    public void dex(kr.shkworld.shktown.service.living.DexRecorder dex) {
        if (engine != null) {
            engine.dex(dex);
        }
    }

    public ProfessionalProgressRepository progress() {
        return progress;
    }

    /** 전문 라이센스 장착·슬롯 서비스. 공무직 기관장의 슬롯 점유(POLICIES-POL-106)가 연결한다. */
    public ProfessionalLicenseService licenses() {
        return licenses;
    }

    /** 켜진 전문 직업의 설정. 설정 오류로 꺼졌으면 비어 있다. */
    public java.util.Optional<ProfessionConfig> profession(LicenseType license) {
        return java.util.Optional.ofNullable(professions.get(license.getId()));
    }

    public ProfessionBootstrap(JavaPlugin plugin, DataSource database, PromotionService promotions, String currency,
                               ServiceGate gate, Messages messages, TreasuryStorage treasury,
                               ProfessionalSlotSettings slots, kr.shkworld.shktown.service.audit.AdminAudit audit,
                               kr.shkworld.shktown.config.location.LocationRefs refs)
            throws IOException, SQLException {
        this.plugin = plugin;
        ProfessionalLicenseSchema.initialize(database);
        var quickAccess = new QuickAccessStorage();
        quickAccess.initialize(database);
        var custody = new WorkbenchCustodyStorage();
        custody.initialize(database);
        this.tasks = new PlayerTasks(plugin, database);
        var progress = new ProfessionalProgressRepository();
        this.progress = progress;
        var licenses = new ProfessionalLicenseService(database, slots);
        this.licenses = licenses;

        CookingConfig cooking = null;
        for (var license : new LicenseType[]{LicenseType.WOODWORKING, LicenseType.SMELTING, LicenseType.CRAFTING,
                LicenseType.RECYCLING, LicenseType.THEFT, LicenseType.COOKING, LicenseType.APPRAISAL}) {
            try {
                var yaml = load(license.getId() + ".yml");
                if (license == LicenseType.COOKING) {
                    var loaded = CookingConfig.load(yaml);
                    // 버프 ID는 vitals.yml에 있어야 한다. 없으면 요리를 켜지 않는다 (COOK-REQ-040~045)
                    loaded.validateBuffs(kr.shkworld.shktown.config.vitals.VitalsConfig.load(load("vitals.yml")).buffs().keySet());
                    loaded.meals(); // 같은 음식 아이템을 두 레시피가 만드는 오류를 시작할 때 찾는다
                    cooking = loaded;
                    professions.put(license.getId(), cooking.profession());
                } else {
                    professions.put(license.getId(), ProfessionConfig.load(license, yaml));
                }
            } catch (IOException | InvalidConfigurationException | IllegalArgumentException e) {
                plugin.getLogger().log(Level.SEVERE, license.getId() + ".yml 설정 오류로 " + COMMANDS.get(license)
                        + "을(를) 끕니다: " + e.getMessage(), e instanceof IllegalArgumentException ? null : e);
            }
        }
        WorkbenchConfig workbenchConfig;
        var benchConfig = kr.shkworld.shktown.config.workbench.BenchConfig.NONE;
        var clickBoard = ClickBoardSettings.DEFAULT;
        try {
            var workbenchYaml = load("workbench.yml");
            workbenchConfig = WorkbenchConfig.load(workbenchYaml, refs);
            // 제작·가공·제련 파괴 방지 버프 반영 여부 (COOK-REQ-042 적용안이라 기본 꺼짐)
            buffProtection = workbenchYaml.getBoolean("buff-protection", false);
            try {
                benchConfig = kr.shkworld.shktown.config.workbench.BenchConfig.load(workbenchYaml);
            } catch (IllegalArgumentException e) { // 조리대 화면 설정 오류는 그 화면만 끄고 작업대는 기존 화면으로 연다
                plugin.getLogger().severe("workbench.yml 조리대 화면 설정 오류로 기존 작업대 화면을 씁니다: " + e.getMessage());
            }
            clickBoard = ClickBoardSettings.load(workbenchYaml.getConfigurationSection("click-board"),
                    warning -> plugin.getLogger().warning("workbench.yml " + warning));
        } catch (InvalidConfigurationException | IllegalArgumentException e) {
            plugin.getLogger().severe("workbench.yml 설정 오류로 작업대를 작업대 없이 시작합니다: " + e.getMessage());
            workbenchConfig = new WorkbenchConfig(2, 8, "treasury", Map.of());
        }
        this.cooking = cooking;
        if (cooking != null) {
            // 요리 레시피는 cooking.yml의 station 키로 조리대에 나뉜다 (오븐·프라이팬·냄비·믹서기)
            workbenchConfig = workbenchConfig.withRecipes(LicenseType.COOKING.getId(), cooking.stationRecipes());
            for (var station : cooking.activeStations()) {
                if (workbenchConfig.station(station).isEmpty()) {
                    plugin.getLogger().warning("workbench.yml에 요리 조리대 " + station + "이(가) 없어 이 조리대의 요리를 만들 수 없습니다.");
                }
            }
        }
        workbenchConfig.warnings().forEach(warning -> plugin.getLogger().warning("workbench.yml " + warning));

        // 경험치는 현재 등급의 승급 기준까지만 쌓는다 (2026-12-15 공동 검수, 개발자 지시)
        for (var profession : professions.values()) {
            var maximum = new java.util.EnumMap<kr.shkworld.shktown.core.license.ProfessionalGrade, Integer>(
                    kr.shkworld.shktown.core.license.ProfessionalGrade.class);
            profession.promotions().forEach((grade, rule) -> maximum.put(grade, rule.xp()));
            maximum.putAll(profession.experienceLimit());
            progress.limitExperience(profession.license(), maximum);
        }
        var byItem = new HashMap<String, ProfessionConfig>();
        professions.values().forEach(p -> byItem.put(p.certificateItem(), p));
        var certificates = new Certificates(byItem);
        var menu = new WorkbenchMenu(messages);
        engine = new WorkbenchEngine(plugin, workbenchConfig, professions, database, progress, treasury, quickAccess, custody,
                gate, messages);
        menu.bind(engine);
        engine.enable();

        var events = plugin.getServer().getPluginManager();
        var bench = new kr.shkworld.shktown.service.workbench.CookingBench(engine, benchConfig);
        var benchView = new kr.shkworld.shktown.listener.workbench.CookingBenchView(plugin, messages, engine, bench);
        var views = new WorkbenchViews(bench, menu, benchView);
        events.registerEvents(menu, plugin);
        events.registerEvents(benchView, plugin);
        events.registerEvents(new WorkbenchListener(engine, views, item -> certificates.profession(item).isPresent()), plugin);
        board = new ClickCookingBoard(plugin, engine, clickBoard, messages);
        board.enable();
        events.registerEvents(new ClickCookingListener(board, item -> certificates.profession(item).isPresent()), plugin);
        events.registerEvents(new WorkbenchBlockGuard(engine, messages), plugin);
        events.registerEvents(new CertificateListener(plugin, certificates, licenses, tasks, gate, messages), plugin);
        for (var profession : professions.values()) {
            new ProfessionCommands(plugin, profession, promotions, progress, certificates, tasks, gate, messages, currency,
                    type -> profession(type).map(ProfessionConfig::name).orElse(type.getId()))
                    .enable(COMMANDS.get(profession.license()));
        }
        // 슬롯 확장(크레딧 차감)용. 테이블 생성은 멱등이라 편의시설이 꺼져 있어도 확장이 동작한다.
        var credits = new kr.shkworld.shktown.persistence.credit.CreditStorage();
        credits.initialize(database);
        new ProfessionalLicenseCommands(plugin, licenses, professions, engine, tasks, gate, messages, credits).enable();
        slotsFeed = new kr.shkworld.shktown.service.license.ProfessionalSlotsFeed(plugin, tasks, licenses);
        slotsFeed.enable();
        new ProfessionalAdminCommands(plugin, database, licenses, progress, professions, certificates, engine, audit)
                .enable();
        new WorkbenchCommands(plugin, engine, views, messages).enable();
        if (events.isPluginEnabled("PlaceholderAPI")) {
            new WorkbenchPlaceholders(plugin, engine).register();
        }
        warnMissingItems(professions);
        plugin.getLogger().info("전문 직업 시작: " + String.join(", ", professions.keySet()) + ", 작업대 "
                + workbenchConfig.stations().size() + "종");
    }

    /** CraftEngine 아이템 로드 뒤 설정에 쓴 아이템 ID가 모두 있는지 확인한다 (없으면 경고만). */
    private void warnMissingItems(Map<String, ProfessionConfig> professions) {
        var ids = new LinkedHashSet<String>();
        for (var p : professions.values()) {
            ids.add(p.certificateItem());
            p.purchase().ifPresent(rule -> ids.addAll(rule.materials().keySet()));
            p.promotions().values().forEach(rule -> ids.addAll(rule.materials().keySet()));
            for (var r : p.recipes()) {
                if (!r.enabled()) {
                    continue;
                }
                ids.addAll(r.inputs().keySet());
                ids.addAll(r.outputs().keySet());
                r.rewards().forEach(reward -> ids.add(reward.item()));
                r.tool().ifPresent(t -> ids.add(t.item()));
                r.hammer().ifPresent(h -> ids.add(h.item()));
                r.blueprint().ifPresent(ids::add);
            }
            p.blueprint().ifPresent(rules -> ids.add(rules.protectionItem()));
        }
        if (ids.isEmpty()) {
            return;
        }
        CustomItems.afterItemsLoaded(plugin, ids.iterator().next(), () -> {
            var missing = new java.util.ArrayList<String>();
            for (var id : ids) {
                try {
                    CustomItems.create(id, 1);
                } catch (RuntimeException e) {
                    missing.add(id);
                }
            }
            if (!missing.isEmpty()) {
                // 요리처럼 아이템이 많은 직업도 로그 한 줄로 (아이템이 하나씩 추가되는 개발 중에 로그가 묻히지 않게)
                plugin.getLogger().warning("전문 직업 설정의 CraftEngine 아이템 " + missing.size() + "개가 없습니다 (이 아이템을 쓰는 구매·승급·레시피는 동작하지 않습니다): "
                        + String.join(", ", missing));
            }
        });
    }

    /** 서버 파일을 읽고 JAR의 새 기본 키를 점검한다 (QA N3, {@link kr.shkworld.shktown.config.ServerYaml}). */
    private YamlConfiguration load(String name) throws IOException, InvalidConfigurationException {
        return kr.shkworld.shktown.config.ServerYaml.load(plugin, name);
    }

    /** 알파 플레이 기록 창구를 연결한다: 작업대 생산과 요리 섭취 (alpha-data.md). {@link #enableEating}보다 먼저 부른다. */
    public void playEvents(kr.shkworld.shktown.service.alpha.PlayEvents events) {
        this.events = java.util.Objects.requireNonNull(events);
        engine.playEvents(events);
    }

    /**
     * 요리 섭취 효과를 켠다 (허기·갈증·버프·그릇 반환). 능력치가 꺼져 있거나 요리가 꺼져 있으면 켜지 않는다.
     * 능력치 서비스가 생활 직업 쪽에서 만들어지므로 둘이 준비된 뒤 SHKTown이 부른다.
     */
    public void enableEating(kr.shkworld.shktown.service.vitals.VitalsService vitals, Messages messages) {
        if (cooking == null || vitals == null) {
            plugin.getLogger().warning("요리 섭취 효과를 켜지 않습니다: " + (cooking == null ? "요리 설정이 꺼져 있음" : "능력치가 꺼져 있음"));
            return;
        }
        var meals = cooking.mealsExcept(vitals.restoreItems());
        plugin.getServer().getPluginManager().registerEvents(new kr.shkworld.shktown.listener.cooking.CookingEatListener(
                plugin, cooking.eating(), meals, vitals, messages, new java.util.Random(), events), plugin);
        plugin.getLogger().info("요리 섭취 효과 시작: 음식 " + meals.size() + "종");
    }

    /** 안전 종료 대기 조건 중 작업대의 비동기 기록 수. PlayerTasks 작업은 {@code PlayerTasks.pendingAll}이 센다. */
    public int workbenchPending() {
        return engine == null ? 0 : engine.pendingTasks();
    }

    public void close() {
        if (board != null) {
            board.disable();
        }
        if (engine != null) {
            engine.disable();
        }
    }
}
