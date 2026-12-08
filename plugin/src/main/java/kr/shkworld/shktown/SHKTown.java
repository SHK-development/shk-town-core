package kr.shkworld.shktown;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import kr.shkworld.shktown.command.admin.LicenseCommands;
import kr.shkworld.shktown.command.admin.MarketCommands;
import kr.shkworld.shktown.command.admin.ServerCommands;
import kr.shkworld.shktown.command.admin.TransactionCommands;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.integration.meoweco.MeowEcoReceiptPayments;
import kr.shkworld.shktown.persistence.economy.ShutdownLedger;
import kr.shkworld.shktown.service.economy.ShutdownRecords;
import kr.shkworld.shktown.service.economy.TransactionRecoveryService;
import kr.shkworld.shktown.service.license.LifeLicenseGrant;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;
import kr.shkworld.shktown.service.license.TutorialLicenseGrantService;
import kr.shkworld.shktown.core.license.TutorialLicenseGrantSettings;
import kr.shkworld.shktown.core.license.ProfessionalSlotSettings;
import kr.shkworld.shktown.service.license.PromotionRecovery;
import kr.shkworld.shktown.service.license.PromotionService;
import kr.shkworld.shktown.integration.customcrops.FarmingGuard;
import kr.shkworld.shktown.integration.customfishing.FishingGuard;
import kr.shkworld.shktown.listener.living.ResourceNodeListener;
import kr.shkworld.shktown.core.market.MarketProtection;
import kr.shkworld.shktown.persistence.market.MarketSchema;
import kr.shkworld.shktown.service.market.ShopBreaker;
import kr.shkworld.shktown.persistence.market.TripMarker;
import kr.shkworld.shktown.integration.ultimateshop.ProtectionGate;
import kr.shkworld.shktown.integration.ultimateshop.UltimateShopGuard;
import kr.shkworld.shktown.service.SafeShutdown;
import kr.shkworld.shktown.core.common.ServiceGate;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;

public class SHKTown extends JavaPlugin {
    private static final String TUTORIAL_GRANT_PATH = "license.life.tutorial-grant";
    private static final String PROFESSIONAL_SLOTS_PATH = "license.professional.slots";
    private HikariDataSource licenseDatabase;
    private TutorialLicenseGrantService tutorialGrants;
    private ResourceNodeListener livingJobs;
    /** CustomFishing이 있으면 Core 시작 초기에 등록하는 낚시 보상 차단기 (FISHING-REQ-012). 없으면 null. */
    private FishingGuard fishingGuard;
    private FarmingGuard farmingGuard;
    private static final long SWEEP_PERIOD_TICKS = 20L * 60 * 10;
    private static final long MARKET_SYNC_PERIOD_TICKS = 20L * 60;
    private MarketProtection marketProtection;
    private ShopBreaker shopBreaker;
    private static final int DEFAULT_DRAIN_TIMEOUT_SECONDS = 30;
    private static final int MAX_DRAIN_TIMEOUT_SECONDS = 600;
    private final ServiceGate gate = new ServiceGate();
    /** 승급과 점검이 공유하는 진행 중 거래 목록. DB·MeowEco 준비 전이면 null. */
    private InFlightTransactions inFlight;
    private ShutdownLedger ledger;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        ledger = new ShutdownLedger(getDataFolder().toPath().resolve("shutdown-records"));
        // 안전 종료는 DB·설정 오류와 무관하게 항상 쓸 수 있어야 한다.
        enableSafeShutdown();
        // 상점 보호는 다른 초기화보다 먼저, 그와 독립적으로 켠다 (DB·설정 오류와 무관하게 접속 조건·거래 차단 유지).
        enableMarketProtection();
        // 낚시 차단기도 다른 초기화와 무관하게 먼저 켠다: 이후 초기화가 실패하면 CustomFishing 보상이 막힌 채로 남는다.
        if (getServer().getPluginManager().isPluginEnabled("CustomFishing")) {
            fishingGuard = FishingGuard.register(this);
        }
        // 농사 차단기도 같다: 초기화가 실패하면 CustomCrops 심기·수확이 막힌 채로 남는다 (farming.md).
        if (getServer().getPluginManager().isPluginEnabled("CustomCrops")) {
            farmingGuard = FarmingGuard.register(this);
        }

