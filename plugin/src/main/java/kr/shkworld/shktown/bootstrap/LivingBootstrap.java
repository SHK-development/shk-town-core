package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.living.LivingJobCommands;
import kr.shkworld.shktown.command.npc.NpcDeals;
import kr.shkworld.shktown.config.living.FarmingRulesLoader;
import kr.shkworld.shktown.config.living.FishingRulesLoader;
import kr.shkworld.shktown.config.living.LivingJobOffers;
import kr.shkworld.shktown.config.living.ResourceNodeRulesLoader;
import kr.shkworld.shktown.config.living.SlaughterRulesLoader;
import kr.shkworld.shktown.config.reload.LiveConfigs;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules;
import kr.shkworld.shktown.listener.living.SlaughterListener;
import kr.shkworld.shktown.persistence.living.SlaughterStorage;
import kr.shkworld.shktown.service.living.SlaughterAdmin;
import kr.shkworld.shktown.service.living.SlaughterModule;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.integration.customcrops.FarmingGuard;
import kr.shkworld.shktown.integration.customfishing.FishingGuard;
import kr.shkworld.shktown.listener.living.ResourceNodeListener;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.living.FarmingStorage;
import kr.shkworld.shktown.persistence.living.LivingDeliveryStorage;
import kr.shkworld.shktown.service.license.PromotionService;
import kr.shkworld.shktown.service.living.FarmingModule;
import kr.shkworld.shktown.service.living.FishingModule;
import kr.shkworld.shktown.service.living.ResourceNodeRespawns;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * 생활 직업(벌목·채광·낚시·농사) 초기화. 공통 DB 테이블·기존 납품 기록 실패는 생활 직업 전체를 끄고, 직업별 설정·명령
 * 오류는 그 직업만 끈다 (S9 M2).
 */
public final class LivingBootstrap {
    private final JavaPlugin plugin;
    private final LiveConfigs configs;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;
    private final LifeLicenseRepository licenses;
    private final LivingDeliveryStorage storage;
    private final PlayerTasks tasks;
    /** 영수증 결제를 쓸 수 없으면 null (아이템 구매는 기존 출금 경로). */
    private final kr.shkworld.shktown.service.economy.ItemPurchases purchases;
    private final ResourceNodeRespawns respawns;
    private final kr.shkworld.shktown.core.vitals.BuffSources buffs = new kr.shkworld.shktown.core.vitals.BuffSources();
    private final ResourceNodeListener resourceNodes;
    /** ModelEngine이 있을 때만. 모델 등록 전에 로드된 노드의 모델을 다시 씌운다. */
    private kr.shkworld.shktown.integration.modelengine.NodeModelRepair nodeModels;
    private final ServiceGate gate;
    private final Messages messages;
    private final NpcDeals npc;
    private final kr.shkworld.shktown.command.settings.SettingsMenu settingsMenu;
    private final kr.shkworld.shktown.service.living.JobXpHud xpHud;
    private kr.shkworld.shktown.service.living.JobXpPlaceholders xpPlaceholders;
    private kr.shkworld.shktown.service.living.LivingStatusFeed statusFeed;
    private final kr.shkworld.shktown.service.living.LivingStatus status;

    private FishingModule fishing;
    private SlaughterModule slaughter;
    /** 알파 플레이 이벤트 (농사 심기·수확, 도축 세션 끝). */
    private final kr.shkworld.shktown.service.alpha.PlayEvents events;
    /** 생활 도감 기록 (core/life-dex.md). 테이블을 만들지 못했으면 null이고 기록·값은 비활성이다. */
    private kr.shkworld.shktown.persistence.living.LifeRecords lifeRecords;
    private kr.shkworld.shktown.service.living.DexRecorder dex = kr.shkworld.shktown.service.living.DexRecorder.NONE;
    private final kr.shkworld.shktown.core.common.Preferences preferences;
    /** 위치 레지스트리: 농사 구역·도축 우리의 {@code ref:}를 푼다 (locations.md). */
    private final kr.shkworld.shktown.config.location.Locations locations;
    private final kr.shkworld.shktown.service.health.VirtualHealth health;
    private final kr.shkworld.shktown.service.health.VirtualHealthHud healthHud;
    /** 공통 체력의 피해·회복·기절 (POL-048). health.yml을 읽지 못하면 null (체력은 도축만 바꾼다) */
    private final kr.shkworld.shktown.service.health.HealthService healthService;
    /** 능력치(배고픔·목마름, POL-089). vitals.yml을 읽지 못하면 null. 체력 서비스의 자연 회복 조건이 생성 뒤에 읽어 final이 아니다 */
    private kr.shkworld.shktown.service.vitals.VitalsService vitals;
    /** 치료 아이템 사용 (VITAL-REQ-005~007). health.yml·healing.yml 중 하나라도 읽지 못하면 null */
    private kr.shkworld.shktown.service.health.HealingService healing;
    /** 농사가 켜진 뒤의 농사 규칙. 월드 보호(WorldBuildGuard)가 농사 구역을 빼는 데 쓴다. 켜지기 전·실패 시 null */
    private static final UUID FARM_OWNERS = new UUID(0, 0);
    private volatile FarmingRules farmingRules;
    private Supplier<CompletableFuture<Map<String, UUID>>> farmOwners;

