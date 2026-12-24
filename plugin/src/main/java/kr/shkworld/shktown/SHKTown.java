package kr.shkworld.shktown;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import kr.shkworld.shktown.bootstrap.EconomyBootstrap;
import kr.shkworld.shktown.bootstrap.LivingBootstrap;
import kr.shkworld.shktown.bootstrap.MarketBootstrap;
import kr.shkworld.shktown.command.admin.LicenseCommands;
import kr.shkworld.shktown.command.admin.ServerCommands;
import kr.shkworld.shktown.config.reload.LiveConfigs;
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
    private static final String DRAIN_TIMEOUT = "shutdown.drain-timeout-seconds";
    private static final String DRAIN_LEAD = "maintenance.drain-lead-seconds";
    private static final int DEFAULT_DRAIN_TIMEOUT_SECONDS = 30;
    private static final int DEFAULT_MAINTENANCE_DRAIN_LEAD_SECONDS = 30;
    /** HikariCP 기본값과 같다. config.yml database.maximum-pool-size로 바꾼다. */
    private static final int DEFAULT_POOL_SIZE = 10;
    private static final int MAX_DRAIN_TIMEOUT_SECONDS = 600;
    private HikariDataSource licenseDatabase;
    /** 알파 플레이 데이터 수집. DB 연결을 닫기 전에 먼저 닫는다. */
    private kr.shkworld.shktown.bootstrap.AlphaDataBootstrap alphaData;
    /** 적용 중인 time.yml 버전 (알파 데이터 설정 스냅샷, /shktime reload 감사 기록). */
    private kr.shkworld.shktown.config.time.TimeConfigVersion timeVersion;
    private kr.shkworld.shktown.command.admin.TimeCommands timeCommands;
    private kr.shkworld.shktown.listener.theft.VendingTheft vendingTheft;
    private kr.shkworld.shktown.listener.civil.StolenGoodsGuard stolenGoods;
    private kr.shkworld.shktown.listener.item.ItemSafetyListener itemSafety;
    /** 지금 우클릭이 앞에 선 사람의 프로필을 여는 것인가. */
    private java.util.function.Predicate<org.bukkit.entity.Player> profileClick = player -> false;
    /** 퇴근할 때 회수하는 공무직 전용 물품 ID. */
    private volatile java.util.Set<String> issuedItems = java.util.Set.of();
    private kr.shkworld.shktown.listener.pawn.Pawnshop pawnshop;
    private TutorialLicenseGrantService tutorialGrants;
    private volatile TutorialLicenseGrantSettings tutorialGrantSettings;
    /** 정착 지원금. DB가 없거나 준비에 실패하면 null(지급 안 함). */
    private kr.shkworld.shktown.bootstrap.SettlementPayout settlement;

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
    private kr.shkworld.shktown.service.phone.RecentApps recentApps;
    /** 폰 안내 창: Messages.send로 보낸 안내를 폰 화면 안에 다시 보여 준다 (msg_line_1~3, msg_age). */
    private final kr.shkworld.shktown.service.phone.PhoneToast phoneToast =
            new kr.shkworld.shktown.service.phone.PhoneToast(java.time.Clock.systemUTC());
    /** 은행 (장부·송금). DB가 없거나 초기화에 실패하면 null. */
    private kr.shkworld.shktown.bootstrap.BankBootstrap bank;
    /** 프리미엄 상태·전용 엔더창고. 초기화에 실패하면 null. */
    private kr.shkworld.shktown.bootstrap.PremiumBootstrap premium;
    /** 추가 인벤토리 (크레딧 §3.다). 테이블을 만들지 못하면 null. */
    private kr.shkworld.shktown.listener.storage.ExtraInventory extraInventory;
    private kr.shkworld.shktown.bootstrap.GmBootstrap gm;
    /** 폰 연락처·문자. 초기화에 실패하면 null. */
    private kr.shkworld.shktown.service.phone.PhoneContacts phoneContacts;
    /** 내비 (navigation.yml). */
    private kr.shkworld.shktown.service.navigation.Navigation navigation;
    private kr.shkworld.shktown.service.transit.TransitUse transitUse;
    private kr.shkworld.shktown.service.transit.TransitReturns transitReturns;
    private kr.shkworld.shktown.service.transit.TaxiDesk taxiDesk;
    private kr.shkworld.shktown.listener.combat.CombatTracker combat;
    private kr.shkworld.shktown.service.transit.TransitDisplays transitDisplays;
    /** 폰 배지: 받을 수 있는 선물 수. 선물함이 꺼져 있으면 null. */
    private kr.shkworld.shktown.service.gift.GiftBadge giftBadge;
    /** CraftEngine이 없거나 equipment.yml이 잘못되면 null. */
    private kr.shkworld.shktown.service.equipment.EquipmentService equipment;
    private kr.shkworld.shktown.service.equipment.LookService looks;
    /** 상자, 서적, 꾸러미 열기가 함께 쓴다. */
    private final kr.shkworld.shktown.listener.item.OpenGuard openGuard = new kr.shkworld.shktown.listener.item.OpenGuard();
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
    /** 전기충격기에 맞았거나 체포돼 움직이지 못하는 사람. */
    private final kr.shkworld.shktown.core.civil.Restraints restraints = new kr.shkworld.shktown.core.civil.Restraints();
    private kr.shkworld.shktown.service.medical.EmergencyDispatch emergency;
    private kr.shkworld.shktown.service.medical.MedicalTreatments treatments;
    private kr.shkworld.shktown.service.medical.UniformSpeedService uniformSpeed;
    private MarketBootstrap market;
    private EconomyBootstrap economy;
    private kr.shkworld.shktown.command.npc.NpcDeals npcDeals;
    /** 시작할 때 한 번만 읽는다 (옛 키 경고가 모듈마다 반복 출력되지 않게). */
    private Messages messages;
    /** 플레이어가 보고 있는 Glyphwork 화면. */
    private kr.shkworld.shktown.integration.glyphwork.OpenScreen openScreen = kr.shkworld.shktown.integration.glyphwork.OpenScreen.NONE;
    /** 관리 행위 사유·기록 (POL-101). 점검·안전 종료가 DB보다 먼저 켜지므로 DB는 나중에 붙인다. */
    private kr.shkworld.shktown.service.audit.AdminAudit adminAudit;
    /** 서버를 끄지 않고 다시 읽는 설정 (/shktown reload). 기능을 켜는 쪽이 자기 파일을 등록한다. */
    private kr.shkworld.shktown.config.reload.LiveConfigs configs;

    /** 열린 화면에 방금 온 안내를 보여 주고, 보일 시간이 지나면 지운다. 어느 스레드에서나 불린다. */
    private void showOnScreen(java.util.UUID id) {
        if (!isEnabled()) {
            return;
        }
        Runnable redraw = () -> {
            var player = getServer().getPlayer(id);
            if (player != null) {
                openScreen.redraw(player);
            }
        };
        getServer().getScheduler().runTask(this, redraw);
        getServer().getScheduler().runTaskLater(this, redraw, kr.shkworld.shktown.service.phone.PhoneToast.SHOWN_TICKS);
    }

    @Override
    public void onEnable() {
        long enableStartedNanos = System.nanoTime();
        saveDefaultConfig();
        messages = Messages.load(this);
        messages.showChances(getConfig().getBoolean("ui.show-chances", false));
        var menuNotice = new kr.shkworld.shktown.listener.MenuNotice(this);
        getServer().getPluginManager().registerEvents(menuNotice, this);
        openScreen = kr.shkworld.shktown.integration.glyphwork.OpenScreen.of(this);
        messages.onSent((player, message) -> {
            phoneToast.sent(player, message);
            menuNotice.sent(player, message);
            showOnScreen(player);
        });
        messages.onRefused(menuNotice::refused);
        messages.onScreen(new kr.shkworld.shktown.listener.ScreenNotices(this, openScreen, phoneToast, menuNotice)::take);
        getServer().getPluginManager().registerEvents(new kr.shkworld.shktown.listener.StaleNotice(player -> {
            phoneToast.clicked(player);
            menuNotice.clicked(player);
        }), this);
        // 시간 배율·리셋 주기(time.yml): 활동 코드가 시간을 쓰는 순간 읽으므로 가장 먼저 읽어 둔다.
        kr.shkworld.shktown.config.time.TimeSettings.reload(this);
        timeVersion = new kr.shkworld.shktown.config.time.TimeConfigVersion(this);
        timeVersion.refresh();
        // 위치 레지스트리(locations.yml): 좌표를 쓰는 콘텐츠가 ref를 풀 수 있도록 다른 설정보다 먼저 읽는다.
        locations = new kr.shkworld.shktown.config.location.Locations(this);
        locations.reload();
        // NPC 위치 점검은 Citizens가 NPC를 불러온 뒤(기동이 끝난 다음 틱)에 한다.
        getServer().getScheduler().runTask(this, locations::checkNpcs);
        // 안전 종료 거절 문구 (채팅·액션바·상점 거절 사유가 모두 문자열로 쓴다)
        gate.refusal(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(messages.get("common.draining")));
        npcDeals = new kr.shkworld.shktown.command.npc.NpcDeals(this, messages);
        npcDeals.enable();
        economy = new EconomyBootstrap(this);
        adminAudit = kr.shkworld.shktown.service.audit.AdminAudit.load(this, messages);
        configs = new kr.shkworld.shktown.config.reload.LiveConfigs(
                name -> kr.shkworld.shktown.config.ServerYaml.load(this, name + ".yml"), getConfig(), this::reloadConfig);
        new kr.shkworld.shktown.command.admin.ReloadCommand(this, messages, adminAudit, configs, locations).enable();
        configs.registerKeys(yaml -> {
            var reasons = kr.shkworld.shktown.service.audit.AdminAudit.reasons(yaml);
            return kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(() -> adminAudit.reasons().replace(reasons));
        }, "admin-audit.reasons");
        configs.registerKeys(yaml -> LiveConfigs.Change.of(
                () -> messages.showChances(yaml.getBoolean("ui.show-chances", false))), "ui.show-chances");
        // 안전 종료는 DB·설정 오류와 무관하게 항상 쓸 수 있어야 한다.
        enableSafeShutdown();
        try {
            enableMaintenance();
        } catch (RuntimeException | LinkageError e) {
            getLogger().log(Level.SEVERE, "점검 예약(/shkmaint)을 켜지 못했습니다. Maintenance 플러그인 버전을 확인해 주세요.", e);
        }
        // 상점 보호는 다른 초기화보다 먼저, 그와 독립적으로 켠다 (DB·설정 오류와 무관하게 접속 조건·거래 차단 유지).
        market = new MarketBootstrap(this);
        market.enable(gate, messages, adminAudit);
        var dev = new kr.shkworld.shktown.command.admin.DevCommands(this,
                getConfig().getBoolean("dev-commands.enabled", false), () -> licenseDatabase, adminAudit);
        getCommand("shkdev").setExecutor(dev);
        getCommand("shkdev").setTabCompleter(dev);
        var devMenu = new kr.shkworld.shktown.command.admin.DevMenu(this, messages, dev,
                kr.shkworld.shktown.integration.craftengine.CustomItems::ids, dev::canUse);
        devMenu.enable();
        dev.menu(devMenu::open, getConfig().getString("dev-commands.gui.reason", "개발 GUI"));
        var devPresets = kr.shkworld.shktown.command.admin.DevPresetCommands.create(this,
                getConfig().getBoolean("dev-commands.enabled", false), dev, adminAudit, messages, () -> licenseDatabase);
        dev.presets(devPresets);
        configs.registerKeys(devPresets::prepareReload, "dev-commands.presets", "dev-commands.preset-options");
        // 나머지 gui 값은 메뉴를 열 때마다 읽는다.
        configs.registerKeys(yaml -> kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(
                () -> dev.menu(devMenu::open, yaml.getString("dev-commands.gui.reason", "개발 GUI"))), "dev-commands.gui");
        timeCommands = new kr.shkworld.shktown.command.admin.TimeCommands(this, adminAudit, timeVersion);
        timeCommands.enable();
        kr.shkworld.shktown.command.CommandTabs.register(this, adminAudit.reasons());
        // 바닐라 발전 과제·레시피 해금 차단 (POL-067). 서버 설정(spigot.yml '*')과 함께 쓴다. DB와 무관하게 켠다.
        getServer().getPluginManager().registerEvents(new kr.shkworld.shktown.listener.VanillaAdvancementBlocker(), this);
        // 아이템 안전 규칙(투척 금지·거래 불가 전달 차단)도 DB·설정 오류와 무관하게 켠다.
        itemSafety = new kr.shkworld.shktown.listener.item.ItemSafetyListener(
                messages, getConfig().getBoolean("item-safety.block-player-drop", true),
                getConfig().getBoolean("item-safety.block-container-transfer", true));
        getServer().getPluginManager().registerEvents(itemSafety, this);
        configs.registerKeys(yaml -> kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(() -> itemSafety.reload(
                yaml.getBoolean("item-safety.block-player-drop", true),
                yaml.getBoolean("item-safety.block-container-transfer", true))), "item-safety");
        // 월드 보호 (개발자 결정 2026-12-21): 알파 월드에서 일반 유저의 블록 설치·파괴를 막는다. 농사 구역은 농사 규칙이 맡는다.
        // worlds는 논리 이름(locations.yml worlds). 25565는 island1 → playtest, island2 → island2.
        var worldGuard = new kr.shkworld.shktown.listener.world.WorldBuildGuard(protectedWorlds(getConfig()),
                name -> locations.registry().realWorld(name),
                (world, x, y, z) -> livingJobs != null && livingJobs.inFarmingZone(world, x, y, z), messages);
        getServer().getPluginManager().registerEvents(worldGuard, this);
        if (getServer().getPluginManager().isPluginEnabled("CraftEngine")) {
            getServer().getPluginManager().registerEvents(new kr.shkworld.shktown.listener.world.FurnitureBuildGuard(worldGuard), this);
        }
        logProtectedWorlds(protectedWorlds(getConfig()));
        configs.registerKeys(yaml -> {
            var worlds = protectedWorlds(yaml);
            return kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(() -> {
                worldGuard.reload(worlds);
                logProtectedWorlds(worlds);
            });
        }, "world-protection");
        kr.shkworld.shktown.integration.craftengine.StartupPackBuild.register(this);
        // 폐기된 아이템 ID 바꾸기 (config.yml legacy-items). CraftEngine 아이템이라 CraftEngine이 있을 때만.
        if (getServer().getPluginManager().isPluginEnabled("CraftEngine")) {
            try {
                var legacy = kr.shkworld.shktown.listener.item.LegacyItems.register(this);
                configs.registerKeys(yaml -> {
                    var known = new java.util.ArrayList<String>();
                    kr.shkworld.shktown.listener.item.LegacyItems.usable(
                            kr.shkworld.shktown.listener.item.LegacyItems.read(getConfig()), known::add);
                    var missing = new java.util.ArrayList<String>();
                    var next = kr.shkworld.shktown.listener.item.LegacyItems.usable(
                            kr.shkworld.shktown.listener.item.LegacyItems.validate(
                                    kr.shkworld.shktown.listener.item.LegacyItems.read(yaml)), missing::add);
                    kr.shkworld.shktown.config.reload.LiveConfigs.rejectNew("legacy-items", known, missing);
                    return kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(() -> legacy.reload(next));
                }, "legacy-items");
                legacy.start(kr.shkworld.shktown.listener.item.LegacyItems.read(getConfig()));
            } catch (IllegalArgumentException e) {
                getLogger().severe("설정 오류: " + e.getMessage());
            }
        }
        // 스마트폰 (smartphone.md). CraftEngine 아이템이므로 CraftEngine이 있을 때만 켠다.
        if (getServer().getPluginManager().isPluginEnabled("CraftEngine") && getConfig().getBoolean("phone.enabled", true)) {
            try {
                smartphone = new kr.shkworld.shktown.listener.phone.Smartphone(this, messages,
                        kr.shkworld.shktown.listener.phone.Smartphone.itemId(getConfig()),
                        kr.shkworld.shktown.listener.phone.Smartphone.menu(getConfig()));
                smartphone.fainted(this::fainted);
                smartphone.enable();
                itemSafety.keepInBag(smartphone::isPhone);
                configs.registerKeys(smartphone::prepareReload, "phone.item-id", "ui.phone-menu");
            } catch (RuntimeException e) {
                getLogger().log(Level.SEVERE, "스마트폰을 초기화하지 못했습니다.", e);
                smartphone = null;
            }
        }
        if (getServer().getPluginManager().isPluginEnabled("Citizens")) {
            kr.shkworld.shktown.listener.npc.NpcClickPace.register(this);
        }
        if (getServer().getPluginManager().isPluginEnabled("AxTrade")) {
            kr.shkworld.shktown.listener.item.AxTradeGuard.register(this, messages,
                    (giver, item) -> police != null && police.keptInArmory(item)
                            || stolenGoods != null && stolenGoods.keeps(giver, item));
            kr.shkworld.shktown.listener.item.AxTradeLedger.register(this);
            kr.shkworld.shktown.listener.item.AxTradeSummary.register(this, messages);
        }
        // 낚시 차단기도 다른 초기화와 무관하게 먼저 켠다: 이후 초기화가 실패하면 CustomFishing 보상이 막힌 채로 남는다.
        if (getServer().getPluginManager().isPluginEnabled("CustomFishing")) {
            fishingGuard = FishingGuard.register(this, messages, locations);
        }
        // 농사 차단기도 같다: 초기화가 실패하면 CustomCrops 심기·수확이 막힌 채로 남는다 (farming.md).
        if (getServer().getPluginManager().isPluginEnabled("CustomCrops")) {
            farmingGuard = FarmingGuard.register(this, messages);
        }

        try {
            var tutorialSettings = tutorialGrantSettings(getConfig());

            professionalSlots = kr.shkworld.shktown.config.ProfessionalSlotConfig.read(getConfig(), getLogger()::warning);

            connectTutorialGrants(tutorialSettings);
            // 기동 소요 시간(스키마 이전 포함). 알파 직전 부하 측정(load-idle)이 이 한 줄을 읽어 결과에 남긴다.
            getLogger().info("기동 소요 " + (System.nanoTime() - enableStartedNanos) / 1_000_000 + "ms (스키마 이전 포함)");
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
        var contacts = new kr.shkworld.shktown.service.phone.PhoneContacts(this, licenseDatabase,
                new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), storage, messages,
                kr.shkworld.shktown.service.phone.PhoneContacts.Settings.load(getConfig()),
                kr.shkworld.shktown.bootstrap.BankBootstrap.ZONE, this::fainted, openScreen);
        configs.registerKeys(contacts::prepareReload, "phone.contacts", "phone.sms");
        contacts.enable();
        return contacts;
    }

    /** 생활 직업(체력)이 꺼져 있으면 기절도 없다. 아무 스레드에서나 부른다. */
    private boolean fainted(java.util.UUID player) {
        var living = livingJobs;
        return living != null && living.health() != null && living.health().isFainted(player);
    }

    private static int drainSeconds(ConfigurationSection config, String key, int fallback) {
        int seconds = config.getInt(key, fallback);
        if (seconds < 1 || seconds > MAX_DRAIN_TIMEOUT_SECONDS) {
            throw new IllegalArgumentException(key + "는 1~" + MAX_DRAIN_TIMEOUT_SECONDS + " 사이여야 합니다 (" + seconds + ")");
        }
        return seconds;
    }

    /** 켤 때는 잘못된 값이어도 멈추지 않고 기본값을 쓴다. */
    private int drainSecondsAtStart(String key, int fallback) {
        try {
            return drainSeconds(getConfig(), key, fallback);
        } catch (IllegalArgumentException e) {
            getLogger().warning(e.getMessage() + ". 기본값 " + fallback + "초를 씁니다.");
            return fallback;
        }
    }

    /** /shkstop과 신규 접속 차단. 대기 조건은 플레이어 DB 작업과 진행 중 거래 (operations.md). */
    private void enableSafeShutdown() {
        int seconds = drainSecondsAtStart(DRAIN_TIMEOUT, DEFAULT_DRAIN_TIMEOUT_SECONDS);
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
        configs.registerKeys(yaml -> {
            var timeout = Duration.ofSeconds(drainSeconds(yaml, DRAIN_TIMEOUT, DEFAULT_DRAIN_TIMEOUT_SECONDS));
            return kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(() -> shutdown.timeout(timeout));
        }, DRAIN_TIMEOUT);
        shutdown.enable();
        new ServerCommands(this, shutdown, adminAudit).enable();
    }

    /** /shkmaint: Maintenance 플러그인 점검 예약 + 켜지기 직전 신규 요청 차단 (operations.md 8.1). */
    private void enableMaintenance() {
        if (!getServer().getPluginManager().isPluginEnabled("Maintenance")) {
            getLogger().warning("Maintenance 플러그인이 없어 /shkmaint를 쓸 수 없습니다.");
            return;
        }
        int lead = drainSecondsAtStart(DRAIN_LEAD, DEFAULT_MAINTENANCE_DRAIN_LEAD_SECONDS);
        var refusal = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(messages.get("maintenance.draining"));
        var flow = new kr.shkworld.shktown.core.common.MaintenanceFlow(gate,
                kr.shkworld.shktown.service.MaintenanceBridge.connect(getServer()), Duration.ofSeconds(lead), refusal);
        configs.registerKeys(yaml -> {
            var next = Duration.ofSeconds(drainSeconds(yaml, DRAIN_LEAD, DEFAULT_MAINTENANCE_DRAIN_LEAD_SECONDS));
            return kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(() -> flow.drainLead(next));
        }, DRAIN_LEAD);
        new kr.shkworld.shktown.command.admin.MaintenanceCommands(this, flow, Clock.systemUTC(), adminAudit).enable();
    }

    /** 장비 (equipment.yml). 설정이 잘못되면 장비만 끈다. 이미 착용한 장비는 플레이어 데이터에 그대로 남는다. */
    private void enableEquipment() {
        try {
            var service = new kr.shkworld.shktown.service.equipment.EquipmentService(this, messages,
                    kr.shkworld.shktown.config.equipment.EquipmentConfig.load(
                            kr.shkworld.shktown.config.ServerYaml.load(this, "equipment.yml")), enchantMods());
            new kr.shkworld.shktown.listener.equipment.EquipmentListener(this, service).enable();
            var menu = new kr.shkworld.shktown.listener.equipment.EquipmentMenu(this, messages, service);
            menu.enable();
            looks = new kr.shkworld.shktown.service.equipment.LookService(this, messages, service);
            var lookMenu = new kr.shkworld.shktown.listener.equipment.LookMenu(this, messages, service, looks, menu, lookUnlock(),
                    new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase));
            lookMenu.enable();
            // 전투 판정은 뒤에서 만든다
            var combatGear = new kr.shkworld.shktown.listener.equipment.CombatGear(this, messages,
                    player -> combat != null && combat.fighting(player));
            combatGear.enable();
            new kr.shkworld.shktown.listener.equipment.LookListener(this, looks, lookMenu).enable();
            new kr.shkworld.shktown.command.equipment.EquipmentCommands(this, messages, service, menu, looks, lookMenu, combatGear,
                    adminAudit)
                    .enable();
            configs.register("equipment", yaml -> {
                var next = kr.shkworld.shktown.config.equipment.EquipmentConfig.load(yaml);
                return LiveConfigs.Change.of(() -> service.reload(next));
            });
            configs.register("enchant-mod", yaml -> {
                var next = kr.shkworld.shktown.config.equipment.EnchantModConfig.load(yaml);
                return LiveConfigs.Change.of(() -> service.reload(next));
            });
            equipment = service;
            getLogger().info("[장비] 품목 " + service.config().items().size() + "종, 인첸트 " + service.options().enchants().size()
                    + "종, 개조 " + service.options().mods().size() + "종");
        } catch (IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "장비를 초기화하지 못했습니다(equipment.yml 확인).", e);
        }
    }

    /** 상대 프로필 창 (config.yml profile). */
    private void enableProfile() {
        if (equipment == null) {
            return;
        }
        var trades = new kr.shkworld.shktown.listener.profile.TradeRequests(this, messages);
        trades.enable();
        var transfers = bank == null ? null : bank.transfers();
        if (transfers != null) {
            transfers.menu(getConfig().getString("ui.transfer-menu", ""));
            configs.registerKeys(yaml -> LiveConfigs.Change.of(
                    () -> transfers.menu(yaml.getString("ui.transfer-menu", ""))), "ui.transfer-menu");
        }
        var menu = new kr.shkworld.shktown.listener.profile.ProfileMenu(this, messages, equipment, trades, transfers, phoneContacts,
                profileRange(getConfig()));
        configs.registerKeys(yaml -> {
            double range = profileRange(yaml);
            return LiveConfigs.Change.of(() -> menu.range(range));
        }, "profile.range");
        getServer().getPluginManager().registerEvents(menu, this);
        var opener = new kr.shkworld.shktown.listener.profile.ProfileOpener(this, menu, this::usedOnPeople);
        getServer().getPluginManager().registerEvents(opener, this);
        profileClick = opener::claims;
        if (smartphone != null) {
            smartphone.yields(opener::claims);
        }
    }

    private static double profileRange(org.bukkit.configuration.ConfigurationSection config) {
        return Math.clamp(config.getDouble("profile.range", 5), 1, 6);
    }

    /** 치료 도구나 경찰 장비처럼 사람에게 쓰는 물건인가. */
    private boolean usedOnPeople(org.bukkit.inventory.ItemStack item) {
        var id = kr.shkworld.shktown.integration.craftengine.CustomItems.id(item);
        return id != null && (treatments != null && treatments.uses(id) || emergency != null && emergency.uses(id)
                || police != null && police.keptInArmory(item));
    }

    /** 인첸트와 개조 (enchant-mod.yml). 잘못되면 둘만 끄고 장비는 그대로 쓴다. */
    private kr.shkworld.shktown.config.equipment.EnchantModConfig enchantMods() {
        try {
            return kr.shkworld.shktown.config.equipment.EnchantModConfig.load(
                    kr.shkworld.shktown.config.ServerYaml.load(this, "enchant-mod.yml"));
        } catch (IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "인첸트와 개조를 초기화하지 못했습니다(enchant-mod.yml 확인).", e);
            return kr.shkworld.shktown.config.equipment.EnchantModConfig.NONE;
        }
    }

    /** 벌목·채광·낚시 상자 열기와 상자에서 나온 수련서 쓰기 (loot-boxes.yml). */
    private void enableLootBoxes(LifeLicenseRepository licenses) {
        try {
            var config = kr.shkworld.shktown.config.item.LootBoxConfig.load(
                    kr.shkworld.shktown.config.ServerYaml.load(this, "loot-boxes.yml"));
            var boxes = new kr.shkworld.shktown.listener.item.LootBoxes(this, messages, gate, openGuard, config);
            var manuals = new kr.shkworld.shktown.listener.item.LifeManuals(this, messages, gate,
                    new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), licenses, config);
            kr.shkworld.shktown.service.item.Untradable.byItemId(config.manuals().keySet());
            boxes.enable();
            manuals.enable();
            configs.register("loot-boxes", yaml -> {
                var next = kr.shkworld.shktown.config.item.LootBoxConfig.load(yaml);
                return LiveConfigs.Change.of(() -> {
                    boxes.reload(next);
                    manuals.reload(next);
                    kr.shkworld.shktown.service.item.Untradable.byItemId(next.manuals().keySet());
                });
            });
        } catch (IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "상자 열기를 초기화하지 못했습니다(loot-boxes.yml 확인).", e);
        }
    }

    /** 마법부여장과 개조 창, 서적과 꾸러미 열기, 시험용 옷. NPC를 눌러서만 여는 창은 명령으로 치면 거절한다. */
    private void enableEnchantBenches(kr.shkworld.shktown.listener.equipment.GearPayments payments) {
        var bench = new kr.shkworld.shktown.listener.equipment.EnchantBench(this, messages, equipment, gate, payments, player -> {
            var vault = getServer().getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
            return vault == null ? 0 : vault.getProvider().getBalance(player);
        });
        bench.enable();
        var mods = new kr.shkworld.shktown.listener.equipment.ModBench(this, messages, equipment, gate);
        mods.enable();
        new kr.shkworld.shktown.listener.equipment.ScrollOpener(this, messages, equipment, gate, mods, openGuard).enable();
        var testWear = new kr.shkworld.shktown.listener.equipment.TestWearMenu(this, messages);
        testWear.enable();
        npcMenu("마법부여장", bench::open);
        npcMenu("시험옷", testWear::open);
    }

    /** NPC가 여는 창의 명령. */
    private void npcMenu(String name, java.util.function.Consumer<org.bukkit.entity.Player> open) {
        java.util.Objects.requireNonNull(getCommand(name), "plugin.yml에 없는 명령: " + name).setExecutor((sender, command, label, args) -> {
            if (!(sender instanceof org.bukkit.entity.Player player)) {
                messages.send(sender, "common.player-only");
            } else if (!npcDeals.refuses(player)) {
                open.accept(player);
            }
            return true;
        });
    }

    /** 공무직 전용 물품은 가방 밖으로 떨어지지 않고, 전용 장비에는 인첸트와 개조를 할 수 없다 (ENCH-REQ-002). */
    private void issuedGear(java.util.Set<String> items) {
        issuedItems = items;
        if (equipment != null) {
            equipment.issued(items::contains);
        }
    }

    /** 외형 장비창 해금 결제. 크레딧 장부를 준비하지 못하면 null이고 해금만 막는다. */
    private kr.shkworld.shktown.service.equipment.LookUnlock lookUnlock() throws IOException {
        var credits = new kr.shkworld.shktown.persistence.credit.CreditStorage();
        try {
            credits.initialize(licenseDatabase);
        } catch (SQLException e) {
            getLogger().log(Level.SEVERE, "크레딧 장부를 준비하지 못했습니다. 외형 장비창 해금을 막습니다.", e);
            return null;
        }
        return new kr.shkworld.shktown.service.equipment.LookUnlock(licenseDatabase, credits);
    }

    /** 공통 체력의 사망 페널티를 경제에 연결한다 (영수증 검증된 MeowEco가 없으면 페널티 없음). 비율은 사망할 때마다 읽는다. */
    private void connectDeathPenalty(String currency) {
        var health = livingJobs == null ? null : livingJobs.health();
        if (health == null) {
            return;
        }
        // 의료보험(POL-045): 사망 때 기본 인벤토리의 보험 1개를 쓰고 페널티를 면제한다 (크레딧 기획서 §3.마)
        kr.shkworld.shktown.service.health.DeathInsurance insurance = id -> {
            var player = getServer().getPlayer(id);
            return player != null && kr.shkworld.shktown.service.credit.LifeInsurance.consume(player);
        };
        var penalty = economy.deathPenalties(licenseDatabase, currency, () -> health.config().penaltyPercent(), messages,
                insurance);
        if (penalty == null) {
            getLogger().warning("사망 페널티: 꺼짐 (영수증 출금을 쓸 수 없음)");
            return;
        }
        health.deathPenalty(penalty);
        getLogger().info("사망 페널티: 보유 돈의 " + health.config().penaltyPercent().toPlainString() + "% [임시]");
    }

    /** 공무직 근무 (T-CORE-028). civil-service.yml이 잘못되면 공무직만 끈다. */
    private void enableCivilService(kr.shkworld.shktown.persistence.treasury.TreasuryStorage treasury,
                                    kr.shkworld.shktown.listener.treasury.DeficitAlerts alerts,
                                    Map<String, kr.shkworld.shktown.command.civil.CivilCommands.Extension> extensions) {
        try {
            var yaml = kr.shkworld.shktown.config.ServerYaml.load(this, "civil-service.yml");
            var rules = kr.shkworld.shktown.config.civil.CivilConfig.parse(yaml);
            // 의료청 [의료] 물품은 본인 기본 인벤토리·장비 칸에서만 옮긴다 (MEDICAL-REQ-014)
            kr.shkworld.shktown.service.item.Untradable.ownInventoryOnly(rules.ownInventoryOnlyItems());
            issuedGear(rules.issuedItems());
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
            var service = civil;
            // 기관장은 전문 라이센스 슬롯을 전부 점유한다 (POL-106): 소속에서 파생하므로 전문 라이센스 서비스에 판정만 연결한다.
            var licenses = professions == null ? null : professions.licenses();
            if (licenses != null) {
                licenses.headCheck(kr.shkworld.shktown.service.civil.CivilHeads.check(service::rules, storage));
            }
            civil.enable();
            if (equipment != null) {
                // 인벤토리 밖의 기관 장비도 퇴근하면 사라진다 (EQUIP-REQ-074)
                civil.wornRemover((player, items) -> equipment.remove(player, items) + looks.remove(player, items));
            }
            if (looks != null) {
                looks.onDuty(id -> service.session(id).filter(session -> session.onDuty()).isPresent());
                service.onDutyStart(looks::update);
                service.onDutyResume(looks::update);
                service.onDutyEnd(id -> {
                    var player = getServer().getPlayer(id);
                    if (player != null) {
                        looks.update(player);
                    }
                });
            }
            var radio = new kr.shkworld.shktown.service.civil.CivilRadio(this, civil, messages, channels);
            radio.enable();
            var alert = new kr.shkworld.shktown.service.civil.CivilAlert(this, storage, tasks, radio, messages, alertLevels);
            alert.enable();
            // 경찰 (civil-service.yml police): 전력질주·장비 보관 제한·비상 무기고·시스템 범죄 인원 조건
            var policeRules = kr.shkworld.shktown.config.civil.CivilConfig.police(yaml);
            police = new kr.shkworld.shktown.service.civil.PoliceService(civil, policeRules);
            var policeService = police;
            var sprint = new kr.shkworld.shktown.listener.civil.PoliceSprintListener(this, civil, policeRules, messages);
            sprint.enable();
            var equipment = new kr.shkworld.shktown.listener.civil.PoliceEquipmentListener(this, civil, policeRules,
                    locations, messages);
            equipment.enable();
            var tools = new kr.shkworld.shktown.listener.civil.PoliceToolListener(this,
                    kr.shkworld.shktown.config.civil.CivilConfig.policeTools(yaml), restraints,
                    new kr.shkworld.shktown.listener.civil.PoliceToolListener.Checks(
                            player -> service.working(player, policeRules.agency()), this::fainted,
                            id -> vendingTheft != null && vendingTheft.omened(id)), messages,
                    (officer, suspect) -> {
                        if (vendingTheft != null) {
                            vendingTheft.arrested(suspect);
                        }
                    });
            getServer().getPluginManager().registerEvents(tools, this);
            new kr.shkworld.shktown.listener.civil.RestraintListener(restraints, messages).enable(this);
            stolenGoods = new kr.shkworld.shktown.listener.civil.StolenGoodsGuard(this::fainted, tools::stolen, messages);
            getServer().getPluginManager().registerEvents(stolenGoods, this);
            itemSafety.keepInBag(stolenGoods::stolen);
            itemSafety.keepInBag(item -> issuedItems.contains(kr.shkworld.shktown.integration.craftengine.CustomItems.id(item)));
            if (livingJobs != null && livingJobs.health() != null) {
                livingJobs.health().downed(stolenGoods::downed);
            }
            var armory = new kr.shkworld.shktown.service.civil.CivilArmory(this, storage, tasks, radio, alert, messages,
                    policeRules);
            armory.enable();
            extensions.put("비상무기고", new kr.shkworld.shktown.command.civil.CivilArmoryCommand(civil, armory, messages));
            enablePoliceTeleport(yaml, policeRules, tasks);
            enablePoliceGear(yaml, rules, policeRules, treasury, alerts, tasks);
            var commands = new kr.shkworld.shktown.command.civil.CivilCommands(this, civil, alert, rankQuotas, storage,
                    tasks, messages, extensions, adminAudit, licenses);
            commands.enable();
            if (livingJobs != null) {
                // 폰 공무직 앱 값 (근무 시간·급여·추가근무 대기·승인 목록)
                livingJobs.placeholders(new kr.shkworld.shktown.service.civil.CivilPlaceholders(civil)::placeholder, "civil_");
            }
            configs.register("civil-service", next -> {
                var nextRules = kr.shkworld.shktown.config.civil.CivilConfig.parse(next);
                service.checkReload(nextRules);
                var nextChannels = kr.shkworld.shktown.service.civil.CivilRadio.parse(
                        next.getConfigurationSection("radio"), nextRules);
                radio.checkReload(nextChannels);
                var nextAlerts = kr.shkworld.shktown.service.civil.CivilAlert.parse(
                        next.getConfigurationSection("alert-levels"), nextRules);
                var nextQuotas = kr.shkworld.shktown.command.civil.CivilCommands.parseRankQuotas(
                        next.getConfigurationSection("rank-quotas"), nextRules);
                var nextPolice = kr.shkworld.shktown.config.civil.CivilConfig.police(next);
                if (!nextPolice.agency().equals(policeRules.agency())) {
                    throw new IllegalArgumentException("police.agency는 재시작해야 바꿀 수 있습니다: " + nextPolice.agency());
                }
                kr.shkworld.shktown.listener.civil.PoliceSprintListener.effect(nextPolice);
                var nextTools = kr.shkworld.shktown.config.civil.CivilConfig.policeTools(next);
                return LiveConfigs.Change.of(() -> {
                    service.reload(nextRules);
                    kr.shkworld.shktown.service.item.Untradable.ownInventoryOnly(nextRules.ownInventoryOnlyItems());
                    issuedGear(nextRules.issuedItems());
                    radio.reload(nextChannels);
                    alert.reload(nextAlerts);
                    commands.rankQuotas(nextQuotas);
                    policeService.reload(nextPolice);
                    sprint.reload(nextPolice);
                    equipment.reload(nextPolice);
                    tools.reload(nextTools);
                    armory.reload(nextPolice);
                });
            });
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
        var live = new java.util.concurrent.atomic.AtomicReference<>(config);
        java.util.function.Supplier<kr.shkworld.shktown.core.civil.PoliceTeleport.Resolved> places =
                () -> kr.shkworld.shktown.core.civil.PoliceTeleport.resolve(live.get(), locations.registry());
        var known = new java.util.concurrent.atomic.AtomicReference<java.util.List<String>>(java.util.List.copyOf(warnings));
        configs.register("civil-service", next -> {
            var problems = new java.util.ArrayList<String>();
            var nextConfig = kr.shkworld.shktown.config.civil.CivilConfig.policeTeleport(next, problems);
            LiveConfigs.rejectNew("경찰 이동 설정", known.get(), problems);
            return LiveConfigs.Change.of(() -> {
                live.set(nextConfig);
                known.set(java.util.List.copyOf(problems));
            });
        });
        var policeService = police;
        civil.clockPlace((player, session) -> {
            var at = player.getLocation();
            return policeService.canClock(session, places.get().atHeadquarters(player.getWorld().getName(), at.getX(), at.getY(),
                    at.getZ()));
        });
        var currency = getConfig().getString("economy.currency", "").trim();
        var fares = economy.policeTeleportFees();
        if (fares == null || currency.isEmpty()) {
            getLogger().warning("경찰 이동: 결제 확인(MeowEco 검증·economy.currency)을 쓸 수 없어 이동을 막습니다.");
            var command = getCommand(kr.shkworld.shktown.command.civil.PoliceTeleportCommand.NAME);
            if (command != null) {
                command.setExecutor((sender, cmd, label, args) -> {
                    messages.send(sender, "police-tp.unavailable");
                    return true;
                });
            }
            return;
        }
        var service = new kr.shkworld.shktown.service.civil.PoliceTeleportService(this, tasks, fares, live::get, places,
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
     * 경찰 장비 구매 (civil-service.yml police.gear, CIVIL-REQ-023). 경찰청에 공금 계정이 없으면(duty 없음) 명령은 안내만 한다.
     * 잘못된 장비 항목은 그 장비만 빼고 경고한다.
     */
    private void enablePoliceGear(org.bukkit.configuration.ConfigurationSection yaml,
                                  kr.shkworld.shktown.core.civil.CivilRules rules,
                                  kr.shkworld.shktown.core.civil.PoliceRules policeRules,
                                  kr.shkworld.shktown.persistence.treasury.TreasuryStorage treasury,
                                  kr.shkworld.shktown.listener.treasury.DeficitAlerts alerts,
                                  kr.shkworld.shktown.task.PlayerTasks tasks) {
        var warnings = new java.util.ArrayList<String>();
        var config = kr.shkworld.shktown.config.civil.CivilConfig.policeGear(yaml, warnings);
        warnings.forEach(warning -> getLogger().warning("경찰 장비 설정: " + warning));
        var fund = rules.agency(policeRules.agency()).flatMap(kr.shkworld.shktown.core.civil.CivilRules.Agency::duty)
                .map(kr.shkworld.shktown.core.civil.CivilRules.Duty::fundAccount).orElse(null);
        if (fund == null) {
            getLogger().warning("경찰 장비: 경찰청(" + policeRules.agency() + ")의 공금 계정(duty.fund)이 없어 구매를 막습니다.");
            var command = getCommand(kr.shkworld.shktown.command.civil.PoliceGearCommand.NAME);
            if (command != null) {
                command.setExecutor((sender, cmd, label, args) -> {
                    messages.send(sender, "police-gear.unavailable");
                    return true;
                });
            }
            return;
        }
        var service = new kr.shkworld.shktown.service.civil.PoliceGearService(this, civil, policeRules.agency(), fund,
                treasury, alerts, tasks, messages, config, gate);
        service.enable();
        new kr.shkworld.shktown.command.civil.PoliceGearCommand(this, service, messages, npcDeals).enable();
        var known = new java.util.concurrent.atomic.AtomicReference<java.util.List<String>>(java.util.List.copyOf(warnings));
        configs.register("civil-service", next -> {
            var problems = new java.util.ArrayList<String>();
            var nextConfig = kr.shkworld.shktown.config.civil.CivilConfig.policeGear(next, problems);
            LiveConfigs.rejectNew("경찰 장비 설정", known.get(), problems);
            return LiveConfigs.Change.of(() -> {
                service.reload(nextConfig);
                known.set(java.util.List.copyOf(problems));
            });
        });
        if (livingJobs != null) {
            var values = new kr.shkworld.shktown.service.civil.PoliceGearPlaceholders(service);
            livingJobs.placeholders(values::placeholder, kr.shkworld.shktown.service.civil.PoliceGearPlaceholders.GEAR_PREFIX,
                    kr.shkworld.shktown.service.civil.PoliceGearPlaceholders.FUND_PREFIX);
        }
        long ready = config.items().values().stream().filter(kr.shkworld.shktown.core.civil.PoliceGear.Item::ready).count();
        getLogger().info("경찰 장비: " + config.items().size() + "종, 지금 살 수 있는 장비 " + ready + "종 (공금 " + fund + ")");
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
            var treatment = treatments;
            var uniform = uniformSpeed;
            configs.register("medical", yaml -> {
                var next = kr.shkworld.shktown.config.medical.MedicalConfig.parse(yaml);
                return LiveConfigs.Change.of(() -> {
                    dispatch.reload(next);
                    treatment.reload(next);
                    uniform.reload(next.uniform());
                });
            });
        } catch (IOException | RuntimeException e) {
            emergency = null;
            treatments = null;
            getLogger().log(Level.SEVERE, "119를 초기화하지 못했습니다 (medical.yml 확인).", e);
        }
    }

    /** 켤 때 읽는 국고 비율. 잘못된 값이면 귀속 없음(0%)으로 시작하고 알린다 (거래 자체는 막지 않는다). */
    private kr.shkworld.shktown.core.treasury.RevenueShare treasuryShare(
            java.util.function.Function<ConfigurationSection, kr.shkworld.shktown.core.treasury.RevenueShare> read) {
        try {
            var share = read.apply(getConfig());
            share.percents().forEach((source, percent) -> {
                if (percent.signum() > 0) {
                    getLogger().info("국고 귀속 활성: " + source + " " + percent + "%");
                }
            });
            return share;
        } catch (IllegalArgumentException | ArithmeticException e) {
            getLogger().severe("국고 귀속 없이 시작합니다: " + e.getMessage());
            return kr.shkworld.shktown.core.treasury.RevenueShare.none();
        }
    }

    private static long alertThreshold(ConfigurationSection config) {
        return config.getLong("treasury.alert-threshold", -10_000_000);
    }

    /** 꺼져 있으면 비어 있다. */
    private static java.util.Set<String> protectedWorlds(ConfigurationSection config) {
        return config.getBoolean("world-protection.enabled", true)
                ? java.util.Set.copyOf(config.getStringList("world-protection.worlds")) : java.util.Set.of();
    }

    private void logProtectedWorlds(java.util.Set<String> worlds) {
        getLogger().info("월드 보호: " + (worlds.isEmpty() ? "꺼짐"
                : worlds.stream().map(name -> name + "=" + locations.registry().realWorld(name)).toList()
                + " (우회 권한 " + kr.shkworld.shktown.listener.world.WorldBuildGuard.BYPASS + ")"));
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
        adminAudit.connect(licenseDatabase);
        retireGathering();
        EconomySchema.initialize(licenseDatabase);
        var treasuryStorage = new kr.shkworld.shktown.persistence.treasury.TreasuryStorage();
        treasuryStorage.initialize(licenseDatabase);
        // 알파 플레이 데이터 수집 (alpha-data.md). 실패해도 다른 기능은 그대로 시작한다.
        alphaData = kr.shkworld.shktown.bootstrap.AlphaDataBootstrap.start(this, licenseDatabase);
        // 설정 버전: 기동 때 한 번 남기고, /shktime reload마다 다시 남긴다 (이벤트를 그 시점의 배율로 해석하는 근거)
        timeCommands.snapshots(alphaData.snapshots());
        if (timeVersion.current() != null) {
            alphaData.snapshots().record("boot", timeVersion.current());
        }
        new kr.shkworld.shktown.command.admin.MapSetupCommands(this, locations, adminAudit,
                () -> livingJobs == null ? null : livingJobs.nodePlacement(),
                () -> livingJobs == null ? null : livingJobs.farmingRules(),
                () -> livingJobs == null ? java.util.concurrent.CompletableFuture.failedFuture(
                        new IllegalStateException("농지 주인을 확인하지 못했습니다")) : livingJobs.farmOwners()).enable();
        // 설정 메뉴·글꼴·환영 화면·개인 설정. 글꼴·개인 설정은 실패해도 다른 기능은 그대로 시작한다.
        var playerSettings = kr.shkworld.shktown.bootstrap.PlayerSettingsBootstrap.start(this, licenseDatabase, messages,
                alphaData.events(), configs);
        var settingsMenu = playerSettings.menu();
        var playerFont = playerSettings.font();
        if (playerFont != null) {
            // 설정의 Glyphwork 메뉴 이름이 실제 메뉴 파일을 가리키는지 기동 때 확인한다 (L4 D1: 없는 메뉴라 /라이센스가 안 열렸다)
            kr.shkworld.shktown.service.settings.PlayerFont.Rules.read(getConfig().getConfigurationSection("ui"))
                    .menuProblems(this, getConfig()).forEach(getLogger()::warning);
        }
        var playerPreferences = playerSettings.preferences();
        var shopPurchases = new kr.shkworld.shktown.persistence.treasury.ShopPurchaseStorage();
        shopPurchases.initialize(licenseDatabase);
        var treasuryConfig = getConfig().getConfigurationSection("treasury");
        // 비율이 0이면 받지 않는다. 다시 읽기로 켤 수 있게 항상 연결해 둔다.
        var shopRecorder = new kr.shkworld.shktown.service.treasury.ShopPurchaseRecorder(this, licenseDatabase,
                shopPurchases, treasuryStorage,
                treasuryShare(kr.shkworld.shktown.service.treasury.TreasuryRates::shopPurchases),
                kr.shkworld.shktown.config.ConfigInts.within(treasuryConfig, "shop-settle-delay-seconds",
                        kr.shkworld.shktown.service.treasury.ShopPurchaseRecorder.DEFAULT_DELAY_SECONDS, 1, 3600,
                        getLogger()::warning),
                kr.shkworld.shktown.config.ConfigInts.within(treasuryConfig, "shop-settle-period-minutes",
                        kr.shkworld.shktown.service.treasury.ShopPurchaseRecorder.DEFAULT_PERIOD_MINUTES, 1, 1440,
                        getLogger()::warning));
        market.onStockPurchase(shopRecorder);
        shopRecorder.scheduleSettlement();
        var deficitAlerts = new kr.shkworld.shktown.listener.treasury.DeficitAlerts(this, treasuryStorage,
                new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), messages,
                alertThreshold(getConfig()));
        getServer().getPluginManager().registerEvents(deficitAlerts, this);
        new kr.shkworld.shktown.command.admin.TreasuryCommands(this, licenseDatabase, treasuryStorage, shopPurchases,
                deficitAlerts, adminAudit).enable();
        var revenue = new kr.shkworld.shktown.service.treasury.TreasuryRevenueSink(treasuryStorage,
                treasuryShare(kr.shkworld.shktown.service.treasury.TreasuryRates::revenue));
        economy.useRevenue(revenue);
        configs.registerKeys(yaml -> {
            var shop = kr.shkworld.shktown.service.treasury.TreasuryRates.shopPurchases(yaml);
            var share = kr.shkworld.shktown.service.treasury.TreasuryRates.revenue(yaml);
            return kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(() -> {
                shopRecorder.reload(shop);
                revenue.reload(share);
                deficitAlerts.reload(alertThreshold(yaml));
            });
        }, "treasury.shop-purchase-percent", "treasury.revenue-percent", "treasury.alert-threshold");
        var licenses = new LifeLicenseRepository();
        tutorialGrants = new TutorialLicenseGrantService(licenseDatabase, licenses, settings);
        tutorialGrantSettings = settings;
        var grants = tutorialGrants;
        var tutorialProgress = new kr.shkworld.shktown.service.license.TutorialProgress(
                new kr.shkworld.shktown.persistence.license.PlayerLicenseRepository(), settings);
        configs.registerKeys(yaml -> {
            var next = tutorialGrantSettings(yaml);
            return kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(() -> {
                grants.reload(next);
                tutorialProgress.reload(next);
                tutorialGrantSettings = next;
            });
        }, TUTORIAL_GRANT_PATH);
        // 농사·도축처럼 튜토리얼로 주지 않는 생활 라이센스의 운영진 테스트 지급 (POLICIES-POL-022, farming.md DEC-008).
        new LicenseCommands(this, licenseDatabase, new LifeLicenseGrant(licenses), licenses, adminAudit).enable();
        // 초과 경험치 보정 (개발자 확정 2026-12-16). 상한은 아래 직업 초기화에서 등록되므로 실행 시점에 저장소를 읽는다.
        new kr.shkworld.shktown.command.admin.ExperienceCorrectionCommands(this, licenseDatabase, licenses,
                () -> professions == null ? null : professions.progress(), adminAudit).enable();
        var plugins = getServer().getPluginManager();
        var currency = getConfig().getString("economy.currency", "").trim();
        economy.connect(licenseDatabase, licenses, currency, adminAudit);
        // 은행을 먼저 연다: 정착 지원금·물건 구매·승급 서비스가 만들어질 때 장부 훅을 받는다.
        try {
            bank = kr.shkworld.shktown.bootstrap.BankBootstrap.start(this, licenseDatabase, economy, messages, currency,
                    adminAudit, configs, openScreen);
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "은행(장부·송금)을 초기화하지 못했습니다. 송금과 거래 내역을 막습니다.", e);
        }
        settlement = kr.shkworld.shktown.bootstrap.SettlementPayout.connect(this, messages, economy, licenseDatabase, currency,
                configs);
        try {
            premium = kr.shkworld.shktown.bootstrap.PremiumBootstrap.start(this, licenseDatabase, messages, gate, adminAudit,
                    configs);
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "프리미엄을 초기화하지 못했습니다. 프리미엄 엔더창고를 막습니다.", e);
        }
        try {
            creditShop = kr.shkworld.shktown.command.credit.CreditShopCommands.start(this, licenseDatabase, messages);
            configs.registerKeys(creditShop::prepareReload, "credit-shop.products");
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "크레딧 상점을 초기화하지 못했습니다. /크레딧상점을 막습니다.", e);
        }
        try {
            extraInventory = kr.shkworld.shktown.bootstrap.ExtraInventoryBootstrap.start(this, licenseDatabase, messages, gate,
                    configs);
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "추가 인벤토리를 초기화하지 못했습니다. /가방과 확장권 사용을 막습니다.", e);
        }
        try {
            gm = kr.shkworld.shktown.bootstrap.GmBootstrap.start(this, licenseDatabase, messages, professionalSlots,
                    () -> civil == null ? null : civil.rules(), adminAudit, configs);
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, "GM 조회 화면을 초기화하지 못했습니다. /shkgm을 막습니다.", e);
        }
        try {
            notices = new kr.shkworld.shktown.service.notice.Notices(this, licenseDatabase,
                    new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), messages, adminAudit);
            notices.enable();
        } catch (IOException | SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "공지를 초기화하지 못했습니다.", e);
            notices = null;
        }
        try {
            navigation = new kr.shkworld.shktown.service.navigation.Navigation(this, messages, locations, adminAudit);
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
        if (smartphone != null) {
            try {
                var recentStorage = new kr.shkworld.shktown.persistence.PlayerSettingsStorage();
                recentStorage.initialize(licenseDatabase);
                recentApps = new kr.shkworld.shktown.service.phone.RecentApps(this,
                        new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), recentStorage, java.time.Clock.systemUTC(),
                        (id, app) -> !app.equals("공무직") || civil != null && civil.session(id).isPresent());
                recentApps.enable();
                smartphone.recentApps(recentApps::record);
                smartphone.clearNotice(phoneToast::clicked);
            } catch (IOException | SQLException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "폰 최근 앱을 초기화하지 못했습니다.", e);
            }
        }
        facilities = new kr.shkworld.shktown.bootstrap.FacilityBootstrap(this, licenseDatabase, messages,
                economy.itemPurchases(), currency, gate, treasuryStorage, deficitAlerts, locations, adminAudit, configs);
        // 알바 현황 (프리미엄 앱): 시설(알바 자리)이 만들어진 뒤에 연결한다.
        if (facilities.partTime() != null) {
            facilities.partTime().playEvents(alphaData.events());
            if (navigation != null) {
                navigation.extra(facilities.partTime()::navEntries); // 근무 장소를 내비 목적지로 (T-CORE-045)
                facilities.partTime().onSeatsChanged(navigation::refresh);
            }
        }
        if (premium != null && facilities.partTime() != null) {
            // 프리미엄 1회 최대 6시간 (PREMIUM-REQ-009)
            facilities.partTime().premium(premium.status()::isPremium);
            partTimeBoard = new kr.shkworld.shktown.service.parttime.PartTimeBoard(this, facilities.partTime(),
                    premium.status()::isPremium, messages);
            partTimeBoard.enable();
        }
        if (plugins.isPluginEnabled("CraftEngine")) {
            enableEquipment();
            enableProfile();
            enableLootBoxes(licenses);
            try {
                var gifts = new kr.shkworld.shktown.persistence.gift.GiftStorage();
                gifts.initialize(licenseDatabase);
                var giftTasks = new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase);
                giftBadge = new kr.shkworld.shktown.service.gift.GiftBadge(this, gifts, equipment,
                        new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), // 배지를 읽는 동안에도 /선물함이 열리게 따로 둔다
                        openScreen::redraw);
                giftBadge.enable();
                new kr.shkworld.shktown.command.gift.GiftCommands(this, gifts, giftTasks, messages, adminAudit, equipment, giftBadge,
                        player -> openScreen.showing(player, kr.shkworld.shktown.listener.phone.Smartphone.menu(getConfig())))
                        .source(licenseDatabase).enable();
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
                        locations, adminAudit, alphaData.events(),
                        tutorialProgress, configs, npcDeals);
                connectDeathPenalty(currency);
                if (equipment != null) {
                    livingJobs.buffs().add(equipment);
                    if (livingJobs.health() != null) {
                        livingJobs.health().onDeath(equipment::died);
                    } else {
                        getLogger().severe("[장비] 체력 규칙이 꺼져 있어 사망해도 장비 내구도가 줄지 않습니다.");
                    }
                }
                if (livingJobs.health() != null) {
                    livingJobs.health().playEvents(alphaData.events());
                    livingJobs.health().screens(openScreen);
                }
                if (navigation != null && livingJobs.health() != null) {
                    var health = livingJobs.health();
                    navigation.extra(() -> health.config().navEntries());
                    livingJobs.onHealthReloaded(navigation::refresh);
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
                    livingJobs.placeholders(creditShop::placeholder, "creditshop_", "credit_");
                }
                livingJobs.onStatusChange(openScreen::redraw);
                livingJobs.placeholders(phoneToast::placeholder, kr.shkworld.shktown.service.phone.PhoneToast.PREFIX);
                if (phoneContacts != null || recentApps != null) {
                    // phone_recent_은 최근 앱, 나머지 phone_·badge_sms는 연락처·문자 (접두어 하나로 둘을 나눈다)
                    var contacts = phoneContacts;
                    var recent = recentApps;
                    livingJobs.placeholders((player, params) -> params.startsWith(
                            kr.shkworld.shktown.service.phone.RecentApps.PREFIX)
                            ? (recent == null ? "" : recent.placeholder(player, params))
                            : (contacts == null ? "" : contacts.placeholder(player, params)), "phone_", "sms_", "badge_sms");
                }
                if (navigation != null) {
                    livingJobs.placeholders(navigation::placeholder, "nav_");
                }
                if (transitUse != null) {
                    livingJobs.placeholders(new kr.shkworld.shktown.service.transit.TransitPlaceholders(transitUse, taxiDesk)::placeholder,
                            kr.shkworld.shktown.service.transit.TransitPlaceholders.PREFIX);
                    if (livingJobs.health() != null) {
                        livingJobs.health().movable(transitReturns::returning);
                    }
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
                if (gm != null) {
                    livingJobs.placeholders(gm.placeholders()::placeholder,
                            kr.shkworld.shktown.service.gm.GmPlaceholders.PREFIX);
                }
            } catch (IOException | SQLException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "생활 직업을 초기화하지 못했습니다.", e);
            }
            // 전문 직업(목공·제련)과 공통 작업대 (S16). 생활 직업과 따로 초기화한다.
            try {
                professions = new kr.shkworld.shktown.bootstrap.ProfessionBootstrap(this, licenseDatabase,
                        economy.promotions(licenses), currency, gate, messages, treasuryStorage, professionalSlots,
                        adminAudit, locations::refs, configs, npcDeals, player -> profileClick.test(player));
                professions.buffs(livingJobs == null ? null : livingJobs.buffs());
                professions.playEvents(alphaData.events());
                if (livingJobs != null) {
                    professions.registerStatus(livingJobs.status());
                    professions.enableEating(livingJobs.vitals(), messages, configs);
                    professions.dex(livingJobs.dex());
                    livingJobs.placeholders(professions.slotsFeed()::value, "pro_slots_");
                }
            } catch (IOException | SQLException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "전문 직업·작업대를 초기화하지 못했습니다.", e);
            }
            // 라이센스 수첩 바로가기 (POL-093 ②). 승급은 켜진 직업 명령으로 넘긴다.
            try {
                var notebook = new kr.shkworld.shktown.command.license.LicenseNotebookCommand(this, messages,
                        getConfig().getString("ui.license-menu", ""));
                notebook.enable();
                configs.registerKeys(yaml -> kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(
                        () -> notebook.menu(yaml.getString("ui.license-menu", ""))), "ui.license-menu");
            } catch (RuntimeException e) {
                getLogger().log(Level.SEVERE, "라이센스 수첩 명령을 켜지 못했습니다.", e);
            }
            // 공무직은 아래에서 켜지므로 판정할 때마다 본다.
            var cityHallStaff = kr.shkworld.shktown.listener.cityhall.CityHallHelp.staffOnDuty(this, id -> civil != null
                    && civil.session(id).filter(session -> session.working() && session.agency().id().equals("cityhall")).isPresent());
            // 시청 도움 요청·이동권 (POL-053). 근무 판정은 권한 노드(기본: 공무직 시청 근무 shktown.civil.cityhall.duty), 기본 꺼짐.
            try {
                var cityHall = new kr.shkworld.shktown.listener.cityhall.CityHallHelp(this, messages,
                        kr.shkworld.shktown.listener.cityhall.CityHallHelp.Settings.parse(getConfig()),
                        cityHallStaff);
                cityHall.enable();
                configs.registerKeys(yaml -> {
                    var next = kr.shkworld.shktown.listener.cityhall.CityHallHelp.Settings.parse(yaml);
                    return LiveConfigs.Change.of(() -> cityHall.reload(next));
                }, "cityhall.enabled", "cityhall.ticket-item", "cityhall.staff-permission", "cityhall.remove-on-visit",
                        "cityhall.max-requests");
                if (livingJobs != null) {
                    livingJobs.placeholders(cityHall::placeholder, "cityhall_");
                }
            } catch (RuntimeException e) {
                getLogger().log(Level.SEVERE, "시청 도움 요청을 초기화하지 못했습니다.", e);
            }
            var civilExtensions = new java.util.HashMap<String, kr.shkworld.shktown.command.civil.CivilCommands.Extension>();
            var cityHallFeatures = new kr.shkworld.shktown.bootstrap.CityHallBootstrap(this, licenseDatabase, messages,
                    locations, alphaData.events(), configs, npcDeals, cityHallStaff);
            cityHallFeatures.arrivals(civilExtensions);
            cityHallFeatures.taxi();
            enableCivilService(treasuryStorage, deficitAlerts, civilExtensions);
            cityHallFeatures.weekly(civil);
            cityHallFeatures.shop(treasuryStorage, deficitAlerts, civil, gate);
            cityHallFeatures.medicalStore(treasuryStorage, deficitAlerts, civil, gate);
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
                        getConfig().getBoolean("theft.enabled", false), adminAudit, locations.refs());
                vendingTheft.personFirst(player -> profileClick.test(player));
                vendingTheft.buffs(livingJobs == null ? null : livingJobs.buffs());
                vendingTheft.playEvents(alphaData.events());
                vendingTheft.police(police);
                vendingTheft.policeOnDuty(police == null ? null : police::onDutyIds);
                vendingTheft.enable();
                var theft = vendingTheft;
                configs.registerLocated("theft", yaml -> LiveConfigs.Change.of(theft.prepareReload(
                        kr.shkworld.shktown.config.theft.TheftSettings.load(yaml), locations.refs())));
                if (civil != null) {
                    // 흉조 중 공무직 근무 시간 정지 (POL-108)
                    civil.omen(vendingTheft::omened);
                }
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
                pawnshop.playEvents(alphaData.events());
                pawnshop.buffs(livingJobs == null ? null : livingJobs.buffs());
                pawnshop.helpless(player -> fainted(player.getUniqueId()) || restraints.state(player.getUniqueId(),
                        System.currentTimeMillis()) != kr.shkworld.shktown.core.civil.Restraints.State.FREE);
                pawnshop.screen(pawnScreen(getConfig(), getLogger()::warning));
                pawnshop.enable();
                var pawn = pawnshop;
                configs.register("pawnshop", yaml -> {
                    var rules = kr.shkworld.shktown.config.pawn.PawnRulesLoader.load(yaml);
                    var appraisal = kr.shkworld.shktown.config.pawn.PawnRulesLoader.loadAppraisal(yaml, rules);
                    return LiveConfigs.Change.of(() -> pawn.reload(rules, appraisal));
                });
                configs.registerKeys(yaml -> {
                    var screen = pawnScreen(yaml, warning -> {
                        throw new IllegalArgumentException(warning);
                    });
                    boolean enabled = yaml.getBoolean("pawnshop.enabled", false);
                    return LiveConfigs.Change.of(() -> pawn.reload(enabled, screen));
                }, "pawnshop");
                if (livingJobs != null) {
                    livingJobs.placeholders(pawnshop::placeholder, kr.shkworld.shktown.core.pawn.PawnBoard.PREFIX);
                }
            } catch (java.io.IOException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "전당포를 초기화하지 못했습니다(pawnshop.yml 확인).", e);
            }
            // 수리 · 수리 스테이션 (수리 기획서). 시설 요금은 repair.yml, 기관 NPC 값은 [임시]. BrokenTools는 CustomItems(CraftEngine)를 호출하므로 CraftEngine이 있을 때만 켠다.
            if (plugins.isPluginEnabled("CraftEngine")) {
                // 부활권·마법부여·개조는 repair.yml이 잘못되어 수리 스테이션이 꺼져도 쓸 수 있다
                kr.shkworld.shktown.listener.equipment.EquipmentDesk desk = null;
                if (equipment != null) {
                    var gearPayments = new kr.shkworld.shktown.listener.equipment.GearPayments(this, economy.repairPayments(),
                            new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), currency);
                    enableEnchantBenches(gearPayments);
                    desk = new kr.shkworld.shktown.listener.equipment.EquipmentDesk(this, messages, equipment, gate, gearPayments,
                            id -> premium != null && premium.status().isPremium(id),
                            livingJobs == null ? kr.shkworld.shktown.core.vitals.BuffLookup.NONE : livingJobs.buffs());
                    desk.enable();
                }
                try {
                    var repairSettings = kr.shkworld.shktown.config.repair.RepairSettingsLoader.load(
                            kr.shkworld.shktown.config.ServerYaml.load(this, "repair.yml"));
                    var repair = new kr.shkworld.shktown.listener.repair.RepairStation(this, messages, gate, repairSettings,
                            economy.repairPayments(), new kr.shkworld.shktown.service.repair.RepairBudget(treasuryStorage),
                            deficitAlerts, new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), locations.refs(),
                            currency);
                    repair.enable();
                    if (desk != null) {
                        repair.wearables(desk::openRepair);
                    }
                    var brokenTools = new kr.shkworld.shktown.listener.repair.BrokenTools(this, messages);
                    var toolWear = new kr.shkworld.shktown.listener.repair.ToolWear(this, brokenTools, repairSettings.workWear());
                    toolWear.enable();
                    configs.registerLocated("repair", yaml -> {
                        var next = kr.shkworld.shktown.config.repair.RepairSettingsLoader.load(yaml);
                        var refs = locations.refs();
                        return LiveConfigs.Change.of(() -> {
                            repair.reload(next, refs);
                            toolWear.reload(next.workWear());
                        });
                    });
                    if (equipment != null) {
                        brokenTools.keepDurability(equipment::keepDurability);
                    }
                    brokenTools.enable();
                } catch (java.io.IOException | RuntimeException e) {
                    getLogger().log(Level.SEVERE, "수리를 초기화하지 못했습니다(repair.yml 확인).", e);
                }
            }
        } else {
            getLogger().info("CraftEngine, Vault가 모두 있어야 생활 직업을 시작합니다.");
        }
    }

    private static kr.shkworld.shktown.core.pawn.PawnScreenSettings pawnScreen(
            org.bukkit.configuration.ConfigurationSection config, java.util.function.Consumer<String> warning) {
        return kr.shkworld.shktown.core.pawn.PawnScreenSettings.parse(
                config.getString("pawnshop.screen", "chest"),
                config.getString("pawnshop.glyphwork-menu", "shk-pawnshop"),
                config.getLong("pawnshop.command-session-seconds", 600),
                config.getDouble("pawnshop.command-radius", 8), warning);
    }

    /** 경찰 조회 (시스템 범죄 인원 조건 등). 공무직이 꺼져 있으면 null. */
    public kr.shkworld.shktown.service.civil.PoliceService police() {
        return police;
    }

    @Override
    public void onDisable() {
        if (itemSafety != null) {
            try {
                getServer().getOnlinePlayers().forEach(itemSafety::putAway); // 꺼진 뒤에는 나가는 사람의 이벤트를 받지 못한다
            } catch (RuntimeException e) {
                getLogger().log(Level.SEVERE, "접속자의 작업 칸 물건을 가방으로 옮기지 못했습니다.", e);
            }
        }
        if (gm != null) {
            gm.close();
            gm = null;
        }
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
        settlement = null;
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
        if (transitDisplays != null) {
            transitDisplays.shutdown();
            transitDisplays = null;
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

        // UUID 또는 접속 중인 플레이어의 정확한 이름. Glyphwork 콘솔 액션은 %player%만 치환이 확인돼 이름도 받는다.
        UUID parsed;
        try {
            parsed = UUID.fromString(args[0]);
            if (!parsed.toString().equalsIgnoreCase(args[0])) {
                return false;
            }
        } catch (IllegalArgumentException e) {
            var online = getServer().getPlayerExact(args[0]);
            if (online == null) {
                sender.sendMessage("UUID가 아니고 접속 중인 플레이어 이름도 아닙니다: " + args[0]);
                return true;
            }
            parsed = online.getUniqueId();
        }
        final UUID playerId = parsed;

        var grants = tutorialGrants;
        if (grants == null) {
            sender.sendMessage("생활 라이센스 DB가 연결되어 있지 않습니다.");
            return true;
        }

        var logger = getLogger();
        var settlement = this.settlement;
        kr.shkworld.shktown.task.PlayerTasks.background(this, () -> {
            try {
                var granted = grants.grantInitialLicense(playerId);
                logger.info("튜토리얼 생활 라이센스 지급 확인: " + playerId + " 새로 지급 " + granted);
                var settlementGrant = settlement == null
                        ? java.util.Optional.<kr.shkworld.shktown.service.economy.SettlementGrants.Grant>empty()
                        : settlement.begin(playerId);
                getServer().getScheduler().runTask(this, () -> {
                    getServer().getPluginManager().callEvent(new kr.shkworld.shktown.event.TutorialCompletedEvent(playerId));
                    // 지급된 생활 라이센스를 등급 캐시에 바로 반영한다 (CORE-08: 첫 조작에서 "확인 중" 재시도 방지).
                    for (var type : tutorialGrantTypes()) {
                        getServer().getPluginManager().callEvent(
                                new kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent(playerId, type, false,
                                        granted.contains(type)));
                    }
                    var online = getServer().getPlayer(playerId);
                    if (online != null) {
                        // 실제로 새로 지급한 자격만 안내한다. 다시 완료해 새 지급이 없으면 따로 알린다.
                        online.sendMessage(granted.isEmpty()
                                ? messages.get("tutorial.completed-none")
                                : messages.get("tutorial.completed", "licenses", licenseNames(granted)));
                    }
                    // 정착 지원금은 완료 안내 뒤에 알린다 (처음 마칠 때 한 번)
                    settlementGrant.ifPresent(grant -> settlement.pay(playerId, grant));
                });
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.SEVERE, "튜토리얼 생활 라이센스 지급 실패: " + playerId, e);
            }
        });
        return true;
    }

    /** 꾸밈 없는 글자로 바꾼 문구. */
    private String plain(String key, Object... values) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(messages.get(key, values));
    }

    /**
     * 교통 (transit.md): 설정·정류장 읽기, 결제와 이동, 버스 승객, 정류장의 버스와 택시 승차장, 이용 명령과 화면 값.
     * 결제 확인(MeowEco 검증)을 쓸 수 없으면 서비스만 만들지 않고 설정·목록 명령은 열어 둔다.
     */
    private void enableTransit(String currency) {
        var settings = new kr.shkworld.shktown.config.transit.TransitSettings(this, locations);
        settings.reload();
        var fares = economy.transitFares();
        var mover = new kr.shkworld.shktown.service.transit.SafeTeleportMover(this);
        kr.shkworld.shktown.service.transit.TripService trips = null;
        if (fares == null || currency.isEmpty()) {
            getLogger().warning("교통: 결제 확인(MeowEco 검증·economy.currency)을 쓸 수 없어 이용을 막습니다. 설정·목록만 가능합니다.");
        } else {
            trips = new kr.shkworld.shktown.service.transit.TripService(this,
                    new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), fares, settings::get,
                    this::transitBlockedStates, mover, currency);
        }
        if (navigation != null) {
            // 정류장·역·승강장은 따로 적지 않아도 내비 목적지가 된다 (TRANSIT-REQ-055)
            navigation.extra(() -> kr.shkworld.shktown.core.transit.NavStations.entries(settings.get(),
                    new kr.shkworld.shktown.core.transit.NavStations.Names(
                            number -> plain("navigation.group-bus-route", "number", number),
                            plain("navigation.group-bus"), plain("navigation.group-taxi"))));
            settings.onReload(navigation::refresh);
            // 다른 섬 목적지는 지금 섬에서 섬 간 이동이 되는 가장 가까운 승강장(기차·택시)까지 안내한다 (POL-102, POL-104). 교통 설정을 다시 읽어도 따라간다.
            navigation.stations(location -> {
                var world = location.getWorld();
                if (world == null) {
                    return java.util.Optional.empty();
                }
                return kr.shkworld.shktown.core.transit.TransitOptions
                        .nearestOnIsland(settings.get(), navigation.islands(), world.getName(), location.getX(), location.getY(),
                                location.getZ())
                        .map(here -> new kr.shkworld.shktown.core.navigation.NavGuide.Waypoint(here.station().name(),
                                here.station().x(), here.station().y(), here.station().z()));
            });
        }
        // 플레이어 이용 흐름 (/교통, 우클릭, 이용 메뉴 값). 결제 확인을 쓸 수 없으면 이용만 막고 목록·값은 보여 준다.
        combat = new kr.shkworld.shktown.listener.combat.CombatTracker(() -> settings.get().combatSeconds());
        getServer().getPluginManager().registerEvents(combat, this);
        var payments = transitPayments(currency);
        var returns = new kr.shkworld.shktown.service.transit.TransitReturns(this, messages, settings::get, mover);
        returns.enable();
        transitReturns = returns;
        var buses = new kr.shkworld.shktown.service.transit.BusRides(this, messages, settings::get, this::transitBlockedStates,
                payments, mover, returns, alphaData.events(),
                player -> premium != null && premium.status().isPremium(player.getUniqueId()));
        getServer().getPluginManager().registerEvents(buses, this);
        var boarding = payments == null ? null : new kr.shkworld.shktown.service.transit.BusBoarding(this, messages, settings::get,
                this::transitBlockedStates, payments, mover, returns, buses, alphaData.events(),
                getServer().getPluginManager().isPluginEnabled("Glyphwork")
                        ? kr.shkworld.shktown.service.transit.StopScreen.glyphwork(() -> settings.get().menus().busStop())
                        : kr.shkworld.shktown.service.transit.StopScreen.NONE);
        if (boarding != null) {
            getServer().getPluginManager().registerEvents(boarding, this);
        }
        kr.shkworld.shktown.service.transit.TrainRides trains = null;
        kr.shkworld.shktown.service.transit.TrainTickets tickets = null;
        kr.shkworld.shktown.service.transit.TaxiRides taxis = null;
        kr.shkworld.shktown.service.transit.TaxiPreview preview = null;
        if (payments != null) {
            trains = new kr.shkworld.shktown.service.transit.TrainRides(this, messages, settings::get, this::transitBlockedStates,
                    payments, mover, returns, alphaData.events());
            trains.enable();
            tickets = new kr.shkworld.shktown.service.transit.TrainTickets(this, messages, settings::get, payments,
                    new kr.shkworld.shktown.service.economy.ItemPurchases(this,
                            new kr.shkworld.shktown.task.PlayerTasks(this, licenseDatabase), economy.ticketPurchases()),
                    fares, currency, alphaData.events());
            getServer().getPluginManager().registerEvents(tickets, this);
            java.util.Objects.requireNonNull(getCommand(kr.shkworld.shktown.service.transit.TrainTickets.QUANTITY_COMMAND))
                    .setExecutor(tickets);
            var scenes = new kr.shkworld.shktown.service.transit.TaxiScenes(this);
            getServer().getPluginManager().registerEvents(scenes, this);
            taxis = new kr.shkworld.shktown.service.transit.TaxiRides(this, messages, settings::get, this::transitBlockedStates,
                    payments, mover, returns, scenes, alphaData.events());
            preview = new kr.shkworld.shktown.service.transit.TaxiPreview(this, messages, settings::get, scenes, returns);
            getServer().getPluginManager().registerEvents(preview, this);
            getServer().getPluginManager().registerEvents(taxis, this);
            new kr.shkworld.shktown.service.transit.ReadyNotices(this, java.util.List.of(trains.readyNotice(),
                    taxis.readyNotice(kr.shkworld.shktown.core.transit.TaxiKind.NORMAL),
                    taxis.readyNotice(kr.shkworld.shktown.core.transit.TaxiKind.VIP))).enable();
        }
        transitUse = new kr.shkworld.shktown.service.transit.TransitUse(this, messages, settings::get,
                this::transitBlockedStates, trips, buses, payments, boarding, trains, tickets,
                taxis, fares, currency, alphaData.events());
        getServer().getPluginManager().registerEvents(transitUse, this);
        new kr.shkworld.shktown.command.admin.TransitCommands(this, settings, trips, payments, taxis, preview,
                transitUse::using, messages, adminAudit).enable();
        getServer().getPluginManager().registerEvents(new kr.shkworld.shktown.service.transit.TransitRules(this, messages,
                transitUse::aboard, item -> livingJobs != null && livingJobs.healing() != null && livingJobs.healing().heals(item),
                (player, block) -> kr.shkworld.shktown.service.transit.TransitClicks.fixture(transitUse, player, block),
                () -> locations.registry().zones()), this);
        if (smartphone != null) {
            smartphone.aboard(transitUse::aboard);
            smartphone.fixture((player, block) -> kr.shkworld.shktown.service.transit.TransitClicks.fixture(transitUse, player, block));
        }
        taxiDesk = new kr.shkworld.shktown.service.transit.TaxiDesk(this, messages, transitUse, taxis, this::transitBlockedStates,
                player -> premium != null && premium.status().isPremium(player.getUniqueId()), fares, currency, alphaData.events());
        getServer().getPluginManager().registerEvents(taxiDesk, this);
        // Glyphwork가 없으면 그 API를 쓰는 클래스를 읽지 않는다. 약도 대신 목록 화면이 열린다.
        java.util.function.Predicate<org.bukkit.entity.Player> taxiMap = getServer().getPluginManager().isPluginEnabled("Glyphwork")
                ? new kr.shkworld.shktown.service.transit.TaxiMapScreen(this, transitUse, taxiDesk, messages)::open : player -> false;
        var screens = new kr.shkworld.shktown.service.transit.TransitScreens(this, transitUse, taxiDesk, messages, taxiMap);
        transitDisplays = new kr.shkworld.shktown.service.transit.TransitDisplays(this, messages, settings::get, buses);
        settings.onReload(transitDisplays::reload);
        transitDisplays.reload();
        getServer().getPluginManager().registerEvents(
                new kr.shkworld.shktown.service.transit.TransitClicks(transitUse, screens, transitDisplays,
                        player -> smartphone != null && smartphone.openHeld(player)), this);
        new kr.shkworld.shktown.command.TransitCommand(this, transitUse, taxiDesk, screens, messages).enable();
    }

    /** 교통 요금의 확보·정산·환불. 영수증 결제, 은행 장부, 이용 기록 테이블 중 하나라도 없으면 null이고 그 수단을 막는다. */
    private kr.shkworld.shktown.service.transit.TripPayments transitPayments(String currency) {
        var records = new kr.shkworld.shktown.persistence.transit.TripRecords();
        var escrow = bank == null || currency.isEmpty() ? null : economy.transitEscrow(records, bank.ledger(), currency);
        if (escrow == null) {
            getLogger().warning("교통: 검증된 MeowEco 영수증 결제·은행 장부가 없어 순환 버스와 기차, 택시를 탈 수 없습니다.");
            return null;
        }
        try {
            records.initialize(licenseDatabase);
        } catch (java.io.IOException | java.sql.SQLException e) {
            getLogger().log(java.util.logging.Level.SEVERE, "교통: 이용 기록 테이블을 준비하지 못해 순환 버스와 기차, 택시를 탈 수 없습니다.", e);
            return null;
        }
        var payments = new kr.shkworld.shktown.service.transit.TripPayments(this, licenseDatabase, escrow, records, bank.ledger(),
                gate, messages);
        payments.recover(java.time.Instant.now());
        return payments;
    }

    /** 이용할 수 없는 상태 (TRANSIT-REQ-006 임시 목록의 현재 값). 체력·도축 기능이 꺼져 있으면 해당 상태는 없다. */
    private java.util.Set<kr.shkworld.shktown.core.transit.BlockedState> transitBlockedStates(org.bukkit.entity.Player player) {
        var states = java.util.EnumSet.noneOf(kr.shkworld.shktown.core.transit.BlockedState.class);
        if (combat != null && combat.fighting(player)) {
            states.add(kr.shkworld.shktown.core.transit.BlockedState.COMBAT);
        }
        if (restraints.state(player.getUniqueId(), System.currentTimeMillis()) != kr.shkworld.shktown.core.civil.Restraints.State.FREE) {
            states.add(kr.shkworld.shktown.core.transit.BlockedState.RESTRAINED);
        }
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

    private static TutorialLicenseGrantSettings tutorialGrantSettings(ConfigurationSection config) {
        var section = config.getConfigurationSection(TUTORIAL_GRANT_PATH);
        if (section == null) {
            throw new IllegalArgumentException(TUTORIAL_GRANT_PATH + " 섹션이 필요합니다.");
        }
        return TutorialLicenseGrantSettings.from(section.getValues(false));
    }
}