        try {
            var tutorialSection = requireSection(TUTORIAL_GRANT_PATH);
            var tutorialSettings =
                    TutorialLicenseGrantSettings.from(tutorialSection.getValues(false));

            var slotSection = requireSection(PROFESSIONAL_SLOTS_PATH);
            new ProfessionalSlotSettings(
                    requireInt(slotSection, "base"),
                    requireInt(slotSection, "maximum")
            );

            connectTutorialGrants(tutorialSettings);
        } catch (IllegalArgumentException e) {
            getLogger().severe("config.yml 설정 오류: " + e.getMessage());
            disableUnlessGuardingShop();
        } catch (SQLException | IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "생활 라이센스 DB를 초기화하지 못했습니다.", e);
            disableUnlessGuardingShop();
        }
    }

    /**
     * Core가 꺼지면 상점 보호(거래 차단·접속 조건)도 함께 사라진다. UltimateShop이 있으면 Core를 유지한다. 차단기 DB를
     * 준비하지 못했으면 상점 거래는 차단 상태(fail-closed)이고, 준비했으면 상점 보호는 정상 동작한다. 오류 이후의 다른
     * Core 기능은 초기화되지 않은 채 비활성이다.
     */
    private void disableUnlessGuardingShop() {
        if (marketProtection.status() == MarketProtection.Status.NOT_REQUIRED) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getLogger().severe("상점 보호를 유지하려고 Core를 끄지 않습니다. 오류 이후의 Core 기능은 비활성입니다."
                + " 상점 차단기 DB 상태: " + (shopBreaker.snapshot().loaded() ? "확인됨" : "미확인(상점 거래 차단)"));
    }

    /** /shkstop과 신규 접속 차단. 대기 조건은 플레이어 DB 작업과 진행 중 거래 (operations.md). */
    private void enableSafeShutdown() {
        int seconds = getConfig().getInt("shutdown.drain-timeout-seconds", DEFAULT_DRAIN_TIMEOUT_SECONDS);
        if (seconds < 1 || seconds > MAX_DRAIN_TIMEOUT_SECONDS) {
            getLogger().warning("shutdown.drain-timeout-seconds는 1~" + MAX_DRAIN_TIMEOUT_SECONDS + " 사이여야 합니다 ("
                    + seconds + "). 기본값 " + DEFAULT_DRAIN_TIMEOUT_SECONDS + "초를 씁니다.");
            seconds = DEFAULT_DRAIN_TIMEOUT_SECONDS;
        }
        var shutdown = new SafeShutdown(this, gate, Clock.systemUTC(), Duration.ofSeconds(seconds),
                new SafeShutdown.Workload() {
                    @Override
                    public int pendingTasks() {
                        return livingJobs == null ? 0 : livingJobs.pendingTasks();
                    }

                    @Override
                    public List<String> unfinished() {
                        return inFlight == null ? List.of()
                                : inFlight.snapshot().entrySet().stream()
                                        .map(e -> e.getKey() + " " + e.getValue().stage() + "/" + e.getValue().materials())
                                        .sorted().toList();
                    }
                });
        shutdown.enable();
        new ServerCommands(this, shutdown).enable();
    }

    /** UltimateShop이 있으면 보호를 켜고(실패 시 FAILED), 접속 조건·상태 점검·명령·DB 재시도를 항상 등록한다. */
    private void enableMarketProtection() {
        var logger = getLogger();
        shopBreaker = new ShopBreaker(new TripMarker(getDataFolder().toPath().resolve("market-breaker.trip")),
                Clock.systemUTC(), () -> marketProtection.healthy(), UUID::randomUUID, logger);
        var shop = getServer().getPluginManager().getPlugin("UltimateShop");
        BooleanSupplier listening = () -> true;
        if (shop == null) {
            marketProtection = MarketProtection.notRequired();
            logger.info("UltimateShop이 없어 상점 보호를 켜지 않습니다.");
        } else {
            var vault = getServer().getServicesManager().getRegistration(Economy.class) != null;
            var problem = MarketProtection.startupProblem(shop.getPluginMeta().getVersion(), vault);
            marketProtection = problem.map(MarketProtection::failed).orElseGet(MarketProtection::active);
            if (marketProtection.needsGuard()) {
                // FAILED여도 등록한다: 이때 리스너는 bypass 계정을 포함해 모든 거래를 취소한다 (MARKET-DEC-007).
                try {
                    var guard = new UltimateShopGuard(this, shopBreaker, marketProtection, gate);
                    guard.enable();
                    if (marketProtection.guarding()) {
                        listening = guard::registered;
                        logger.info("UltimateShop " + MarketProtection.SUPPORTED_VERSION + " 상점 보호를 켰습니다 (DB 상태 확인 전까지 거래 차단).");
                    } else {
                        logger.warning("상점 보호 기능 비정상: 모든 상점 거래를 취소하는 리스너만 등록했습니다.");
                    }
                } catch (RuntimeException | LinkageError e) {
                    logger.log(Level.SEVERE, "상점 보호 리스너를 등록하지 못했습니다 (보호 비정상이면 bypass 계정의 거래를 막을 수 없음).", e);
                    marketProtection.fail("보호 리스너 등록 실패: " + e);
                }
            }
        }
        new ProtectionGate(this, marketProtection, shop, listening).enable();
        new MarketCommands(this, shopBreaker, marketProtection).enable();
        getServer().getScheduler().runTaskTimerAsynchronously(this, () -> {
            try {
                shopBreaker.sync();
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.WARNING, "상점 차단기 DB 동기화 실패 (상점 거래 차단 유지, 1분 후 재시도)", e);
            }
        }, MARKET_SYNC_PERIOD_TICKS, MARKET_SYNC_PERIOD_TICKS);
    }

    /** 차단기 DB 준비. 실패해도 다른 기능은 계속 초기화하고, 상점 거래는 차단 상태로 남는다. */
    private void attachMarketDatabase() {
        try {
            MarketSchema.initialize(licenseDatabase);
            shopBreaker.attach(licenseDatabase);
            getServer().getScheduler().runTaskAsynchronously(this, () -> {
                try {
                    shopBreaker.sync();
                    getLogger().info("상점 차단기 상태 확인: " + shopBreaker.snapshot().state()
                            + " v" + shopBreaker.snapshot().version());
                } catch (SQLException | RuntimeException e) {
                    getLogger().log(Level.SEVERE, "상점 차단기 상태를 읽지 못했습니다 (상점 거래 차단, 1분마다 재시도)", e);
                }
            });
        } catch (SQLException | IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "상점 차단기 테이블을 준비하지 못했습니다. 상점 거래는 차단 상태로 남습니다.", e);
        }
    }

    private void connectTutorialGrants(TutorialLicenseGrantSettings settings) throws SQLException, IOException {
        String jdbcUrl = getConfig().getString("database.jdbc-url", "").trim();
        if (jdbcUrl.isEmpty()) {
            getLogger().warning("database.jdbc-url 설정이 비어 있습니다. 튜토리얼 라이센스 지급을 시작하지 않습니다.");
            if (marketProtection.status() != MarketProtection.Status.NOT_REQUIRED) {
                getLogger().severe("DB가 설정되지 않아 상점 차단기 상태를 읽을 수 없습니다. 상점 거래는 차단 상태로 남습니다.");
            }
            return;
        }

        var config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(getConfig().getString("database.username", ""));
        config.setPassword(getConfig().getString("database.password", ""));
        config.setConnectionTimeout(5_000);
        config.addDataSourceProperty("connectTimeout", 5_000);
        config.addDataSourceProperty("socketTimeout", 10_000);

        licenseDatabase = new HikariDataSource(config);
        attachMarketDatabase();
        LifeLicenseSchema.initialize(licenseDatabase);
        EconomySchema.initialize(licenseDatabase);
        var licenses = new LifeLicenseRepository();
        tutorialGrants = new TutorialLicenseGrantService(licenseDatabase, licenses, settings);
        // 농사·도축처럼 튜토리얼로 주지 않는 생활 라이센스의 운영진 테스트 지급 (POLICIES-POL-022, farming.md DEC-008).
        new LicenseCommands(this, licenseDatabase, new LifeLicenseGrant(licenses)).enable();
        var plugins = getServer().getPluginManager();
        var currency = getConfig().getString("economy.currency", "").trim();
        var payments = receiptPayments(currency);
        boolean verified = payments != null && receiptsVerified();
        // 승급(진행 중 등록)과 점검·관리자 해소(진행 중 확인)는 반드시 같은 목록을 공유한다.
        var journal = new EconomyTransactionRepository();
        inFlight = new InFlightTransactions();
        var records = new ShutdownRecords(licenseDatabase, journal, ledger, Clock.systemUTC());
        TransactionRecoveryService recovery = null;
        if (payments != null) {
            recovery = new TransactionRecoveryService(licenseDatabase, journal, payments, inFlight, Clock.systemUTC(),
                    verified);
            new TransactionCommands(this, recovery, new PromotionRecovery(licenseDatabase, recovery, licenses)).enable();
        }
        // S9 D2: 미검증 버전이면 자동 점검을 등록하지 않는다 (종료 기록 반영은 MeowEco를 부르지 않으므로 그대로).
        scheduleStartupChecks(records, verified ? recovery : null);
        // MythicMobs는 노드 직업(벌목·채광)만 필요하다. 낚시는 CustomFishing, 농사는 CustomCrops가 있을 때만 켠다.
        if (plugins.isPluginEnabled("CraftEngine") && plugins.isPluginEnabled("Vault")) {
            try {
                var promotions = !verified ? null : new PromotionService(journal, payments, licenses, inFlight,
                        Clock.systemUTC(), UUID::randomUUID);
                livingJobs = new ResourceNodeListener(this, licenseDatabase, licenses, promotions, currency, gate,
                        plugins.isPluginEnabled("MythicMobs"), fishingGuard, farmingGuard);
            } catch (IOException | SQLException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "생활 직업을 초기화하지 못했습니다.", e);
            }
        } else {
            getLogger().info("CraftEngine, Vault가 모두 있어야 생활 직업을 시작합니다.");
        }
    }

    /**
     * 영수증 결제를 쓸 수 있으면 어댑터, 아니면 null (승급·경제 관리 명령만 비활성, 다른 기능은 유지).
     * 없는 통화로 출금하면 모든 승급이 보류로 쌓이므로 등록 통화 ID와 정확히 같아야 한다.
     */
    /**
     * S9 M3·D2: MeowEco가 영수증 동작을 검증한 버전인가. 아니면 제한 모드: 신규 승급·자동 점검·거래 상태 변경(취소·승급
     * 확정)을 막고 조회(pending·inspect)만 허용한다. 판정표가 버전에 따라 달라지면 실제 출금된 거래를 취소할 수 있기 때문이다.
     */
    private boolean receiptsVerified() {
        var meowEco = getServer().getPluginManager().getPlugin("MeowEco");
        var version = meowEco == null ? null : meowEco.getPluginMeta().getVersion();
        if (MeowEcoReceiptPayments.supports(version)) {
            return true;
        }
        getLogger().severe("MeowEco 버전 " + version + "은(는) 영수증 동작을 검증한 " + MeowEcoReceiptPayments.SUPPORTED_VERSION
                + "이 아닙니다. 제한 모드: 라이선스 승급·자동 점검·거래 취소·승급 확정을 막고 /shktx pending·inspect만 허용합니다.");
        return false;
    }

    private MeowEcoReceiptPayments receiptPayments(String currency) {
        if (!getServer().getPluginManager().isPluginEnabled("MeowEco")) {
            getLogger().warning("MeowEco가 활성화되어 있지 않아 라이선스 승급과 경제 거래 관리 명령을 막습니다.");
            return null;
        }
        var payments = MeowEcoReceiptPayments.fromServer();
        if (currency.isEmpty() || !payments.hasCurrency(currency)) {
            getLogger().severe("economy.currency '" + currency
                    + "'가 MeowEco에 등록된 통화 ID와 정확히 일치하지 않습니다. 라이선스 승급과 경제 거래 관리 명령을 막습니다.");
            return null;
        }
        return payments;
    }

    /**
     * 시작 직후 종료 기록 반영(S9 H1)을 먼저 하고, 이어서 일관성 점검(보고만)과 자동 점검(T5), 이후 10분마다 자동 점검.
     * 마지막 갱신 후 10분이 지나야 대상이 되고 점검 주기도 10분이므로, 자동 처리까지는 보통 10~20분 걸린다. 진행 중
     * 거래는 건드리지 않는다. 영수증 결제를 쓸 수 없으면(recovery null) 종료 기록 반영만 한다.
     */
    private void scheduleStartupChecks(ShutdownRecords records, TransactionRecoveryService recovery) {
        var logger = getLogger();
        var scheduler = getServer().getScheduler();
        if (recovery == null) {
            scheduler.runTaskLaterAsynchronously(this, () -> importShutdownRecords(records), 100L);
            return;
        }
        scheduleSweeps(records, recovery, logger);
    }

    private void importShutdownRecords(ShutdownRecords records) {
        try {
            var report = records.importAll();
            if (!report.failures().isEmpty()) {
                getLogger().severe("종료 기록 반영 실패 (파일은 남겨 두고 다음 시작 때 다시 시도, 그 사이 해당 거래는 기존 점검·수동 복구 대상): "
                        + report);
            } else if (!report.empty()) {
                getLogger().warning("종료 기록 반영: " + report + " (보류 건은 /shktx pending)");
            }
        } catch (IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "종료 기록을 읽지 못했습니다 (파일은 남김): " + ledger.directory(), e);
        }
    }

    private void scheduleSweeps(ShutdownRecords records, TransactionRecoveryService recovery, java.util.logging.Logger logger) {
        var running = new AtomicBoolean();
        Runnable sweep = () -> {
            if (!running.compareAndSet(false, true)) {
                return;
            }
            try {
                var report = recovery.sweep();
                if (report.skipped()) {
                    logger.warning("경제 거래 자동 점검 건너뜀: MeowEco를 쓸 수 없음");
                } else if (report.held() > 0) {
                    logger.warning("경제 거래 자동 점검: " + report + " (보류 건은 /shktx pending)");
                } else if (report.examined() > 0) {
                    logger.info("경제 거래 자동 점검: " + report);
                }
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.SEVERE, "경제 거래 자동 점검 실패", e);
            } finally {
                running.set(false);
            }
        };
        var scheduler = getServer().getScheduler();
        scheduler.runTaskLaterAsynchronously(this, () -> {
            importShutdownRecords(records);
            try {
                for (var issue : recovery.consistency()) {
                    logger.warning("경제 거래 일관성 점검: " + issue);
                }
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.SEVERE, "경제 거래 일관성 점검 실패", e);
            }
            sweep.run();
        }, 100L);
        scheduler.runTaskTimerAsynchronously(this, sweep, SWEEP_PERIOD_TICKS, SWEEP_PERIOD_TICKS);
    }

    @Override
    public void onDisable() {
        recordUnfinishedTransactions();
        tutorialGrants = null;
        if (livingJobs != null) {
            livingJobs.close();
            livingJobs = null;
        }
        if (licenseDatabase != null) {
            licenseDatabase.close();
            licenseDatabase = null;
        }
    }

    /**
     * [메인, 비활성화 중] 끝나지 않은 거래의 ID·단계를 기다리지 않고 로컬 파일에 남긴다 (S9 H1·D1). DB와 콜백을 기다리지
     * 않는다. 이 시점 이후 결과 콜백(재료 차감 포함)은 실행되지 않으므로, 기록한 재료 상태는 다시 바뀌지 않는다.
     * 기록에 실패하면 그 거래들은 기존 점검·수동 복구(ECONOMY-DEC-013) 대상으로 남는다.
     */
    private void recordUnfinishedTransactions() {
        if (inFlight == null) {
            return;
        }
        var unfinished = inFlight.snapshot();
        if (unfinished.isEmpty()) {
            return;
        }
        try {
            var file = ledger.write(Clock.systemUTC().instant(), unfinished);
            getLogger().severe("끝나지 않은 경제 거래 " + unfinished.size() + "건을 종료 기록에 남겼습니다 (" + file.getFileName()
                    + "). 다음 시작 때 보류로 반영되며 관리자가 /shktx로 확인합니다: " + unfinished);
        } catch (IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "끝나지 않은 경제 거래를 종료 기록에 남기지 못했습니다. 이 거래들은 재료 차감 여부를"
                    + " 구분할 수 없어 수동 복구 대상입니다 (ECONOMY-DEC-013): " + unfinished, e);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("shktx")) {
            // 연결에 성공하면 TransactionCommands가 실행자를 바꾸므로 여기 오는 것은 비활성 상태뿐이다.
            sender.sendMessage("경제 거래 관리 기능이 활성화되어 있지 않습니다 (DB 설정·MeowEco·economy.currency 확인).");
            return true;
        }
        if (!command.getName().equals("shktown-tutorial-complete")) {
            sender.sendMessage("생활 직업 기능이 활성화되어 있지 않습니다.");
            return true;
        }
        if (!(sender instanceof ConsoleCommandSender)) {
            sender.sendMessage("튜토리얼 완료 명령은 서버 콘솔에서만 실행할 수 있습니다.");
            return true;
        }
        if (args.length != 1) {
            return false;
        }

        UUID playerId;
        try {
            playerId = UUID.fromString(args[0]);
            if (!playerId.toString().equalsIgnoreCase(args[0])) {
                return false;
            }
        } catch (IllegalArgumentException e) {
            return false;
        }

        var grants = tutorialGrants;
        if (grants == null) {
            sender.sendMessage("생활 라이센스 DB가 연결되어 있지 않습니다.");
            return true;
        }

        var logger = getLogger();
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            try {
                grants.grantInitialLicense(playerId);
                logger.info("튜토리얼 생활 라이센스 지급 확인: " + playerId);
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.SEVERE, "튜토리얼 생활 라이센스 지급 실패: " + playerId, e);
            }
        });
        return true;
    }

    private ConfigurationSection requireSection(String path) {
        var section = getConfig().getConfigurationSection(path);
        if (section == null) {
            throw new IllegalArgumentException(path + " 섹션이 필요합니다.");
        }
        return section;
    }

    private int requireInt(ConfigurationSection section, String key) {
        if (!section.isInt(key)) {
            throw new IllegalArgumentException(
                    section.getCurrentPath() + "." + key + "에는 정수가 필요합니다."
            );
        }
        return section.getInt(key);
    }
}