    /**
     * @param promotions   영수증 결제를 쓸 수 없으면 null (승급만 비활성)
     * @param nodeJobs     MythicMobs가 있으면 true. 없으면 노드 직업(벌목·채광)만 끈다
     * @param fishingGuard CustomFishing이 없으면 null (낚시를 켜지 않음)
     * @param farmingGuard CustomCrops가 없으면 null (농사를 켜지 않음)
     */
    public LivingBootstrap(JavaPlugin plugin, DataSource source, LifeLicenseRepository licenses,
                           PromotionService promotions, kr.shkworld.shktown.service.economy.ItemPurchaseService purchaseService,
                           String currency, ServiceGate gate, boolean nodeJobs,
                           FishingGuard fishingGuard, FarmingGuard farmingGuard, Messages messages,
                           kr.shkworld.shktown.command.settings.SettingsMenu settingsMenu,
                           kr.shkworld.shktown.core.common.Preferences preferences,
                           kr.shkworld.shktown.config.location.Locations locations,
                           kr.shkworld.shktown.service.audit.AdminAudit audit,
                           kr.shkworld.shktown.service.alpha.PlayEvents events,
                           kr.shkworld.shktown.service.license.TutorialProgress tutorial,
                           LiveConfigs configs, NpcDeals npc)
            throws IOException, SQLException {
        this.configs = configs;
        this.npc = npc;
        this.audit = audit;
        this.events = events;
        this.plugin = plugin;
        this.locations = locations;
        this.preferences = preferences;
        this.gate = gate;
        this.messages = messages;
        this.settingsMenu = settingsMenu;
        this.licenses = licenses;
        this.storage = new LivingDeliveryStorage(plugin, licenses);
        this.tasks = new PlayerTasks(plugin, source);
        this.purchases = purchaseService == null ? null
                : new kr.shkworld.shktown.service.economy.ItemPurchases(plugin, tasks, purchaseService);
        this.respawns = new ResourceNodeRespawns(plugin);
        this.xpHud = new kr.shkworld.shktown.service.living.JobXpHud(plugin, licenses, tasks, messages);
        hudTimes(plugin.getConfig());
        configs.registerKeys(yaml -> LiveConfigs.Change.of(() -> hudTimes(yaml)), "ui.job-xp-hud");
        this.xpHud.preferences(preferences);
        this.status = new kr.shkworld.shktown.service.living.LivingStatus(storage, messages);
        this.resourceNodes = new ResourceNodeListener(plugin, licenses, storage, tasks, respawns, gate, messages);
        this.resourceNodes.preferences(preferences);
        // 서버 공통 100HP 가상 체력(POL-048): 바닐라 피해·자연 회복·기절·사망은 HealthService, 도축 세션은 도축이 맡는다
        var healthConfig = loadHealth();
        this.health = new kr.shkworld.shktown.service.health.VirtualHealth(healthConfig == null
                ? kr.shkworld.shktown.service.health.VirtualHealth.DEFAULT_MAX : healthConfig.rules().max());
        this.healthService = healthConfig == null ? null : new kr.shkworld.shktown.service.health.HealthService(plugin, health,
                healthConfig, messages, (id, vital, min) -> this.vitals != null && this.vitals.atLeast(id, vital, min),
                player -> slaughter != null && slaughter.inSession(player));
        if (healthService != null) {
            healthService.buffs(buffs);
        }
        this.vitals = enableVitals(source, messages, tutorial);
        new kr.shkworld.shktown.service.vitals.BodyEffects(plugin, buffs).enable();
        this.resourceNodes.buffs(buffs());
        if (healthConfig != null) {
            warnUnknownRegen(healthConfig);
        }
        this.healthHud = new kr.shkworld.shktown.service.health.VirtualHealthHud(plugin, preferences,
                vitals == null ? kr.shkworld.shktown.service.health.VirtualHealthHud.FALLBACK_HUDS : vitals.huds());
        if (vitals != null) {
            // vitals.yml의 다른 준비 함수(능력치 규칙)와 함께 적용된다
            configs.register("vitals", yaml -> {
                var huds = kr.shkworld.shktown.config.vitals.VitalsConfig.load(yaml).huds();
                return LiveConfigs.Change.of(() -> healthHud.huds(huds));
            });
        }
        if (healthService != null) {
            healthService.enable();
            this.healing = enableHealing(healthConfig, messages);
            configs.registerLocated("health", this::reloadHealth);
        }

        storage.initialize(source);
        prepareDex(source);
        this.resourceNodes.dex(dex);
        boolean deliveries = prepareDeliveries(source);
        if (nodeJobs && plugin.getServer().getPluginManager().isPluginEnabled("ModelEngine")) {
            nodeModels = new kr.shkworld.shktown.integration.modelengine.NodeModelRepair(plugin);
        }
        if (nodeJobs) {
            for (var profile : List.of(LivingJobCommands.Profile.WOODCUTTING, LivingJobCommands.Profile.MINING)) {
                var file = profile.license().getId() + ".yml";
                try {
                    enableJob(profile, load(file), promotions, currency, deliveries, gate);
                } catch (IOException | RuntimeException error) {
                    plugin.getLogger().log(Level.SEVERE, profile.name() + " 직업을 켜지 못했습니다 (" + file
                            + " 확인). 다른 생활 직업은 그대로 동작합니다.", error);
                }
            }
            if (nodeModels != null) {
                // 서버 시작 때 ModelEngine 모델 등록 전에 로드된 노드가 돼지로 보이지 않게 한다 (NodeModelRepair).
                plugin.getServer().getPluginManager().registerEvents(nodeModels, plugin);
                plugin.getServer().getScheduler().runTask(plugin, () -> nodeModels.repair());
            }
        } else {
            plugin.getLogger().severe("MythicMobs가 없어 노드 직업(벌목·채광)을 켜지 않습니다. 다른 생활 직업은 그대로 동작합니다.");
        }
        if (nodeJobs) {
            enableSlaughter(source, promotions, currency);
        } else {
            plugin.getLogger().severe("MythicMobs가 없어 도축을 켜지 않습니다.");
        }
        if (fishingGuard != null) {
            enableFishing(source, promotions, currency, deliveries, fishingGuard);
        } else {
            plugin.getLogger().info("CustomFishing이 없어 낚시를 켜지 않습니다.");
        }
        if (farmingGuard != null) {
            enableFarming(source, promotions, currency, deliveries, farmingGuard);
        } else {
            plugin.getLogger().info("CustomCrops가 없어 농사를 켜지 않습니다.");
        }

        var server = plugin.getServer();
        enableMelee();
        server.getPluginManager().registerEvents(xpHud, plugin);
        if (server.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            var feed = kr.shkworld.shktown.service.living.LivingStatusFeed.start(plugin, source, status, gate, messages);
            // 도축 모듈은 아이템 로드 뒤 콜백에서 생긴다: 입장 화면 값은 읽을 때 지금 모듈을 가져온다.
            feed.slaughter(() -> slaughter);
            statusFeed = feed;
            xpPlaceholders = new kr.shkworld.shktown.service.living.JobXpPlaceholders(plugin, xpHud, feed);
            xpPlaceholders.preferences(preferences);
            xpPlaceholders.health(healthService != null ? healthService::placeholder : health::placeholder);
            if (vitals != null) {
                xpPlaceholders.vitals(vitals::placeholder);
            }
            if (slaughter != null) {
                xpPlaceholders.slaughter(slaughter::hudValue);
            }
            if (lifeRecords != null) {
                var dexValues = kr.shkworld.shktown.service.living.DexPlaceholders.enable(plugin, source, lifeRecords, dexTotals(plugin.getConfig()),
                        CustomItems::displayName);
                configs.registerKeys(yaml -> LiveConfigs.Change.of(() -> dexValues.totals(dexTotals(yaml))), "dex.totals");
                xpPlaceholders.extend(dexValues::placeholder, "dex_");
            }
            xpPlaceholders.extend(kr.shkworld.shktown.integration.placeholder.MoneyPlaceholders::value,
                    kr.shkworld.shktown.integration.placeholder.MoneyPlaceholders.PREFIX);
            xpPlaceholders.register();
            healthHud.enable(); // 값(PlaceholderAPI)이 있을 때만 HUD를 띄운다
        } else {
            plugin.getLogger().info("PlaceholderAPI가 없어 직업 경험치 HUD와 메뉴 상태를 표시하지 않습니다.");
        }
        server.getPluginManager().registerEvents(resourceNodes, plugin);
        server.getScheduler().runTaskTimer(plugin, resourceNodes::tickPlayers, 1, 1);
        if (nodeJobs) {
            server.getScheduler().runTaskTimer(plugin, respawns::tick, 20, 20);
        }
    }

