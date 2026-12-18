package kr.shkworld.shktown;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import kr.shkworld.shktown.bootstrap.EconomyBootstrap;
import kr.shkworld.shktown.bootstrap.LivingBootstrap;
import kr.shkworld.shktown.bootstrap.MarketBootstrap;
import kr.shkworld.shktown.command.admin.LicenseCommands;
import kr.shkworld.shktown.command.admin.ServerCommands;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.license.ProfessionalSlotSettings;
import kr.shkworld.shktown.core.license.TutorialLicenseGrantSettings;
import kr.shkworld.shktown.core.market.MarketProtection;
import kr.shkworld.shktown.integration.customcrops.FarmingGuard;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.integration.customfishing.FishingGuard;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;
import kr.shkworld.shktown.persistence.schema.SchemaMigrationException;
import kr.shkworld.shktown.service.SafeShutdown;
import kr.shkworld.shktown.service.economy.SettlementGrants;
import kr.shkworld.shktown.service.license.LifeLicenseGrant;
import kr.shkworld.shktown.service.license.TutorialLicenseGrantService;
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
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/** 초기화 순서 조립과 종료 위임. 도메인별 초기화는 bootstrap 패키지가 맡는다. */
public class SHKTown extends JavaPlugin {
    private static final String TUTORIAL_GRANT_PATH = "license.life.tutorial-grant";
    private static final String PROFESSIONAL_SLOTS_PATH = "license.professional.slots";
    private static final int DEFAULT_DRAIN_TIMEOUT_SECONDS = 30;
    /** HikariCP 기본값과 같다. config.yml database.maximum-pool-size로 바꾼다. */
    private static final int DEFAULT_POOL_SIZE = 10;
    private static final int MAX_DRAIN_TIMEOUT_SECONDS = 600;
    private HikariDataSource licenseDatabase;
    /** 알파 플레이 데이터 수집. DB 연결을 닫기 전에 먼저 닫는다. */
    private kr.shkworld.shktown.bootstrap.AlphaDataBootstrap alphaData;
    private kr.shkworld.shktown.listener.theft.VendingTheft vendingTheft;
    private kr.shkworld.shktown.listener.pawn.Pawnshop pawnshop;
    private TutorialLicenseGrantService tutorialGrants;
    private TutorialLicenseGrantSettings tutorialGrantSettings;
    /** 정착 지원금. DB가 없거나 금액이 0이거나 준비에 실패하면 null(지급 안 함). */
    private SettlementGrants settlementGrants;

    private java.util.Collection<kr.shkworld.shktown.core.license.LicenseType> tutorialGrantTypes() {
        var settings = tutorialGrantSettings;
        return settings == null ? java.util.List.of() : settings.types();
    }
    private kr.shkworld.shktown.config.location.Locations locations;
    private LivingBootstrap livingJobs;
    private kr.shkworld.shktown.bootstrap.FacilityBootstrap facilities;
    private kr.shkworld.shktown.bootstrap.ProfessionBootstrap professions;
    /** 스마트폰 아이템. CraftEngine이 없거나 꺼져 있으면 null. 기절 판정은 공통 체력 병합 뒤 연결한다. */
    private kr.shkworld.shktown.listener.phone.Smartphone smartphone;
    /** 은행 (장부·송금). DB가 없거나 초기화에 실패하면 null. */
    private kr.shkworld.shktown.bootstrap.BankBootstrap bank;
    /** 프리미엄 상태·전용 엔더창고. 초기화에 실패하면 null. */
    private kr.shkworld.shktown.bootstrap.PremiumBootstrap premium;
    /** 추가 인벤토리 (크레딧 §3.다). 테이블을 만들지 못하면 null. */
    private kr.shkworld.shktown.listener.storage.ExtraInventory extraInventory;
    /** 폰 연락처·문자. 초기화에 실패하면 null. */
    private kr.shkworld.shktown.service.phone.PhoneContacts phoneContacts;
    /** 내비 (navigation.yml). */
    private kr.shkworld.shktown.service.navigation.Navigation navigation;
    private kr.shkworld.shktown.service.transit.TransitUse transitUse;
    /** 폰 배지: 받을 수 있는 선물 수. 선물함이 꺼져 있으면 null. */
    private kr.shkworld.shktown.service.gift.GiftBadge giftBadge;
    /** 폰 공지 (notices.yml). */
    private kr.shkworld.shktown.service.notice.Notices notices;
    /** 폰 알바 현황 (프리미엄 전용). 잠수 알바나 프리미엄이 꺼져 있으면 null. */
    private kr.shkworld.shktown.service.parttime.PartTimeBoard partTimeBoard;
    /** 크레딧 상점 (확장권·의료보험·도축 추가 도전권). 테이블을 만들지 못하면 null. */
    private kr.shkworld.shktown.command.credit.CreditShopCommands creditShop;
    private ProfessionalSlotSettings professionalSlots;
    /** CustomFishing이 있으면 Core 시작 초기에 등록하는 낚시 보상 차단기 (FISHING-REQ-012). 없으면 null. */
    private FishingGuard fishingGuard;
    private FarmingGuard farmingGuard;
    private final ServiceGate gate = new ServiceGate();
    private kr.shkworld.shktown.service.civil.CivilService civil;
    /** 경찰 조회 (시스템 범죄 인원 조건 등). 공무직이 꺼져 있으면 null. */
    private kr.shkworld.shktown.service.civil.PoliceService police;
    private kr.shkworld.shktown.service.medical.EmergencyDispatch emergency;
    private kr.shkworld.shktown.service.medical.MedicalTreatments treatments;
    private kr.shkworld.shktown.service.medical.UniformSpeedService uniformSpeed;
    private MarketBootstrap market;
    private EconomyBootstrap economy;
    /** 시작할 때 한 번만 읽는다 (옛 키 경고가 모듈마다 반복 출력되지 않게). */
    private Messages messages;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        messages = Messages.load(this);
        // 위치 레지스트리(locations.yml): 좌표를 쓰는 콘텐츠가 ref를 풀 수 있도록 다른 설정보다 먼저 읽는다.
        locations = new kr.shkworld.shktown.config.location.Locations(this);
        locations.reload();
        // NPC 위치 점검은 Citizens가 NPC를 불러온 뒤(기동이 끝난 다음 틱)에 한다.
        getServer().getScheduler().runTask(this, locations::checkNpcs);
        // 안전 종료 거절 문구 (채팅·액션바·상점 거절 사유가 모두 문자열로 쓴다)
        gate.refusal(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(messages.get("common.draining")));
        economy = new EconomyBootstrap(this);
        // 안전 종료는 DB·설정 오류와 무관하게 항상 쓸 수 있어야 한다.
        enableSafeShutdown();
        // 상점 보호는 다른 초기화보다 먼저, 그와 독립적으로 켠다 (DB·설정 오류와 무관하게 접속 조건·거래 차단 유지).
        market = new MarketBootstrap(this);
        market.enable(gate, messages);
        var dev = new kr.shkworld.shktown.command.admin.DevCommands(this,
                getConfig().getBoolean("dev-commands.enabled", false), () -> licenseDatabase);
        getCommand("shkdev").setExecutor(dev);
        getCommand("shkdev").setTabCompleter(dev);
        kr.shkworld.shktown.command.CommandTabs.register(this);
        // 바닐라 발전 과제·레시피 해금 차단 (POL-067). 서버 설정(spigot.yml '*')과 함께 쓴다. DB와 무관하게 켠다.
        getServer().getPluginManager().registerEvents(new kr.shkworld.shktown.listener.VanillaAdvancementBlocker(), this);
        // 아이템 안전 규칙(투척 금지·거래 불가 전달 차단)도 DB·설정 오류와 무관하게 켠다.
        getServer().getPluginManager().registerEvents(new kr.shkworld.shktown.listener.item.ItemSafetyListener(
                messages, getConfig().getBoolean("item-safety.block-player-drop", true),
                getConfig().getBoolean("item-safety.block-container-transfer", true)), this);
        // 폐기된 아이템 ID 바꾸기 (config.yml legacy-items). CraftEngine 아이템이라 CraftEngine이 있을 때만.
        if (getServer().getPluginManager().isPluginEnabled("CraftEngine")) {
            try {
                var legacy = new java.util.LinkedHashMap<String, String>();
                var section = getConfig().getConfigurationSection("legacy-items");
                if (section != null) {
                    for (var key : section.getKeys(false)) {
                        legacy.put(key, section.getString(key));
                    }
                }
                kr.shkworld.shktown.listener.item.LegacyItems.enable(this, legacy);
            } catch (IllegalArgumentException e) {
                getLogger().severe("설정 오류: " + e.getMessage());
            }
        }
        // 스마트폰 (smartphone.md). CraftEngine 아이템이므로 CraftEngine이 있을 때만 켠다.
        if (getServer().getPluginManager().isPluginEnabled("CraftEngine") && getConfig().getBoolean("phone.enabled", true)) {
            try {
                smartphone = new kr.shkworld.shktown.listener.phone.Smartphone(this, messages,
                        getConfig().getString("phone.item-id", "shktown:service_smartphone"),
                        getConfig().getString("ui.phone-menu", ""));
                smartphone.enable();
            } catch (RuntimeException e) {
                getLogger().log(Level.SEVERE, "스마트폰을 초기화하지 못했습니다.", e);
                smartphone = null;
            }
        }
        if (getServer().getPluginManager().isPluginEnabled("AxTrade")) {
            kr.shkworld.shktown.listener.item.AxTradeGuard.register(this, messages);
            kr.shkworld.shktown.listener.item.AxTradeLedger.register(this);
        }
        // 낚시 차단기도 다른 초기화와 무관하게 먼저 켠다: 이후 초기화가 실패하면 CustomFishing 보상이 막힌 채로 남는다.
        if (getServer().getPluginManager().isPluginEnabled("CustomFishing")) {
            fishingGuard = FishingGuard.register(this, messages);
        }
        // 농사 차단기도 같다: 초기화가 실패하면 CustomCrops 심기·수확이 막힌 채로 남는다 (farming.md).
        if (getServer().getPluginManager().isPluginEnabled("CustomCrops")) {
            farmingGuard = FarmingGuard.register(this, messages);
        }