    /** HUD 설정을 끄면 이미 떠 있는 직업 경험치 팝업을 바로 걷는다. */
    public void hideHud(org.bukkit.entity.Player player) {
        xpHud.hide(player);
        healthHud.hide(player);
        if (slaughter != null) {
            slaughter.hideHud(player);
        }
    }

    /** HUD 설정을 다시 켜면 공통 체력 HUD와 진행 중인 도축 팝업을 다시 띄운다. 경험치 팝업은 다음 적립 때 뜬다. */
    public void showHud(org.bukkit.entity.Player player) {
        if (xpPlaceholders != null) {
            healthHud.show(player);
        }
        if (slaughter != null) {
            slaughter.showHud(player);
        }
    }

    /** 다른 기능의 `%shktown_<접두어>...%` 값을 연결한다. PlaceholderAPI가 없으면 아무것도 하지 않는다. */
    public void placeholders(java.util.function.BiFunction<org.bukkit.OfflinePlayer, String, String> values,
                             String... prefixes) {
        if (xpPlaceholders != null) {
            xpPlaceholders.extend(values, prefixes);
        }
    }

    /** 라이센스·납품·승급 값이 바뀌면 열린 화면을 다시 그린다. PlaceholderAPI가 없으면 아무것도 하지 않는다. */
    public void onStatusChange(java.util.function.Consumer<org.bukkit.entity.Player> redraw) {
        if (statusFeed != null) {
            statusFeed.onChange(redraw);
        }
    }

    /** `%shktown_ui_font%`를 연결한다. PlaceholderAPI가 없으면 아무것도 하지 않는다. */
    public void fonts(java.util.function.Function<java.util.UUID, String> fonts) {
        if (xpPlaceholders != null) {
            xpPlaceholders.fonts(fonts);
        }
    }

    /**
     * 생활 도감 기록 테이블(낚시 기존 테이블 포함)을 만들고 기록 창구를 연다. 만들지 못해도 생활 직업은 켠다 (기록·값만 빠진다).
     * 도감 표만 못 만들면 낚시 기록은 그대로 켠다.
     */
    private void prepareDex(DataSource source) {
        var records = new kr.shkworld.shktown.persistence.living.LifeRecords();
        try {
            records.initialize(source);
        } catch (IOException | SQLException error) {
            if (!records.fishingReady()) {
                plugin.getLogger().log(Level.WARNING, "생활 도감 기록 테이블을 만들지 못해 기록 없이 생활 직업을 켭니다.", error);
                return;
            }
            plugin.getLogger().log(Level.WARNING, "생활 도감 표(dex_stats·dex_catches)를 만들지 못해 낚시 기록만 켭니다.", error);
        }
        lifeRecords = records;
        dex = kr.shkworld.shktown.service.living.AsyncDexRecorder.forPlugin(plugin, source, records);
    }

    /** config.yml {@code dex.totals.<콘텐츠>}: 도감의 전체 종류 수. 0이나 없는 값은 정해지지 않음. */
    private java.util.Map<kr.shkworld.shktown.persistence.living.DexContent, Integer> dexTotals(org.bukkit.configuration.ConfigurationSection config) {
        var totals = new java.util.EnumMap<kr.shkworld.shktown.persistence.living.DexContent, Integer>(
                kr.shkworld.shktown.persistence.living.DexContent.class);
        var section = config.getConfigurationSection("dex.totals");
        if (section == null) {
            return totals;
        }
        for (var key : section.getKeys(false)) {
            var content = kr.shkworld.shktown.persistence.living.DexContent.byKey(key);
            int value = section.getInt(key, 0);
            if (content.isEmpty()) {
                plugin.getLogger().warning("config.yml dex.totals에 알 수 없는 콘텐츠가 있어 무시합니다: " + key);
            } else if (value > 0) {
                totals.put(content.get(), value);
            }
        }
        return totals;
    }

    /** 운영진의 생산 노드 설치·철거 ({@code /shkmap node}). */
    public kr.shkworld.shktown.service.living.NodePlacement nodePlacement() {
        return new kr.shkworld.shktown.service.living.NodePlacement(plugin.getServer(), resourceNodes::rules, respawns);
    }

    /** 생활 도감 기록 창구. 기록을 켜지 못했으면 아무것도 하지 않는 창구(NONE). 요리 등 다른 콘텐츠가 같은 창구로 기록한다. */
    public kr.shkworld.shktown.service.living.DexRecorder dex() {
        return dex;
    }

    /** 낚시는 노드가 없다: 명령·승급·납품은 {@link LivingJobCommands}를 그대로 쓰고, 낚시 흐름은 {@link FishingModule}이 맡는다. */
    private void enableFishing(DataSource source, PromotionService promotions, String currency, boolean deliveries,
                               FishingGuard guard) {
        var profile = LivingJobCommands.Profile.FISHING;
        var file = profile.license().getId() + ".yml";
        YamlConfiguration yaml;
        LivingJobOffers offers;
        try {
            // 설정 오류는 시작 시점에 바로 알린다.
            yaml = load(file);
            offers = LivingJobOffers.load(yaml);
            FishingRulesLoader.load(yaml);
            xpHud.register(profile, offers);
            limitExperience(profile, offers);
            status.register(profile.license(), offers);
        } catch (IOException | RuntimeException error) {
            fishingFailed(file, error);
            return;
        }
        // 도감 기록(낚시 기존 테이블 포함)은 prepareDex가 만들었다. 못 만들었으면 null이고 낚시는 기록 없이 켠다.
        var fishingRecords = lifeRecords;
        // 아이템 검증·명령 연결·가드 활성화는 CraftEngine 아이템 로드 뒤 (CustomItems.afterItemsLoaded).
        CustomItems.afterItemsLoaded(plugin, yaml.getStringList("rods").getFirst(), () -> {
            try {
                var module = FishingModule.prepare(plugin, yaml, licenses, tasks, gate, messages, fishingRecords);
                module.preferences(preferences);
                module.buffs(buffs());
                var commands = new LivingJobCommands(plugin, profile, storage, promotions, purchases, currency, tasks, offers,
                        deliveries, gate, messages, npc);
                commands.enable();
                module.start(guard);
                fishing = module;
                configs.registerLocated(profile.license().getId(), next -> {
                    var nextOffers = LivingJobOffers.load(next);
                    var rules = module.reload(next);
                    return LiveConfigs.Change.of(() -> {
                        rules.run();
                        applyOffers(profile, commands, nextOffers);
                    });
                });
                plugin.getLogger().info("낚시를 켰습니다.");
            } catch (RuntimeException error) {
                fishingFailed(file, error);
            }
        });
    }