        try {
            var tutorialSection = requireSection(TUTORIAL_GRANT_PATH);
            var tutorialSettings =
                    TutorialLicenseGrantSettings.from(tutorialSection.getValues(false));

            var slotSection = requireSection(PROFESSIONAL_SLOTS_PATH);
            var occupancy = new java.util.HashMap<String, Integer>();
            var occupancySection = getConfig().getConfigurationSection("license.professional.occupancy");
            if (occupancySection != null) {
                for (var key : occupancySection.getKeys(false)) {
                    occupancy.put(key, occupancySection.getInt(key));
                }
            }
            int slotBase = requireInt(slotSection, "base");
            int slotMaximum = requireInt(slotSection, "maximum");
            professionalSlots = new ProfessionalSlotSettings(slotBase, slotMaximum, occupancy,
                    expansionCredits(slotSection, slotBase, slotMaximum));

            connectTutorialGrants(tutorialSettings);
        } catch (SchemaMigrationException e) {
            getLogger().log(Level.SEVERE, "[DB] 스키마 이전을 끝내지 못해 DB 기능을 시작하지 않습니다 (실패한 이전은 기록하지 않아 다음 기동에 다시 시도): "
                    + e.getMessage(), e);
            disableUnlessGuardingShop();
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
        if (market.protection().status() == MarketProtection.Status.NOT_REQUIRED) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getLogger().severe("상점 보호를 유지하려고 Core를 끄지 않습니다. 오류 이후의 Core 기능은 비활성입니다."
                + " 상점 차단기 DB 상태: " + (market.breaker().snapshot().loaded() ? "확인됨" : "미확인(상점 거래 차단)"));
    }