    /**
     * 농사 (farming.md 3.1): 승급은 {@link LivingJobCommands}(교환·납품 없음), 농지·심기·수확은 {@link FarmingModule}.
     * 설정·테이블은 시작 시점에, 아이템 확인과 활성화는 CraftEngine 아이템 로드 뒤 (낚시와 같은 두 단계).
     */
    private void enableFarming(DataSource source, PromotionService promotions, String currency, boolean deliveries,
                               FarmingGuard guard) {
        var profile = LivingJobCommands.Profile.FARMING;
        var file = profile.license().getId() + ".yml";
        FarmingRules rules;
        kr.shkworld.shktown.listener.living.Visuals visuals;
        LivingJobOffers offers;
        var farmStorage = new FarmingStorage(licenses);
        var playerSettings = new kr.shkworld.shktown.persistence.PlayerSettingsStorage();
        try {
            farmStorage.initialize(source); // 설정이 잘못돼 농사가 꺼져도 /shkmap plots가 주인을 확인할 수 있어야 한다
            farmOwners = () -> {
                var found = new CompletableFuture<Map<String, UUID>>();
                tasks.run(FARM_OWNERS, farmStorage::owners, owners -> {
                    var players = new HashMap<String, UUID>();
                    owners.forEach((plot, owner) -> players.put(plot, owner.player()));
                    found.complete(players);
                }, () -> found.completeExceptionally(new IllegalStateException("농지 주인을 확인하지 못했습니다")));
                return found;
            };
            var yaml = load(file);
            offers = LivingJobOffers.load(yaml);
            xpHud.register(profile, offers);
            limitExperience(profile, offers);
            rules = FarmingRulesLoader.load(yaml, locations.refs());
            visuals = kr.shkworld.shktown.listener.living.Visuals.load(yaml, plugin.getLogger());
            playerSettings.initialize(source);
            status.register(profile.license(), offers);
        } catch (IOException | SQLException | RuntimeException error) {
            farmingFailed(file, error);
            return;
        }
        CustomItems.afterItemsLoaded(plugin, rules.crops().values().iterator().next().seed(), () -> {
            try {
                var module = FarmingModule.prepare(plugin, rules, farmStorage, licenses, tasks, gate, messages, visuals,
                        playerSettings);
                module.preferences(preferences);
                module.buffs(buffs());
                module.dex(dex);
                module.playEvents(events);
                module.purchases(purchases, currency);
                module.npc(npc);
                module.audit(audit);
                module.settings(settingsMenu);
                if (xpPlaceholders != null) {
                    xpPlaceholders.farmProtection(module::protectsUnripe);
                    xpPlaceholders.extend(new kr.shkworld.shktown.service.living.FarmPlaceholders(plugin, module)::placeholder,
                            kr.shkworld.shktown.service.living.FarmPlaceholders.PREFIX);
                }
                farmingRules = rules;
                var commands = new LivingJobCommands(plugin, profile, storage, promotions, purchases, currency, tasks, offers,
                        deliveries, gate, messages, npc);
                module.start(guard, commands::enable);
                configs.registerLocated(profile.license().getId(), yaml -> {
                    var nextOffers = LivingJobOffers.load(yaml);
                    var nextRules = FarmingRulesLoader.load(yaml, locations.refs());
                    var apply = module.reload(nextRules, kr.shkworld.shktown.listener.living.Visuals.load(yaml, plugin.getLogger()));
                    return LiveConfigs.Change.of(() -> {
                        apply.run();
                        farmingRules = nextRules;
                        applyOffers(profile, commands, nextOffers);
                    });
                });
            } catch (RuntimeException error) {
                farmingFailed(file, error);
            }
        });
    }

    /**
     * 도축 (slaughter.md 3장): 라이센스 구매·칼·승급은 {@link LivingJobCommands}, 입장권·도축장 세션은 {@link SlaughterModule}.
     * 설정·테이블은 시작 시점에, 아이템 확인과 활성화는 CraftEngine 아이템 로드 뒤 (농사와 같은 두 단계). 동물은 MythicMobs 몹이다.
     */
    private void enableSlaughter(DataSource source, PromotionService promotions, String currency) {
        var profile = LivingJobCommands.Profile.SLAUGHTER;
        var file = profile.license().getId() + ".yml";
        SlaughterRules rules;
        kr.shkworld.shktown.listener.living.Visuals visuals;
        kr.shkworld.shktown.service.living.SlaughterPresentation presentation;
        LivingJobOffers offers;
        var slaughterStorage = new SlaughterStorage();
        try {
            var yaml = load(file);
            offers = LivingJobOffers.load(yaml);
            xpHud.register(profile, offers);
            limitExperience(profile, offers);
            rules = SlaughterRulesLoader.load(yaml, locations.refs());
            // 승급이 없는 최고 등급(5급)은 experience-cap에서 멈춘다 (개발자 2026-12-09)
            applySlaughterLimits(rules);
            visuals = kr.shkworld.shktown.listener.living.Visuals.load(yaml, plugin.getLogger());
            presentation = kr.shkworld.shktown.service.living.SlaughterPresentation.load(yaml);
            slaughterStorage.initialize(source);
            status.register(profile.license(), offers);
        } catch (IOException | SQLException | RuntimeException error) {
            slaughterFailed(file, error);
            return;
        }
        CustomItems.afterItemsLoaded(plugin, rules.animals().values().iterator().next().meat(), () -> {
            try {
                var module = new SlaughterModule(plugin, rules, slaughterStorage, licenses, tasks, gate, messages, visuals,
                        presentation);
                module.preferences(preferences);
                module.buffs(buffs());
                module.dex(dex);
                module.playEvents(events);
                module.virtualHealth(health);
                if (healthService != null) {
                    // 도축장 즉사도 서버 공통 사망(페널티·병원 부활)으로 (「라이센스/도축업」 "서버 공통 사망 시스템에 따른다")
                    module.deathHandler(player -> healthService.kill(player, "slaughter"));
                }
                module.purchases(purchases, currency);
                module.npc(npc);
                module.verifyItems();
                for (var name : java.util.List.of("도축장", "도축장관리")) {
                    java.util.Objects.requireNonNull(plugin.getCommand(name), "plugin.yml에 없는 명령: " + name);
                }
                var commands = new LivingJobCommands(plugin, profile, storage, promotions, purchases, currency, tasks, offers, false,
                        gate, messages, npc);
                commands.enable();
                plugin.getCommand("도축장").setExecutor((sender, command, label, args) -> {
                    module.command(sender, args);
                    return true;
                });
                var admin = new SlaughterAdmin(plugin, rules, slaughterStorage, tasks, gate, messages, audit);
                plugin.getCommand("도축장관리").setExecutor((sender, command, label, args) -> {
                    admin.command(sender, args);
                    return true;
                });
                plugin.getServer().getPluginManager().registerEvents(new SlaughterListener(module), plugin);
                module.start();
                slaughter = module;
                configs.registerLocated(profile.license().getId(), yaml -> {
                    var nextOffers = LivingJobOffers.load(yaml);
                    var nextRules = SlaughterRulesLoader.load(yaml, locations.refs());
                    var apply = module.reload(nextRules, kr.shkworld.shktown.listener.living.Visuals.load(yaml, plugin.getLogger()),
                            kr.shkworld.shktown.service.living.SlaughterPresentation.load(yaml));
                    return LiveConfigs.Change.of(() -> {
                        apply.run();
                        admin.rules(nextRules);
                        applyOffers(profile, commands, nextOffers);
                        applySlaughterLimits(nextRules);
                    });
                });
                // 아이템 로드 뒤에 만들어지므로 PAPI 연결(위 enable)보다 늦다. 농사처럼 여기서 연결한다 (QA L4-16)
                if (xpPlaceholders != null) {
                    xpPlaceholders.slaughter(module::hudValue);
                }
                plugin.getLogger().info("도축을 켰습니다. 우리 " + rules.pens().size() + "개.");
            } catch (RuntimeException error) {
                slaughterFailed(file, error);
            }
        });
    }