    /** 폰 연락처·문자 (contacts.md). 설정값은 모두 임시값이다. */
    private kr.shkworld.shktown.service.phone.PhoneContacts startPhoneContacts() throws IOException, SQLException {
        var storage = new kr.shkworld.shktown.persistence.phone.PhoneStorage();
        storage.initialize(licenseDatabase);
        var config = getConfig();
        // 내용 칸이 VARCHAR(200)이라 길이 설정은 200을 넘을 수 없다.
        var settings = new kr.shkworld.shktown.service.phone.PhoneContacts.Settings(
                Math.max(1, config.getInt("phone.contacts.max", 50)),
                Math.max(1, config.getInt("phone.sms.max-stored", 100)),
                Duration.ofDays(Math.max(1, config.getInt("phone.sms.keep-days", 14))),
                Math.min(200, Math.max(1, config.getInt("phone.sms.max-length", 200))),
                Math.max(1, config.getInt("phone.sms.per-minute", 10)));
        var contacts = new kr.shkworld.shktown.service.phone.PhoneContacts(this, licenseDatabase,
                new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), storage, messages, settings,
                kr.shkworld.shktown.bootstrap.BankBootstrap.ZONE);
        contacts.enable();
        return contacts;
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
                        // PlayerTasks는 만들 때 자동으로 합산된다 (R1-⑦). 그 밖의 비동기 기록만 더한다.
                        return kr.shkworld.shktown.task.PlayerTasks.pendingAll(SHKTown.this)
                                + (facilities == null ? 0 : facilities.unsavedStorage())
                                + (premium == null ? 0 : premium.unsaved())
                                + (extraInventory == null ? 0 : extraInventory.unsaved())
                                + (professions == null ? 0 : professions.workbenchPending());
                    }

                    @Override
                    public List<String> unfinished() {
                        return economy.unfinished();
                    }
                });
        shutdown.enable();
        new ServerCommands(this, shutdown).enable();
    }

    /** 공통 체력의 사망 페널티를 경제에 연결한다 (영수증 검증된 MeowEco가 없거나 비율 0이면 페널티 없음). */
    private void connectDeathPenalty(String currency) {
        var health = livingJobs == null ? null : livingJobs.health();
        if (health == null) {
            return;
        }
        var percent = health.config().penaltyPercent();
        // 의료보험(POL-045): 사망 때 기본 인벤토리의 보험 1개를 쓰고 페널티를 면제한다 (크레딧 기획서 §3.마)
        kr.shkworld.shktown.service.health.DeathInsurance insurance = id -> {
            var player = getServer().getPlayer(id);
            return player != null && kr.shkworld.shktown.service.credit.LifeInsurance.consume(player);
        };
        var penalty = economy.deathPenalties(licenseDatabase, currency, percent, messages, insurance);
        if (penalty == null) {
            getLogger().warning("사망 페널티: 꺼짐 (비율 0이거나 영수증 출금을 쓸 수 없음)");
            return;
        }
        health.deathPenalty(penalty);
        getLogger().info("사망 페널티: 보유 돈의 " + percent.toPlainString() + "% [임시]");
    }

    /** 시청 전입 위치: 인라인 위치 또는 {ref: <지점 id>}. 없거나 ref를 풀 수 없으면 null (옮기지 않음, 풀 수 없으면 경고). */
    private org.bukkit.Location location(org.bukkit.configuration.ConfigurationSection section, String key) {
        return locations.refs().location(section, key, "config.yml cityhall.arrival." + key).orElse(null);
    }

    /** 신규 시민 전입 대기·심화 (CITYHALL-REQ-002·003). 켜지면 {@code /공무 안내 <이름>}을 붙인다. 기본 꺼짐. */
    private void enableCityHallArrivals(Map<String, kr.shkworld.shktown.command.civil.CivilCommands.Extension> civil) {
        var section = getConfig().getConfigurationSection("cityhall.arrival");
        if (section == null || !section.getBoolean("enabled", false)) {
            return;
        }
        try {
            var settings = new kr.shkworld.shktown.listener.cityhall.CityHallArrivals.Settings(true,
                    section.getLong("wait-seconds", 300) * 1000L, section.getLong("check-ticks", 20),
                    location(section, "waiting-location"), location(section, "advanced-location"),
                    section.getStringList("advanced-commands"), section.getStringList("guided-commands"));
            var storage = new kr.shkworld.shktown.persistence.cityhall.ArrivalStorage();
            storage.initialize(licenseDatabase);
            var staffPermission = getConfig().getString("cityhall.staff-permission", "shktown.civil.cityhall.duty");
            var arrivals = new kr.shkworld.shktown.listener.cityhall.CityHallArrivals(this, messages, settings, storage,
                    new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase),
                    kr.shkworld.shktown.listener.cityhall.CityHallHelp.staffOnDuty(staffPermission));
            arrivals.playEvents(alphaData.events());
            arrivals.enable();
            civil.put("안내", new kr.shkworld.shktown.command.civil.CivilCommands.Extension() {
                @Override
                public void run(org.bukkit.entity.Player player, String[] args) {
                    arrivals.guide(player, args);
                }

                @Override
                public List<String> complete(org.bukkit.entity.Player player, String prefix) {
                    return arrivals.waitingNames(prefix);
                }
            });
            getLogger().info("시청 전입: 대기 " + settings.waitMillis() / 1000 + "초");
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "시청 전입을 초기화하지 못했습니다 (cityhall.arrival·DB 확인).", e);
        }
    }

    /**
     * 시청 택시권 사용 (CITYHALL-REQ-016). 목적지는 전입 대기와 같은 cityhall.arrival.waiting-location(위치 레지스트리 ref 지원)이고,
     * 없으면 택시권은 안내만 한다. 근무 판정은 이동권과 같은 노드. 기본 꺼짐.
     */
    private void enableCityHallTaxi() {
        try {
            var hall = getConfig().getConfigurationSection("cityhall");
            var settings = kr.shkworld.shktown.config.cityhall.CityHallTaxiSettings.parse(
                    hall == null ? null : hall.getConfigurationSection("taxi"));
            if (!settings.enabled()) {
                return;
            }
            var arrival = hall.getConfigurationSection("arrival");
            var destination = arrival == null ? null : location(arrival, "waiting-location");
            if (destination == null) {
                getLogger().warning("시청 택시권: cityhall.arrival.waiting-location이 없어 택시권은 안내만 합니다.");
            }
            var taxi = new kr.shkworld.shktown.listener.cityhall.CityHallTaxi(this, messages, settings,
                    kr.shkworld.shktown.listener.cityhall.CityHallHelp.staffOnDuty(
                            hall.getString("staff-permission", "shktown.civil.cityhall.duty")),
                    new kr.shkworld.shktown.service.transit.SafeTeleportMover(this), destination);
            taxi.playEvents(alphaData.events());
            taxi.enable();
            getLogger().info("시청 택시권: 쿨다운 " + settings.cooldownMillis() / 1000 + "초 [임시]");
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, "시청 택시권을 초기화하지 못했습니다 (config.yml cityhall.taxi 확인).", e);
        }
    }

    /**
     * 시청 업무 물품 상점 (CITYHALL-REQ-013·014·018·019). 공무직이 꺼져 있거나 config.yml cityhall.shop이 공무직 설정과
     * 맞지 않으면 상점만 끈다. 기본은 꺼짐.
     */
    private void enableCityHallShop(kr.shkworld.shktown.persistence.treasury.TreasuryStorage treasury,
                                    kr.shkworld.shktown.listener.treasury.DeficitAlerts alerts) {
        try {
            var section = getConfig().getConfigurationSection("cityhall.shop");
            if (section == null || !section.getBoolean("enabled", false)) {
                return;
            }
            var settings = kr.shkworld.shktown.config.shop.ShopSettings.parse(section);
            enableAgencyShop(treasury, alerts, settings, kr.shkworld.shktown.persistence.shop.AgencyStockStorage.cityHall(),
                    kr.shkworld.shktown.service.shop.ShopPurchases.CITYHALL_REF_PREFIX,
                    kr.shkworld.shktown.listener.shop.AgencyShop.Profile.CITY_HALL);
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "시청 물품 상점을 초기화하지 못했습니다 (config.yml cityhall.shop·civil-service.yml·DB 확인).", e);
        }
    }

    /**
     * 119 창고 (MEDICAL-REQ-013·014·016). medical.yml {@code store}가 없거나 꺼져 있으면(기본) 만들지 않고, 공무직 설정과
     * 맞지 않으면 119 창고만 끈다.
     */
    private void enableMedicalStore(kr.shkworld.shktown.persistence.treasury.TreasuryStorage treasury,
                                    kr.shkworld.shktown.listener.treasury.DeficitAlerts alerts) {
        try {
            var section = kr.shkworld.shktown.config.ServerYaml.load(this, "medical.yml").getConfigurationSection("store");
            if (section == null || !section.getBoolean("enabled", false)) {
                return;
            }
            var settings = kr.shkworld.shktown.config.shop.ShopSettings.parse(section, "medical");
            enableAgencyShop(treasury, alerts, settings, kr.shkworld.shktown.persistence.shop.AgencyStockStorage.medical(),
                    kr.shkworld.shktown.service.shop.ShopPurchases.MEDICAL_REF_PREFIX,
                    kr.shkworld.shktown.listener.shop.AgencyShop.Profile.MEDICAL);
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "119 창고를 초기화하지 못했습니다 (medical.yml store·civil-service.yml·DB 확인).", e);
        }
    }

    /** 기관 물품 상점 공통 연결: 재고 테이블 준비와 주문·창고 명령 등록. */
    private void enableAgencyShop(kr.shkworld.shktown.persistence.treasury.TreasuryStorage treasury,
                                  kr.shkworld.shktown.listener.treasury.DeficitAlerts alerts,
                                  kr.shkworld.shktown.config.shop.ShopSettings settings,
                                  kr.shkworld.shktown.persistence.shop.AgencyStockStorage stock, String refPrefix,
                                  kr.shkworld.shktown.listener.shop.AgencyShop.Profile profile)
            throws IOException, SQLException {
        if (civil == null) {
            getLogger().severe(profile.logTag() + " 상점은 공무직이 켜져 있어야 합니다 (civil-service.yml 확인).");
            return;
        }
        stock.initialize(licenseDatabase);
        new kr.shkworld.shktown.listener.shop.AgencyShop(this, messages, gate, profile, settings, civil,
                new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase),
                new kr.shkworld.shktown.service.shop.ShopPurchases(treasury, stock, refPrefix), stock, alerts).enable();
        getLogger().info(profile.logTag() + " 상품 " + settings.catalog().products().size() + "종");
    }

    /** 공무직 근무 (T-CORE-028). civil-service.yml이 잘못되면 공무직만 끈다. */
    private void enableCivilService(kr.shkworld.shktown.persistence.treasury.TreasuryStorage treasury,
                                    kr.shkworld.shktown.listener.treasury.DeficitAlerts alerts,
                                    Map<String, kr.shkworld.shktown.command.civil.CivilCommands.Extension> extensions) {
        try {
            var yaml = kr.shkworld.shktown.config.ServerYaml.load(this, "civil-service.yml", "radio", "alert-levels",
                    "rank-quotas");
            var rules = kr.shkworld.shktown.config.civil.CivilConfig.parse(yaml);
            // 의료청 [의료] 물품은 본인 기본 인벤토리·장비 칸에서만 옮긴다 (MEDICAL-REQ-014)
            kr.shkworld.shktown.service.item.Untradable.ownInventoryOnly(rules.ownInventoryOnlyItems());
            var channels = kr.shkworld.shktown.service.civil.CivilRadio.parse(yaml.getConfigurationSection("radio"), rules);
            var alertLevels = kr.shkworld.shktown.service.civil.CivilAlert.parse(yaml.getConfigurationSection("alert-levels"),
                    rules);
            var rankQuotas = kr.shkworld.shktown.command.civil.CivilCommands.parseRankQuotas(
                    yaml.getConfigurationSection("rank-quotas"), rules);
            var storage = new kr.shkworld.shktown.persistence.civil.CivilStorage();
            storage.initialize(licenseDatabase);
            var tasks = new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase);
            civil = new kr.shkworld.shktown.service.civil.CivilService(this, rules, storage, treasury, alerts, tasks, gate,
                    messages);
            civil.enable();
            var radio = new kr.shkworld.shktown.service.civil.CivilRadio(this, civil, messages, channels);
            radio.enable();
            var alert = new kr.shkworld.shktown.service.civil.CivilAlert(this, storage, tasks, radio, messages, alertLevels);
            alert.enable();
            // 경찰 (civil-service.yml police): 전력질주·장비 보관 제한·비상 무기고·시스템 범죄 인원 조건
            var policeRules = kr.shkworld.shktown.config.civil.CivilConfig.police(yaml);
            police = new kr.shkworld.shktown.service.civil.PoliceService(civil, policeRules);
            new kr.shkworld.shktown.listener.civil.PoliceSprintListener(this, civil, policeRules, messages).enable();
            new kr.shkworld.shktown.listener.civil.PoliceEquipmentListener(this, civil, policeRules, locations, messages)
                    .enable();
            var armory = new kr.shkworld.shktown.service.civil.CivilArmory(this, storage, tasks, radio, alert, messages,
                    policeRules);
            armory.enable();
            extensions.put("비상무기고", new kr.shkworld.shktown.command.civil.CivilArmoryCommand(civil, armory, messages));
            enablePoliceTeleport(yaml, policeRules, tasks);
            new kr.shkworld.shktown.command.civil.CivilCommands(this, civil, alert, rankQuotas, storage, tasks, messages,
                    extensions).enable();
            if (livingJobs != null) {
                // 폰 공무직 앱 값 (근무 시간·급여·추가근무 대기·승인 목록)
                livingJobs.placeholders(new kr.shkworld.shktown.service.civil.CivilPlaceholders(civil)::placeholder, "civil_");
            }
            getLogger().info("공무직: 기관 " + rules.agencies().size() + "개");
        } catch (IOException | SQLException | RuntimeException e) {
            civil = null;
            police = null;
            getLogger().log(Level.SEVERE, "공무직을 초기화하지 못했습니다 (civil-service.yml·DB 확인).", e);
        }
    }

    /**
     * 경찰 이동 (civil-service.yml police.teleport, CIVIL-REQ-024·026). 시설 목록이 비어 있으면 기능은 쉬고(명령은 안내만),
     * 결제 확인(MeowEco 검증·economy.currency)을 쓸 수 없으면 이동을 막는다. 설정 오류는 그 항목만 건너뛰고 경고한다.
     */
    private void enablePoliceTeleport(org.bukkit.configuration.ConfigurationSection yaml,
                                      kr.shkworld.shktown.core.civil.PoliceRules policeRules,
                                      kr.shkworld.shktown.task.PlayerTasks tasks) {
        var warnings = new java.util.ArrayList<String>();
        var config = kr.shkworld.shktown.config.civil.CivilConfig.policeTeleport(yaml, warnings);
        warnings.forEach(warning -> getLogger().warning("경찰 이동 설정: " + warning));
        var resolved = kr.shkworld.shktown.core.civil.PoliceTeleport.resolve(config, locations.registry());
        resolved.warnings().forEach(warning -> getLogger().warning("경찰 이동 설정: " + warning));
        var currency = getConfig().getString("economy.currency", "").trim();
        var fares = economy.policeTeleportFees();
        if (fares == null || currency.isEmpty()) {
            getLogger().warning("경찰 이동: 결제 확인(MeowEco 검증·economy.currency)을 쓸 수 없어 이동을 막습니다.");
            var command = getCommand(kr.shkworld.shktown.command.civil.PoliceTeleportCommand.NAME);
            if (command != null) {
                command.setExecutor((sender, cmd, label, args) -> {
                    sender.sendMessage(messages.get("police-tp.unavailable"));
                    return true;
                });
            }
            return;
        }
        var service = new kr.shkworld.shktown.service.civil.PoliceTeleportService(this, tasks, fares, () -> config,
                () -> kr.shkworld.shktown.core.civil.PoliceTeleport.resolve(config, locations.registry()),
                player -> civil.working(player, policeRules.agency()), this::transitBlockedStates,
                new kr.shkworld.shktown.service.transit.SafeTeleportMover(this), currency);
        new kr.shkworld.shktown.command.civil.PoliceTeleportCommand(this, service, messages).enable();
        if (livingJobs != null) {
            livingJobs.placeholders(new kr.shkworld.shktown.service.civil.PoliceTeleportPlaceholders(service)::placeholder,
                    kr.shkworld.shktown.service.civil.PoliceTeleportPlaceholders.PREFIX);
        }
        getLogger().info(config.entries().isEmpty() ? "경찰 이동: 시설 목록이 비어 있어 쉽니다 (police.teleport.facilities)"
                : "경찰 이동: 시설 " + resolved.places().size() + "곳, 이용료 " + config.fee() + "원");
    }

    /**
     * 의료청 119 (docs/specs/public/medical.md). 선결제 보관·환불이 ⑰ 체인의 영수증 환불을 쓰므로 그 연결 전에는 결제 없음으로
     * 켜고, 신고하면 "준비 중"으로 안내한다.
     */
    /**
     * 119 선결제·일반 치료비 보관 (검증된 MeowEco·은행 장부가 있을 때). 없으면 신고·치료를 받지 않는다("준비 중").
     * 응급구조와 치료는 거래 유형이 달라 보관분·기동 복구가 따로다.
     */
    private kr.shkworld.shktown.service.medical.RescuePayments medicalPayments(
            kr.shkworld.shktown.service.medical.RescuePaymentService.Service kind,
            kr.shkworld.shktown.service.medical.JournalRescuePayments.Texts texts,
            kr.shkworld.shktown.persistence.treasury.TreasuryStorage treasury, String currency) {
        var service = bank == null || currency.isEmpty() ? null : economy.rescuePayments(kind, treasury, bank.ledger());
        if (service == null) {
            getLogger().warning(texts.tag() + " 검증된 MeowEco 영수증 결제·은행 장부가 없어 막습니다.");
            return kr.shkworld.shktown.service.medical.RescuePayments.UNAVAILABLE;
        }
        var payments = new kr.shkworld.shktown.service.medical.JournalRescuePayments(this, licenseDatabase, service,
                bank.ledger(), messages, currency, texts);
        payments.recover(java.time.Instant.now());
        return payments;
    }

    private void enableEmergency(kr.shkworld.shktown.service.civil.CivilService civilService,
                                 kr.shkworld.shktown.service.health.HealthService health,
                                 kr.shkworld.shktown.service.medical.RescuePayments payments,
                                 kr.shkworld.shktown.service.medical.RescuePayments treatmentPayments) {
        try {
            var config = kr.shkworld.shktown.config.medical.MedicalConfig.parse(
                    kr.shkworld.shktown.config.ServerYaml.load(this, "medical.yml"));
            emergency = new kr.shkworld.shktown.service.medical.EmergencyDispatch(this, config, civilService, health,
                    payments, messages);
            emergency.enable();
            var dispatch = emergency;
            treatments = new kr.shkworld.shktown.service.medical.MedicalTreatments(this, config, health,
                    treatmentPayments, messages, dispatch::activeMedic);
            treatments.enable();
            uniformSpeed = new kr.shkworld.shktown.service.medical.UniformSpeedService(this, config.uniform());
            uniformSpeed.enable();
            // 119 전용 주사기 자기 사용도 같은 구급대원 검사를 쓴다 (PM 2026-12-18)
            var healing = livingJobs == null ? null : livingJobs.healing();
            if (healing != null) {
                healing.activeMedic(dispatch::activeMedic);
            }
            if (livingJobs != null) {
                var treating = treatments;
                livingJobs.placeholders((player, key) -> key.startsWith("ems_offer_")
                        ? treating.placeholder(player.getUniqueId(), key)
                        : dispatch.placeholder(player.getUniqueId(), key), "ems_");
            }
            new kr.shkworld.shktown.command.medical.EmergencyCommands(this, emergency, messages).enable();
            new kr.shkworld.shktown.command.medical.TreatmentCommands(this, treatments, messages).enable();
        } catch (IOException | RuntimeException e) {
            emergency = null;
            treatments = null;
            getLogger().log(Level.SEVERE, "119를 초기화하지 못했습니다 (medical.yml 확인).", e);
        }
    }

    /** config.yml treasury.shop-purchase-percent (확정 정책 10). 0이면 누적하지 않고, 잘못된 값이면 경고하고 끈다. */
    private kr.shkworld.shktown.core.treasury.RevenueShare shopPurchaseShare() {
        var value = getConfig().getString("treasury.shop-purchase-percent", "10");
        try {
            var percent = new java.math.BigDecimal(value);
            return percent.signum() == 0 ? kr.shkworld.shktown.core.treasury.RevenueShare.none()
                    : new kr.shkworld.shktown.core.treasury.RevenueShare(java.util.Map.of(
                            kr.shkworld.shktown.persistence.treasury.ShopPurchaseStorage.SOURCE, percent));
        } catch (IllegalArgumentException e) {
            getLogger().severe("treasury.shop-purchase-percent가 올바르지 않아 상점 구매액을 누적하지 않습니다: " + value);
            return kr.shkworld.shktown.core.treasury.RevenueShare.none();
        }
    }

    /** config.yml treasury.revenue-percent. 잘못된 값이 있으면 귀속 없음(0%)으로 시작하고 경고한다 (거래 자체는 막지 않는다). */
    private kr.shkworld.shktown.core.treasury.RevenueShare treasuryRevenueShare() {
        var section = getConfig().getConfigurationSection("treasury.revenue-percent");
        try {
            var percents = new java.util.HashMap<String, java.math.BigDecimal>();
            if (section != null) {
                for (var key : section.getKeys(false)) {
                    percents.put(key, new java.math.BigDecimal(String.valueOf(section.get(key, 0))));
                }
            }
            var share = new kr.shkworld.shktown.core.treasury.RevenueShare(percents);
            share.percents().forEach((source, percent) -> {
                if (percent.signum() > 0) {
                    getLogger().info("국고 귀속 활성: " + source + " " + percent + "%");
                }
            });
            return share;
        } catch (IllegalArgumentException | ArithmeticException e) {
            getLogger().severe("treasury.revenue-percent가 올바르지 않아 국고 귀속 없이 시작합니다: " + e.getMessage());
            return kr.shkworld.shktown.core.treasury.RevenueShare.none();
        }
    }

    /**
     * 채집 라이센스 폐지 (POLICIES-POL-090 OPEN-016, 개발자 승인 2026-12-16): 남은 gathering 행을 retired_license_rows에 보관하고
     * 지운다. 남은 행이 없으면 아무것도 하지 않는다. 실패해도 기동은 계속한다 (코드는 이미 gathering을 쓰지 않는다).
     */
    private void retireGathering() {
        try {
            int moved = kr.shkworld.shktown.persistence.license.RetiredLicenses.retire(licenseDatabase,
                    kr.shkworld.shktown.persistence.license.RetiredLicenses.GATHERING,
                    "POL-090 OPEN-016 채집 라이센스 폐지", System.currentTimeMillis());
            if (moved > 0) {
                getLogger().warning("폐지한 채집 라이센스 기록 " + moved + "행을 retired_license_rows에 보관하고 지웠습니다.");
            }
        } catch (IOException | SQLException | RuntimeException error) {
            getLogger().log(java.util.logging.Level.SEVERE, "채집 라이센스 기록 정리 실패 (기록은 그대로 남고 쓰이지 않습니다)", error);
        }
    }

    /** 기존 표의 모양을 버전 순서로 맞춘다. 실패하면 예외가 나가 DB 기능을 시작하지 않는다(T-CORE-019). */
    private void migrateSchema() throws SQLException, IOException {
        var result = kr.shkworld.shktown.persistence.schema.SchemaMigrations.migrate(licenseDatabase,
                kr.shkworld.shktown.persistence.schema.SchemaHistory.MIGRATIONS, System.currentTimeMillis());
        if (!result.applied().isEmpty()) {
            getLogger().info("[DB] 스키마 이전 적용 " + result.applied() + ", 현재 v" + result.current());
        }
        if (!result.unknown().isEmpty()) {
            getLogger().warning("[DB] 이 JAR보다 새 스키마 버전이 기록돼 있습니다 " + result.unknown()
                    + ". 더 새 JAR에서 되돌렸다면 그 버전의 변경이 이 코드와 맞는지 확인하세요.");
        }
        if (!result.renamed().isEmpty()) {
            getLogger().warning("[DB] 같은 번호에 설명이 다른 스키마 이전이 기록돼 있습니다 " + result.renamed()
                    + ". 다른 브랜치가 같은 번호를 썼는지 확인하세요.");
        }
    }

    private void connectTutorialGrants(TutorialLicenseGrantSettings settings) throws SQLException, IOException {
        String jdbcUrl = getConfig().getString("database.jdbc-url", "").trim();
        if (jdbcUrl.isEmpty()) {
            getLogger().warning("database.jdbc-url 설정이 비어 있습니다. 튜토리얼 라이센스 지급을 시작하지 않습니다.");
            if (market.protection().status() != MarketProtection.Status.NOT_REQUIRED) {
                getLogger().severe("DB가 설정되지 않아 상점 차단기 상태를 읽을 수 없습니다. 상점 거래는 차단 상태로 남습니다.");
            }
            return;
        }

        var config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(getConfig().getString("database.username", ""));
        config.setPassword(getConfig().getString("database.password", ""));
        // 동시 DB 작업 상한. 작업 하나는 연결을 하나만 쓴다 (PlayerTasks, R1-④). 1이어도 교착 없이 순서대로 처리된다.
        config.setMaximumPoolSize(kr.shkworld.shktown.config.ConfigInts.within(getConfig().getConfigurationSection("database"),
                "maximum-pool-size", DEFAULT_POOL_SIZE, 1, 50, getLogger()::warning));
        config.setConnectionTimeout(5_000);
        config.addDataSourceProperty("connectTimeout", 5_000);
        config.addDataSourceProperty("socketTimeout", 10_000);

        licenseDatabase = new HikariDataSource(config);
        migrateSchema();
        market.attachDatabase(licenseDatabase);
        LifeLicenseSchema.initialize(licenseDatabase);
        retireGathering();
        EconomySchema.initialize(licenseDatabase);
        var treasuryStorage = new kr.shkworld.shktown.persistence.treasury.TreasuryStorage();
        treasuryStorage.initialize(licenseDatabase);
        // 알파 플레이 데이터 수집 (alpha-data.md). 실패해도 다른 기능은 그대로 시작한다.
        alphaData = kr.shkworld.shktown.bootstrap.AlphaDataBootstrap.start(this, licenseDatabase);
        new kr.shkworld.shktown.command.admin.MapSetupCommands(this, locations).enable();
        var settingsMenu = new kr.shkworld.shktown.command.settings.SettingsMenu(this, messages);
        settingsMenu.enable();
        // 플레이어별 UI 글꼴 (player_settings 키 ui.font). 실패해도 다른 기능은 그대로 시작한다.
        kr.shkworld.shktown.service.settings.PlayerFont playerFont = null;
        try {
            var fontSettings = new kr.shkworld.shktown.persistence.PlayerSettingsStorage();
            fontSettings.initialize(licenseDatabase);
            playerFont = kr.shkworld.shktown.service.settings.PlayerFont.create(this,
                    new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), fontSettings, messages,
                    getConfig().getConfigurationSection("ui"));
            playerFont.enable(settingsMenu);
            playerFont.playEvents(alphaData.events());
            // /설정을 Glyphwork 설정 화면으로 연다 (ui.settings-menu 기본 이름, 비우면 상자 메뉴). 상자 메뉴는 /설정 상자.
            var settingsBase = getConfig().getString("ui.settings-menu", "").trim();
            if (!settingsBase.isEmpty()) {
                settingsMenu.externalMenu(player -> getServer().dispatchCommand(getServer().getConsoleSender(),
                        "shkui open " + settingsBase + " " + player.getName()));
                playerFont.onSaveFailed(player -> getServer().dispatchCommand(getServer().getConsoleSender(),
                        "shkui open " + settingsBase + " " + player.getName()));
            }
        } catch (IOException | SQLException | RuntimeException e) {
            playerFont = null;
            getLogger().log(Level.SEVERE, "플레이어 글꼴 설정을 켜지 못했습니다 (config.yml ui 확인).", e);
        }
        // [임시] 첫 접속 환영 화면 (ui.welcome-menu, 기본 꺼짐)
        kr.shkworld.shktown.listener.onboarding.FirstJoinWelcome.Settings.parse(getConfig().getConfigurationSection("ui"),
                        warning -> getLogger().warning(warning))
                .ifPresent(welcome -> getServer().getPluginManager().registerEvents(
                        new kr.shkworld.shktown.listener.onboarding.FirstJoinWelcome(this, welcome), this));
        // 플레이어별 HUD·BGM·효과음·힌트 설정 (player_settings 키 ui.hud 등). 실패하면 모두 기본값(켜짐)으로 동작한다.
        kr.shkworld.shktown.service.settings.PlayerPreferences playerPreferences = null;
        try {
            var preferenceStorage = new kr.shkworld.shktown.persistence.PlayerSettingsStorage();
            preferenceStorage.initialize(licenseDatabase);
            playerPreferences = kr.shkworld.shktown.service.settings.PlayerPreferences.create(this,
                    new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), preferenceStorage, messages,
                    getConfig().getConfigurationSection("ui"));
            playerPreferences.enable(settingsMenu);
            var settingsScreen = getConfig().getString("ui.settings-menu", "").trim();
            if (!settingsScreen.isEmpty()) {
                playerPreferences.onSaveFailed(player -> getServer().dispatchCommand(getServer().getConsoleSender(),
                        "shkui open " + settingsScreen + " " + player.getName()));
            }
        } catch (IOException | SQLException | RuntimeException e) {
            playerPreferences = null;
            getLogger().log(Level.SEVERE, "플레이어 개인 설정(HUD·BGM·효과음·힌트)을 켜지 못했습니다.", e);
        }
        var shopPurchases = new kr.shkworld.shktown.persistence.treasury.ShopPurchaseStorage();
        shopPurchases.initialize(licenseDatabase);
        var shopShare = shopPurchaseShare();
        if (!shopShare.percents().isEmpty()) {
            var treasuryConfig = getConfig().getConfigurationSection("treasury");
            var recorder = new kr.shkworld.shktown.service.treasury.ShopPurchaseRecorder(this, licenseDatabase,
                    shopPurchases, treasuryStorage, shopShare,
                    kr.shkworld.shktown.config.ConfigInts.within(treasuryConfig, "shop-settle-delay-seconds",
                            kr.shkworld.shktown.service.treasury.ShopPurchaseRecorder.DEFAULT_DELAY_SECONDS, 1, 3600,
                            getLogger()::warning),
                    kr.shkworld.shktown.config.ConfigInts.within(treasuryConfig, "shop-settle-period-minutes",
                            kr.shkworld.shktown.service.treasury.ShopPurchaseRecorder.DEFAULT_PERIOD_MINUTES, 1, 1440,
                            getLogger()::warning));
            market.onStockPurchase(recorder);
            recorder.scheduleSettlement();
        }
        var deficitAlerts = new kr.shkworld.shktown.listener.treasury.DeficitAlerts(this, treasuryStorage,
                new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), messages,
                getConfig().getLong("treasury.alert-threshold", -10_000_000));
        getServer().getPluginManager().registerEvents(deficitAlerts, this);
        new kr.shkworld.shktown.command.admin.TreasuryCommands(this, licenseDatabase, treasuryStorage, shopPurchases,
                deficitAlerts).enable();
        economy.useRevenue(new kr.shkworld.shktown.service.treasury.TreasuryRevenueSink(treasuryStorage,
                treasuryRevenueShare()));
        var licenses = new LifeLicenseRepository();
        tutorialGrants = new TutorialLicenseGrantService(licenseDatabase, licenses, settings);
        tutorialGrantSettings = settings;
        // 농사·도축처럼 튜토리얼로 주지 않는 생활 라이센스의 운영진 테스트 지급 (POLICIES-POL-022, farming.md DEC-008).
        new LicenseCommands(this, licenseDatabase, new LifeLicenseGrant(licenses)).enable();
        // 초과 경험치 보정 (개발자 확정 2026-12-16). 상한은 아래 직업 초기화에서 등록되므로 실행 시점에 저장소를 읽는다.
        new kr.shkworld.shktown.command.admin.ExperienceCorrectionCommands(this, licenseDatabase, licenses,
                () -> professions == null ? null : professions.progress()).enable();
        var plugins = getServer().getPluginManager();
        var currency = getConfig().getString("economy.currency", "").trim();
        economy.connect(licenseDatabase, licenses, currency);
        // 은행을 먼저 연다: 정착 지원금·물건 구매·승급 서비스가 만들어질 때 장부 훅을 받는다.
        try {
            bank = kr.shkworld.shktown.bootstrap.BankBootstrap.start(this, licenseDatabase, economy, messages, currency);
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "은행(장부·송금)을 초기화하지 못했습니다. 송금과 거래 내역을 막습니다.", e);
        }
        connectSettlementGrants(currency);
        try {
            premium = kr.shkworld.shktown.bootstrap.PremiumBootstrap.start(this, licenseDatabase, messages, gate);
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "프리미엄을 초기화하지 못했습니다. 프리미엄 엔더창고를 막습니다.", e);
        }
        try {
            creditShop = kr.shkworld.shktown.command.credit.CreditShopCommands.start(this, licenseDatabase, messages);
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "크레딧 상점을 초기화하지 못했습니다. /크레딧상점을 막습니다.", e);
        }
        try {
            extraInventory = kr.shkworld.shktown.bootstrap.ExtraInventoryBootstrap.start(this, licenseDatabase, messages, gate);
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "추가 인벤토리를 초기화하지 못했습니다. /가방과 확장권 사용을 막습니다.", e);
        }
        try {
            notices = new kr.shkworld.shktown.service.notice.Notices(this, licenseDatabase,
                    new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), messages);
            notices.enable();
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "공지를 초기화하지 못했습니다.", e);
            notices = null;
        }
        try {
            navigation = new kr.shkworld.shktown.service.navigation.Navigation(this, messages, locations);
            navigation.enable();
            if (playerPreferences != null) {
                var prefs = playerPreferences;
                var nav = navigation;
                nav.hud(id -> prefs.enabled(id, kr.shkworld.shktown.core.common.Preference.HUD));
                prefs.onChange((player, preference) -> {
                    if (preference == kr.shkworld.shktown.core.common.Preference.HUD) {
                        if (prefs.enabled(player.getUniqueId(), preference)) {
                            nav.showHud(player);
                        } else {
                            nav.hideHud(player);
                        }
                    }
                });
            }
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, "내비를 초기화하지 못했습니다.", e);
            navigation = null;
        }
        try {
            enableTransit(currency);
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, "교통을 초기화하지 못했습니다.", e);
        }
        try {
            phoneContacts = startPhoneContacts();
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "연락처·문자를 초기화하지 못했습니다.", e);
        }
        facilities = new kr.shkworld.shktown.bootstrap.FacilityBootstrap(this, licenseDatabase, messages,
                economy.itemPurchases(), currency, gate, treasuryStorage, deficitAlerts, locations);
        // 알바 현황 (프리미엄 앱): 시설(알바 자리)이 만들어진 뒤에 연결한다.
        if (facilities.partTime() != null) {
            facilities.partTime().playEvents(alphaData.events());
        }
        if (premium != null && facilities.partTime() != null) {
            // 프리미엄 1회 최대 6시간 (PREMIUM-REQ-009)
            facilities.partTime().premium(premium.status()::isPremium);
            partTimeBoard = new kr.shkworld.shktown.service.parttime.PartTimeBoard(this, facilities.partTime(),
                    premium.status()::isPremium, messages);
            partTimeBoard.enable();
        }
        if (plugins.isPluginEnabled("CraftEngine")) {
            try {
                var gifts = new kr.shkworld.shktown.persistence.gift.GiftStorage();
                gifts.initialize(licenseDatabase);
                var giftTasks = new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase);
                new kr.shkworld.shktown.command.gift.GiftCommands(this, gifts, giftTasks, messages)
                        .source(licenseDatabase).enable();
                giftBadge = new kr.shkworld.shktown.service.gift.GiftBadge(this, gifts, giftTasks);
                giftBadge.enable();
            } catch (IOException | SQLException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "선물함을 초기화하지 못했습니다.", e);
            }
        }
        // MythicMobs는 노드 직업(벌목·채광)만 필요하다. 낚시는 CustomFishing, 농사는 CustomCrops가 있을 때만 켠다.
        if (plugins.isPluginEnabled("CraftEngine") && plugins.isPluginEnabled("Vault")) {
            try {
                var promotions = economy.promotions(licenses);
                livingJobs = new LivingBootstrap(this, licenseDatabase, licenses, promotions, economy.itemPurchases(), currency, gate,
                        plugins.isPluginEnabled("MythicMobs"), fishingGuard, farmingGuard, messages, settingsMenu,
                        playerPreferences == null ? kr.shkworld.shktown.core.common.Preferences.DEFAULTS : playerPreferences,
                        locations);
                connectDeathPenalty(currency);
                if (livingJobs.health() != null) {
                    livingJobs.health().playEvents(alphaData.events());
                }
                if (livingJobs.healing() != null) {
                    livingJobs.healing().playEvents(alphaData.events());
                }
                if (playerPreferences != null) {
                    var living = livingJobs;
                    var prefs = playerPreferences;
                    prefs.onChange((player, preference) -> {
                        if (preference == kr.shkworld.shktown.core.common.Preference.HUD) {
                            if (prefs.enabled(player.getUniqueId(), preference)) {
                                living.showHud(player);
                            } else {
                                living.hideHud(player);
                            }
                        }
                    });
                }
                if (playerFont != null) {
                    livingJobs.fonts(playerFont::font);
                }
                if (bank != null && bank.transfers() != null) {
                    livingJobs.placeholders(bank.transfers()::placeholder, "bank_", "online_");
                }
                if (premium != null) {
                    livingJobs.placeholders(premium.status()::placeholder, "premium_");
                }
                if (extraInventory != null) {
                    livingJobs.placeholders(extraInventory::placeholder, "extrainv_");
                }
                if (creditShop != null) {
                    livingJobs.placeholders(creditShop::placeholder, "creditshop_");
                }
                if (phoneContacts != null) {
                    livingJobs.placeholders(phoneContacts::placeholder, "phone_", "badge_sms");
                }
                if (navigation != null) {
                    livingJobs.placeholders(navigation::placeholder, "nav_");
                }
                if (transitUse != null) {
                    livingJobs.placeholders(new kr.shkworld.shktown.service.transit.TransitPlaceholders(transitUse)::placeholder,
                            kr.shkworld.shktown.service.transit.TransitPlaceholders.PREFIX);
                }
                if (notices != null) {
                    livingJobs.placeholders(notices::placeholder, "notice_", "badge_notice");
                }
                if (giftBadge != null) {
                    livingJobs.placeholders(giftBadge::placeholder, "badge_gifts");
                }
                if (partTimeBoard != null) {
                    livingJobs.placeholders(partTimeBoard::placeholder, "parttime_");
                }
            } catch (IOException | SQLException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "생활 직업을 초기화하지 못했습니다.", e);
            }
            // 전문 직업(목공·제련)과 공통 작업대 (S16). 생활 직업과 따로 초기화한다.
            try {
                professions = new kr.shkworld.shktown.bootstrap.ProfessionBootstrap(this, licenseDatabase,
                        economy.promotions(licenses), currency, gate, messages, treasuryStorage, professionalSlots);
                professions.buffs(livingJobs == null ? null : livingJobs.buffs());
                professions.playEvents(alphaData.events());
                if (livingJobs != null) {
                    professions.registerStatus(livingJobs.status());
                    professions.enableEating(livingJobs.vitals(), messages);
                    professions.dex(livingJobs.dex());
                    livingJobs.placeholders(professions.slotsFeed()::value, "pro_slots_");
                }
            } catch (IOException | SQLException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "전문 직업·작업대를 초기화하지 못했습니다.", e);
            }
            // 라이센스 수첩 바로가기 (POL-093 ②). 승급은 켜진 직업 명령으로 넘긴다.
            try {
                new kr.shkworld.shktown.command.license.LicenseNotebookCommand(this, messages,
                        getConfig().getString("ui.license-menu", "")).enable();
            } catch (RuntimeException e) {
                getLogger().log(Level.SEVERE, "라이센스 수첩 명령을 켜지 못했습니다.", e);
            }
            // 시청 도움 요청·이동권 (POL-053). 근무 판정은 권한 노드(기본: 공무직 시청 근무 shktown.civil.cityhall.duty), 기본 꺼짐.
            try {
                var hall = getConfig().getConfigurationSection("cityhall");
                var hallSettings = new kr.shkworld.shktown.listener.cityhall.CityHallHelp.Settings(
                        hall != null && hall.getBoolean("enabled", false),
                        hall == null ? "shktown:cityhall_travel_ticket" : hall.getString("ticket-item", "shktown:cityhall_travel_ticket"),
                        hall == null ? "shktown.civil.cityhall.duty" : hall.getString("staff-permission", "shktown.civil.cityhall.duty"),
                        hall == null || hall.getBoolean("remove-on-visit", true),
                        hall == null ? kr.shkworld.shktown.core.cityhall.HelpRequests.DEFAULT_MAX
                                : hall.getInt("max-requests", kr.shkworld.shktown.core.cityhall.HelpRequests.DEFAULT_MAX));
                var cityHall = new kr.shkworld.shktown.listener.cityhall.CityHallHelp(this, messages, hallSettings,
                        kr.shkworld.shktown.listener.cityhall.CityHallHelp.staffOnDuty(hallSettings.staffPermission()));
                cityHall.enable();
                if (livingJobs != null) {
                    livingJobs.placeholders(cityHall::placeholder, "cityhall_");
                }
            } catch (RuntimeException e) {
                getLogger().log(Level.SEVERE, "시청 도움 요청을 초기화하지 못했습니다.", e);
            }
            var civilExtensions = new java.util.HashMap<String, kr.shkworld.shktown.command.civil.CivilCommands.Extension>();
            enableCityHallArrivals(civilExtensions);
            enableCityHallTaxi();
            enableCivilService(treasuryStorage, deficitAlerts, civilExtensions);
            enableCityHallShop(treasuryStorage, deficitAlerts);
            enableMedicalStore(treasuryStorage, deficitAlerts);
            // 기절 시간: 활동 구급대원(의료청 출근·AFK 아님·접속 종료 유예) 있으면 10분 (의료대원 3.바, vitals.md 6장)
            var health = livingJobs == null ? null : livingJobs.health();
            if (health != null && civil != null) {
                var civilService = civil;
                health.activeMedics(() -> civilService.active("medical"));
                enableEmergency(civilService, health,
                        medicalPayments(kr.shkworld.shktown.service.medical.RescuePaymentService.Service.RESCUE,
                                kr.shkworld.shktown.service.medical.JournalRescuePayments.Texts.RESCUE,
                                treasuryStorage, currency),
                        medicalPayments(kr.shkworld.shktown.service.medical.RescuePaymentService.Service.TREATMENT,
                                kr.shkworld.shktown.service.medical.JournalRescuePayments.Texts.TREATMENT,
                                treasuryStorage, currency));
            }
            // 절도 3급 자판기 (절도 기획서 [초안]). 기본 꺼짐(theft.enabled).
            try {
                var theftSettings = kr.shkworld.shktown.config.theft.TheftSettings.load(
                        kr.shkworld.shktown.config.ServerYaml.load(this, "theft.yml"));
                vendingTheft = new kr.shkworld.shktown.listener.theft.VendingTheft(this, messages, gate, theftSettings,
                        licenseDatabase, () -> professions == null ? null : professions.progress(),
                        getConfig().getBoolean("theft.enabled", false));
                vendingTheft.buffs(livingJobs == null ? null : livingJobs.buffs());
                vendingTheft.playEvents(alphaData.events());
                vendingTheft.police(police);
                vendingTheft.enable();
            } catch (java.io.IOException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "절도를 초기화하지 못했습니다(theft.yml 확인).", e);
            }
            // 전당포 (전당포 시스템 기획서 12-18 개정). 기본 꺼짐(pawnshop.enabled). 대리 감정·돋보기 구매는 영수증 결제,
            // 직접 감정(돋보기 우클릭)은 감정 라이센스 [임시]. 감정 설정이 잘못되면 판매·뒷거래만 연다.
            try {
                var pawnYaml = kr.shkworld.shktown.config.ServerYaml.load(this, "pawnshop.yml");
                var pawnRules = kr.shkworld.shktown.config.pawn.PawnRulesLoader.load(pawnYaml);
                kr.shkworld.shktown.core.pawn.AppraisalRules appraisalRules = null;
                try {
                    appraisalRules = kr.shkworld.shktown.config.pawn.PawnRulesLoader.loadAppraisal(pawnYaml, pawnRules);
                } catch (RuntimeException e) {
                    getLogger().log(Level.SEVERE, "감정 설정(pawnshop.yml appraisal)이 잘못되어 대리 감정·구매를 막습니다.", e);
                }
                var appraisalLicense = kr.shkworld.shktown.core.license.LicenseType.APPRAISAL;
                var appraisalServices = new kr.shkworld.shktown.listener.pawn.AppraisalSessions.Services(
                        economy.pawnAppraisalFees(), () -> professions == null ? null : professions.progress(),
                        () -> professions == null ? java.util.Optional.empty() : professions.profession(appraisalLicense),
                        id -> {
                            var living = livingJobs;
                            var vitals = living == null ? null : living.health();
                            return vitals != null && vitals.isFainted(id);
                        }, currency);
                pawnshop = new kr.shkworld.shktown.listener.pawn.Pawnshop(this, messages, gate,
                        getConfig().getBoolean("pawnshop.enabled", false), pawnRules, licenseDatabase,
                        new kr.shkworld.shktown.listener.pawn.Pawnshop.Appraising(appraisalRules, appraisalServices,
                                economy.pawnPurchases()));
                pawnshop.enable();
            } catch (java.io.IOException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "전당포를 초기화하지 못했습니다(pawnshop.yml 확인).", e);
            }
            // 수리 · 수리 스테이션 (수리 기획서). 시설 요금은 repair.yml, 기관 NPC 값은 [임시]. BrokenTools는 CustomItems(CraftEngine)를 호출하므로 CraftEngine이 있을 때만 켠다.
            if (plugins.isPluginEnabled("CraftEngine")) {
                try {
                    var repairSettings = kr.shkworld.shktown.config.repair.RepairSettingsLoader.load(
                            kr.shkworld.shktown.config.ServerYaml.load(this, "repair.yml"));
                    new kr.shkworld.shktown.listener.repair.RepairStation(this, messages, gate, repairSettings,
                            economy.repairPayments(), new kr.shkworld.shktown.service.repair.RepairBudget(treasuryStorage),
                            deficitAlerts, new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), locations.refs(),
                            currency).enable();
                    new kr.shkworld.shktown.listener.repair.BrokenTools(this, messages).enable();
                } catch (java.io.IOException | RuntimeException e) {
                    getLogger().log(Level.SEVERE, "수리를 초기화하지 못했습니다(repair.yml 확인).", e);
                }
            }
        } else {
            getLogger().info("CraftEngine, Vault가 모두 있어야 생활 직업을 시작합니다.");
        }
    }

    /** 경찰 조회 (시스템 범죄 인원 조건 등). 공무직이 꺼져 있으면 null. */
    public kr.shkworld.shktown.service.civil.PoliceService police() {
        return police;
    }

    @Override
    public void onDisable() {
        if (uniformSpeed != null) {
            uniformSpeed.disable();
            uniformSpeed = null;
        }
        if (treatments != null) {
            treatments.close();
            treatments = null;
        }
        if (emergency != null) {
            emergency.close();
            emergency = null;
        }
        if (civil != null && licenseDatabase != null) {
            civil.close(licenseDatabase);
            civil = null;
            police = null;
        }
        if (economy != null) {
            economy.recordUnfinishedTransactions();
        }
        tutorialGrants = null;
        settlementGrants = null;
        if (pawnshop != null) {
            try {
                pawnshop.close();
            } catch (RuntimeException e) {
                // 뒤따르는 종료(기절 보존·라이센스 DB 등)를 막지 않는다
                getLogger().log(Level.SEVERE, "전당포 감정 정리 실패", e);
            }
            pawnshop = null;
        }
        if (vendingTheft != null) {
            vendingTheft.disable();
        }
        if (professions != null) {
            professions.close();
            professions = null;
        }
        if (facilities != null) {
            facilities.close();
            facilities = null;
        }
        if (extraInventory != null) {
            extraInventory.close();
            extraInventory = null;
        }
        if (premium != null) {
            premium.close();
            premium = null;
        }
        if (livingJobs != null) {
            livingJobs.close();
            livingJobs = null;
        }
        if (transitUse != null) {
            transitUse.shutdown();
            transitUse = null;
        }
        if (alphaData != null) {
            alphaData.close();
            alphaData = null;
        }
        if (licenseDatabase != null) {
            licenseDatabase.close();
            licenseDatabase = null;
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
        var settlement = settlementGrants;
        kr.shkworld.shktown.task.PlayerTasks.background(this, () -> {
            try {
                var granted = grants.grantInitialLicense(playerId);
                logger.info("튜토리얼 생활 라이센스 지급 확인: " + playerId + " 새로 지급 " + granted);
                var settlementTx = beginSettlement(settlement, playerId);
                getServer().getScheduler().runTask(this, () -> {
                    getServer().getPluginManager().callEvent(new kr.shkworld.shktown.event.TutorialCompletedEvent(playerId));
                    // 지급된 생활 라이센스를 등급 캐시에 바로 반영한다 (CORE-08: 첫 조작에서 "확인 중" 재시도 방지).
                    for (var type : tutorialGrantTypes()) {
                        getServer().getPluginManager().callEvent(
                                new kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent(playerId, type, false));
                    }
                    var online = getServer().getPlayer(playerId);
                    if (online != null) {
                        // 실제로 새로 지급한 자격만 안내한다. 다시 완료해 새 지급이 없으면 따로 알린다.
                        online.sendMessage(granted.isEmpty()
                                ? messages.get("tutorial.completed-none")
                                : messages.get("tutorial.completed", "licenses", licenseNames(granted)));
                    }
                    // 정착 지원금은 완료 안내 뒤에 알린다 (처음 마칠 때 한 번)
                    settlementTx.ifPresent(tx -> paySettlement(settlement, playerId, tx));
                });
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.SEVERE, "튜토리얼 생활 라이센스 지급 실패: " + playerId, e);
            }
        });
        return true;
    }

    /**
     * 교통 공통 계층 (transit.md): 설정·정류장 읽기, 이용 서비스, 운영·시험 명령. 플레이어용 이용 UI는 아직 없다.
     * 결제 확인(MeowEco 검증)을 쓸 수 없으면 서비스만 만들지 않고 설정·목록 명령은 열어 둔다.
     */
    private void enableTransit(String currency) {
        var settings = new kr.shkworld.shktown.config.transit.TransitSettings(this, locations);
        settings.reload();
        var fares = economy.transitFares();
        // 택시 목적지 중 내비 분류(공공기관 등). 내비 목적지를 다시 읽어도 바로 따라가고, 목록·판정·결제가 모두 이 함수를 쓴다
        java.util.function.Function<java.util.Set<String>, java.util.List<kr.shkworld.shktown.core.transit.Station>> taxiExtras =
                categories -> kr.shkworld.shktown.core.transit.NavStations.of(
                        navigation == null ? kr.shkworld.shktown.core.navigation.NavDestinations.empty() : navigation.destinations(),
                        categories);
        kr.shkworld.shktown.service.transit.TripService trips = null;
        if (fares == null || currency.isEmpty()) {
            getLogger().warning("교통: 결제 확인(MeowEco 검증·economy.currency)을 쓸 수 없어 이용을 막습니다. 설정·목록만 가능합니다.");
        } else {
            trips = new kr.shkworld.shktown.service.transit.TripService(this,
                    new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), fares, settings::get,
                    this::transitBlockedStates, taxiExtras, new kr.shkworld.shktown.service.transit.SafeTeleportMover(this),
                    currency);
        }
        new kr.shkworld.shktown.command.admin.TransitCommands(this, settings, trips, messages).enable();
        // 플레이어 이용 흐름 (/교통, 이용 메뉴 값, 택시 대기). 결제 확인을 쓸 수 없으면 이용만 막고 목록·값은 보여 준다.
        transitUse = new kr.shkworld.shktown.service.transit.TransitUse(this, messages, settings::get, taxiExtras,
                this::transitBlockedStates, trips, fares, currency, alphaData.events());
        getServer().getPluginManager().registerEvents(transitUse, this);
        new kr.shkworld.shktown.command.TransitCommand(this, transitUse, messages).enable();
    }

    /** 이용할 수 없는 상태 (TRANSIT-REQ-006 임시 목록의 현재 값). 체력·도축 기능이 꺼져 있으면 해당 상태는 없다. */
    private java.util.Set<kr.shkworld.shktown.core.transit.BlockedState> transitBlockedStates(org.bukkit.entity.Player player) {
        var states = java.util.EnumSet.noneOf(kr.shkworld.shktown.core.transit.BlockedState.class);
        var living = livingJobs;
        if (living != null) {
            var health = living.health();
            if (health != null && health.isFainted(player.getUniqueId())) {
                states.add(kr.shkworld.shktown.core.transit.BlockedState.FAINTED);
            }
            if (living.inSlaughterSession(player)) {
                states.add(kr.shkworld.shktown.core.transit.BlockedState.SLAUGHTER_SESSION);
            }
        }
        return states;
    }

    private void connectSettlementGrants(String currency) {
        var amount = java.math.BigDecimal.valueOf(getConfig().getLong("economy.settlement-grant", 0));
        try {
            settlementGrants = economy.settlementGrants(licenseDatabase, currency, amount);
            getLogger().info(settlementGrants == null ? "정착 지원금: 꺼짐 (economy.settlement-grant 0)"
                    : "정착 지원금: " + amount.toPlainString() + "원 (튜토리얼 완료 때 1회)");
        } catch (IOException | SQLException | RuntimeException e) {
            settlementGrants = null;
            getLogger().log(Level.SEVERE, "정착 지원금을 준비하지 못해 지급하지 않습니다 (다른 기능은 그대로)", e);
        }
    }

    /** 비동기 스레드: 정착 지원금 거래를 연다. 이미 받았거나 꺼져 있거나 기록에 실패하면 빈 값(지급 안 함). */
    private java.util.Optional<UUID> beginSettlement(SettlementGrants settlement,
                                                     UUID playerId) {
        if (settlement == null) {
            return java.util.Optional.empty();
        }
        try {
            return settlement.begin(playerId);
        } catch (SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "정착 지원금 기록 실패, 지급하지 않음: " + playerId, e);
            return java.util.Optional.empty();
        }
    }

    /** 메인 스레드: 발행(Vault 입금) 후 결과를 비동기로 기록한다. 기록에 실패하면 거래가 미완료로 남아 점검에 잡힌다. */
    private void paySettlement(SettlementGrants settlement, UUID playerId, UUID tx) {
        var amount = settlement.amount();
        SettlementGrants.Deposit result;
        var registration = getServer().getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
        if (registration == null) {
            result = SettlementGrants.Deposit.NOT_ATTEMPTED;
        } else {
            try {
                result = registration.getProvider().depositPlayer(getServer().getOfflinePlayer(playerId), amount.doubleValue())
                        .transactionSuccess() ? SettlementGrants.Deposit.PAID : SettlementGrants.Deposit.REFUSED;
            } catch (RuntimeException e) {
                getLogger().log(Level.SEVERE, "정착 지원금 입금 중 오류 (보류): " + playerId + " tx=" + tx, e);
                result = SettlementGrants.Deposit.FAILED;
            }
        }
        if (result == SettlementGrants.Deposit.PAID) {
            getLogger().info("정착 지원금 지급: " + playerId + " " + amount.toPlainString() + "원 tx=" + tx);
        } else {
            getLogger().severe("정착 지원금 지급 실패(" + result + "): " + playerId + " tx=" + tx
                    + (result == SettlementGrants.Deposit.NOT_ATTEMPTED ? " — 다음 완료 때 다시 받을 수 있음" : " — /shktx inspect로 확인"));
        }
        var online = getServer().getPlayer(playerId);
        if (online != null) {
            online.sendMessage(result == SettlementGrants.Deposit.PAID
                    ? messages.get("tutorial.settlement", "amount", String.format("%,d", amount.longValue()))
                    : messages.get("tutorial.settlement-failed"));
        }
        var recorded = result;
        kr.shkworld.shktown.task.PlayerTasks.background(this, () -> {
            try {
                settlement.finish(playerId, tx, recorded);
            } catch (SQLException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "정착 지원금 결과 기록 실패(거래 미완료로 남음): " + playerId + " tx=" + tx
                        + " 결과=" + recorded, e);
            }
        });
    }

    /** 안내 문구용 생활 직업 이름 (설정 순서, "·"로 연결). */
    static String licenseNames(java.util.List<kr.shkworld.shktown.core.license.LicenseType> types) {
        var names = new java.util.ArrayList<String>();
        for (var type : types) {
            names.add(switch (type) {
                case WOODCUTTING -> "벌목";
                case MINING -> "채광";
                case FISHING -> "낚시";
                case FARMING -> "농사";
                case SKINNING -> "도축";
                default -> type.getId();
            });
        }
        return String.join("·", names);
    }

    private ConfigurationSection requireSection(String path) {
        var section = getConfig().getConfigurationSection(path);
        if (section == null) {
            throw new IllegalArgumentException(path + " 섹션이 필요합니다.");
        }
        return section;
    }

    /**
     * 전문 슬롯 확장 비용(LICENSE-REQ-014). 키가 없는 기존 서버 설정은 기획값(기본 3칸·최대 9칸일 때)을 쓴다.
     * 칸 수가 기획과 다른데 키가 없으면 확장을 끈다(임의 비용을 만들지 않는다).
     */
    private java.util.List<Long> expansionCredits(org.bukkit.configuration.ConfigurationSection slots, int base, int maximum) {
        if (slots.contains("expansion-credits")) {
            var raw = slots.getList("expansion-credits", java.util.List.of());
            var costs = new java.util.ArrayList<Long>();
            for (var value : raw) {
                if (!(value instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())) {
                    throw new IllegalArgumentException("license.professional.slots.expansion-credits는 정수 목록이어야 합니다: " + value);
                }
                costs.add(number.longValue());
            }
            return costs;
        }
        if (maximum - base == ProfessionalSlotSettings.PLANNED_EXPANSION_CREDITS.size()) {
            return ProfessionalSlotSettings.PLANNED_EXPANSION_CREDITS;
        }
        getLogger().warning("license.professional.slots.expansion-credits가 없고 칸 수가 기획(3~9칸)과 달라 슬롯 확장을 끕니다.");
        return java.util.List.of();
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