    /** 근접 공격 공통 규칙. 설정이 잘못되면 바닐라 전투 그대로 두고 경고한다. */
    private void enableMelee() {
        try {
            var rules = kr.shkworld.shktown.config.combat.MeleeRulesLoader.load(plugin.getConfig());
            var listener = new kr.shkworld.shktown.listener.combat.MeleeListener(rules, buffs);
            plugin.getServer().getPluginManager().registerEvents(listener, plugin);
            configs.registerKeys(yaml -> {
                var next = kr.shkworld.shktown.config.combat.MeleeRulesLoader.load(yaml);
                return LiveConfigs.Change.of(() -> listener.rules(next));
            }, "melee");
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.SEVERE, "근접 공격 규칙을 켜지 못했습니다 (config.yml melee 확인). 바닐라 전투 그대로입니다.", error);
        }
    }

    private void slaughterFailed(String file, Exception error) {
        plugin.getLogger().log(Level.SEVERE, "도축을 켜지 못했습니다 (" + file
                + " 확인). 다른 생활 직업은 그대로 동작합니다.", error);
    }

    private void farmingFailed(String file, Exception error) {
        plugin.getLogger().log(Level.SEVERE, "농사를 켜지 못했습니다 (" + file
                + " 확인). 농사 심기·수확은 차단되며 다른 생활 직업은 그대로 동작합니다.", error);
    }

    private void fishingFailed(String file, Exception error) {
        plugin.getLogger().log(Level.SEVERE, "낚시를 켜지 못했습니다 (" + file
                + " 확인). 낚시 보상은 차단되며 다른 생활 직업은 그대로 동작합니다.", error);
    }

    /** 기존 벌목 납품 기록 복사가 실패하면 하루 1회 보장을 확인할 수 없으므로 납품 기능을 켜지 않는다. */
    private boolean prepareDeliveries(DataSource source) {
        try {
            int copied = storage.copyWoodcuttingDeliveries(source);
            if (copied > 0) {
                plugin.getLogger().info("기존 벌목 납품 기록 " + copied + "건을 life_deliveries로 복사했습니다.");
            }
            return true;
        } catch (SQLException | RuntimeException error) {
            plugin.getLogger().log(Level.SEVERE, "기존 벌목 납품 기록을 복사하지 못해 일일 납품을 비활성화합니다.", error);
            return false;
        }
    }

    /** 모든 출처를 더한 버프 (core/buffs.md). 능력치 기능을 켜지 못했으면 음식·음료 버프만 빠진다. */
    public kr.shkworld.shktown.core.vitals.BuffSources buffs() {
        return buffs;
    }

    /**
     * 능력치를 켠다 (POL-089). 설정·DB 준비에 실패하면 능력치만 끄고 생활 직업은 그대로 둔다: 능력치가 없으면 줄지도 막지도 않는다.
     */
    private kr.shkworld.shktown.service.vitals.VitalsService enableVitals(DataSource source, Messages messages,
                                                                              kr.shkworld.shktown.service.license.TutorialProgress tutorial) {
        try {
            var config = kr.shkworld.shktown.config.vitals.VitalsConfig.load(
                    kr.shkworld.shktown.config.ServerYaml.load(plugin, "vitals.yml"));
            var vitalsStorage = new kr.shkworld.shktown.persistence.vitals.PlayerVitalsStorage();
            vitalsStorage.initialize(source);
            var service = new kr.shkworld.shktown.service.vitals.VitalsService(plugin, source, vitalsStorage, config, messages, health,
                    tutorial, buffs);
            service.enable();
            new kr.shkworld.shktown.listener.item.BuffList(service, messages).enable(plugin);
            buffs.add(service);
            buffs.caps(config.buffCaps());
            new kr.shkworld.shktown.command.admin.VitalsCommands(plugin, service, healthService, messages, audit).enable();
            configs.register("vitals", yaml -> {
                var next = kr.shkworld.shktown.config.vitals.VitalsConfig.load(yaml);
                var apply = service.reload(next);
                return LiveConfigs.Change.of(() -> {
                    buffs.caps(next.buffCaps());
                    apply.run();
                });
            });
            return service;
        } catch (IOException | SQLException | RuntimeException error) {
            plugin.getLogger().log(Level.SEVERE, "능력치(배고픔·목마름)를 켜지 못했습니다 (vitals.yml·player_vitals 확인). "
                    + "다른 기능은 그대로 동작합니다.", error);
            return null;
        }
    }

    /** health.yml (POL-048). 읽지 못하면 null: 바닐라 피해·회복은 바닐라대로 두고 다른 기능은 그대로 동작한다. */
    private kr.shkworld.shktown.config.health.HealthConfig loadHealth() {
        try {
            return kr.shkworld.shktown.config.health.HealthConfig.load(
                    kr.shkworld.shktown.config.ServerYaml.load(plugin, "health.yml"), locations.registry()::realWorld);
        } catch (IOException | RuntimeException error) {
            plugin.getLogger().log(Level.SEVERE, "공통 체력 규칙(health.yml)을 읽지 못해 바닐라 피해·회복을 가상 체력으로 옮기지 "
                    + "않습니다. 다른 기능은 그대로 동작합니다.", error);
            return null;
        }
    }

    /** healing.yml (VITAL-REQ-005~007). 읽지 못하면 null: 치료 아이템 사용만 꺼지고 체력은 그대로 동작한다. */
    private kr.shkworld.shktown.service.health.HealingService enableHealing(
            kr.shkworld.shktown.config.health.HealthConfig healthConfig, Messages messages) {
        try {
            var config = kr.shkworld.shktown.config.health.HealingConfig.load(
                    kr.shkworld.shktown.config.ServerYaml.load(plugin, "healing.yml"),
                    healthConfig.rules().heals(), healthConfig.rules().max());
            var service = new kr.shkworld.shktown.service.health.HealingService(plugin, health, healthService, config, messages);
            service.enable();
            configs.register("healing", yaml -> {
                var current = healthService.config().rules();
                var next = kr.shkworld.shktown.config.health.HealingConfig.load(yaml, current.heals(), current.max());
                return LiveConfigs.Change.of(() -> service.config(next));
            });
            return service;
        } catch (IOException | RuntimeException error) {
            plugin.getLogger().log(Level.SEVERE, "치료 아이템 규칙(healing.yml)을 읽지 못해 치료 아이템 사용을 켜지 않습니다. "
                    + "다른 기능은 그대로 동작합니다.", error);
            return null;
        }
    }

    /** 서버 파일을 읽고 JAR의 새 기본 키를 점검한다 (QA N3). 추가 드롭은 빠진 항목만 JAR 값으로 채운다. */
    private YamlConfiguration load(String name) throws IOException {
        return kr.shkworld.shktown.config.ServerYaml.load(plugin, name);
    }

    /** 설정 검증과 명령 연결이 모두 성공한 뒤에만 도구를 등록한다 (일부만 켜진 직업을 만들지 않음). */
    private void enableJob(LivingJobCommands.Profile profile, YamlConfiguration yaml, PromotionService promotions,
                           String currency, boolean deliveries, ServiceGate gate) {
        var rules = ResourceNodeRulesLoader.load(profile.license(), yaml);
        var offers = LivingJobOffers.load(yaml);
        xpHud.register(profile, offers);
        limitExperience(profile, offers);
        status.register(profile.license(), offers);
        for (String tool : rules.tools().keySet()) {
            if (resourceNodes.hasTool(tool)) {
                throw new IllegalArgumentException("여러 직업에 등록된 도구: " + tool);
            }
        }
        var commands = new LivingJobCommands(plugin, profile, storage, promotions, purchases, currency, tasks, offers, deliveries,
                gate, messages, npc);
        commands.enable();
        resourceNodes.addTools(rules, kr.shkworld.shktown.listener.living.Visuals.load(yaml, plugin.getLogger()));
        if (nodeModels != null) {
            nodeModels.add(rules.tag(), rules.mob());
        }
        configs.registerLocated(profile.license().getId(), next -> {
            var nextRules = ResourceNodeRulesLoader.load(profile.license(), next);
            var nextOffers = LivingJobOffers.load(next);
            var visuals = kr.shkworld.shktown.listener.living.Visuals.load(next, plugin.getLogger());
            resourceNodes.checkTools(nextRules);
            return LiveConfigs.Change.of(() -> {
                resourceNodes.replaceTools(nextRules, visuals);
                if (nodeModels != null) {
                    nodeModels.add(nextRules.tag(), nextRules.mob());
                }
                applyOffers(profile, commands, nextOffers);
            });
        });
    }

    /** 다시 읽은 가격·승급·교환·납품을 명령과 표시, 경험치 상한에 함께 넣는다. */
    private void applyOffers(LivingJobCommands.Profile profile, LivingJobCommands commands, LivingJobOffers offers) {
        commands.offers(offers);
        xpHud.register(profile, offers);
        limitExperience(profile, offers);
        status.register(profile.license(), offers);
    }

    private void applySlaughterLimits(SlaughterRules rules) {
        licenses.limitExperienceAtOrBelow(kr.shkworld.shktown.core.license.LicenseType.SKINNING, SlaughterRules.MIN_GRADE,
                rules.experienceCap());
        status.registerEntries(rules.dailyEntries(), rules.tickets().basicDaily(), rules.zone());
    }

    /** 직업 경험치 HUD가 떠 있는 시간. */
    private void hudTimes(org.bukkit.configuration.ConfigurationSection config) {
        var times = config.getConfigurationSection("ui.job-xp-hud");
        xpHud.gainSound(config.getString("ui.job-xp-hud.gain-sound", "minecraft:entity.experience_orb.pickup"));
        xpHud.durations(
                kr.shkworld.shktown.config.ConfigInts.within(times, "gain-millis",
                        kr.shkworld.shktown.service.living.JobXpHud.DEFAULT_GAIN_MILLIS, 500, 29_000, plugin.getLogger()::warning),
                kr.shkworld.shktown.config.ConfigInts.within(times, "promotion-millis",
                        kr.shkworld.shktown.service.living.JobXpHud.DEFAULT_PROMOTION_MILLIS, 500, 29_000, plugin.getLogger()::warning));
    }

    /**
     * health.yml을 다시 읽는다. 최대 체력은 저장된 체력·표시의 기준이라 재시작해야 바뀐다. 치료 아이템(healing.yml)은 이 파일의 회복
     * 규칙을 참조하므로 함께 다시 확인한다.
     */
    private Runnable healthReloaded = () -> {};

    private LiveConfigs.Change reloadHealth(YamlConfiguration yaml) throws IOException {
        var restart = new java.util.ArrayList<String>();
        if (yaml.getInt("max", 100) != health.max()) {
            yaml.set("max", health.max());
            restart.add("health.yml max");
        }
        var next = kr.shkworld.shktown.config.health.HealthConfig.load(yaml, locations.registry()::realWorld);
        var nextHealing = healing == null ? null : kr.shkworld.shktown.config.health.HealingConfig.load(
                kr.shkworld.shktown.config.ServerYaml.load(plugin, "healing.yml"), next.rules().heals(), next.rules().max());
        return new LiveConfigs.Change(() -> {
            healthService.config(next);
            warnUnknownRegen(next);
            if (nextHealing != null) {
                healing.config(nextHealing);
            }
            healthReloaded.run();
        }, restart);
    }

    /** health.yml을 다시 읽은 뒤 할 일을 정한다 (내비의 병원 목적지). */
    public void onHealthReloaded(Runnable healthReloaded) {
        this.healthReloaded = healthReloaded;
    }

    private void warnUnknownRegen(kr.shkworld.shktown.config.health.HealthConfig config) {
        if (vitals == null || !config.rules().regen().enabled()) {
            return;
        }
        var unknown = new java.util.ArrayList<>(config.rules().regen().vitals());
        unknown.removeAll(vitals.vitalIds());
        if (!unknown.isEmpty()) {
            plugin.getLogger().warning("health.yml natural-regen.vitals에 vitals.yml에 없는 능력치가 있어 자연 회복이 되지 않습니다: " + unknown);
        }
    }

    /** 경험치는 현재 등급의 승급 기준까지만 쌓는다 (2026-12-15 공동 검수, 개발자 지시). 승급이 없는 최고 등급은 상한 없음. */
    private void limitExperience(LivingJobCommands.Profile profile, LivingJobOffers offers) {
        var maximum = new java.util.HashMap<Integer, Integer>();
        offers.promotions().forEach((grade, rule) -> maximum.put(grade, rule.xp()));
        licenses.limitExperience(profile.license(), maximum);
    }

    /** 메뉴·라이센스 수첩 상태 값. 전문 직업도 여기에 등록한다 (LICENSE-REQ-032). */
    public kr.shkworld.shktown.service.living.LivingStatus status() {
        return status;
    }

    /** 농지 ID마다 주인 (DB, 메인 스레드에서 끝난다). DB를 쓸 수 없으면 실패한다. */
    public CompletableFuture<Map<String, UUID>> farmOwners() {
        return farmOwners == null ? CompletableFuture.failedFuture(new IllegalStateException("농지 주인을 확인하지 못했습니다"))
                : farmOwners.get();
    }

    /** 능력치(배고픔·목마름·버프). vitals.yml을 읽지 못했으면 null. 요리 섭취가 쓴다. */
    public kr.shkworld.shktown.service.vitals.VitalsService vitals() {
        return vitals;
    }

    /** 공통 체력 (health.yml을 읽지 못했으면 null). 경제·공무직 연결용. */
    /** 지금 적용된 농사 규칙 (농사가 꺼져 있으면 null). */
    public FarmingRules farmingRules() {
        return farmingRules;
    }

    /** 농사가 켜져 있고 이 칸이 농사 구역 안인가 (농사 구역은 농사 규칙이 본인 농지만 편집을 허용한다). */
    public boolean inFarmingZone(String world, int x, int y, int z) {
        var rules = farmingRules;
        return rules != null && rules.inZone(world, x, y, z);
    }

    public kr.shkworld.shktown.service.health.HealthService health() {
        return healthService;
    }

    /** 치료 진행 읽기 값 (HUD 연결용). 치료 아이템이 꺼져 있으면 null. */
    public kr.shkworld.shktown.service.health.HealingService healing() {
        return healing;
    }

    /** 도축 세션 중인가 (교통 이용 불가 상태 등). 도축이 꺼져 있으면 false. */
    public boolean inSlaughterSession(org.bukkit.entity.Player player) {
        return slaughter != null && slaughter.inSession(player);
    }

    /** health.yml 설정 (페널티 비율 등). 체력이 꺼져 있으면 null. */
    public kr.shkworld.shktown.config.health.HealthConfig healthConfig() {
        return healthService == null ? null : healthService.config();
    }

    public void close() {
        if (slaughter != null) {
            slaughter.close();
        }
        if (healing != null) {
            healing.close();
        }
        if (healthService != null) {
            healthService.close(); // 기절 중인 플레이어는 사망 대신 남은 시간을 저장 (서버 정지)
        }
        if (fishing != null) {
            fishing.close();
        }
        if (xpPlaceholders != null) {
            xpPlaceholders.unregister();
        }
        resourceNodes.close();
        respawns.savePending();
        if (vitals != null) {
            vitals.close();
        }
    }
}
