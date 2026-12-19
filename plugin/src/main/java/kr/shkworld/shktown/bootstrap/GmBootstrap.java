package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.CommandTabs;
import kr.shkworld.shktown.command.admin.GmCommand;
import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.gm.GmLookups;
import kr.shkworld.shktown.core.gm.GmPendingActions;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalSlotSettings;
import kr.shkworld.shktown.listener.gm.GmReadOnlyView;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.bank.BankStorage;
import kr.shkworld.shktown.persistence.civil.CivilStorage;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.persistence.storage.ExtraInventoryStorage;
import kr.shkworld.shktown.persistence.storage.StorageBoxStorage;
import kr.shkworld.shktown.persistence.vitals.PlayerVitalsStorage;
import kr.shkworld.shktown.service.audit.AdminAudit;
import kr.shkworld.shktown.service.gm.GmActions;
import kr.shkworld.shktown.service.gm.GmMenus;
import kr.shkworld.shktown.service.gm.GmNames;
import kr.shkworld.shktown.service.gm.GmPlaceholders;
import kr.shkworld.shktown.service.gm.GmSnapshotLoader;
import kr.shkworld.shktown.service.license.ProfessionalLicenseService;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.util.Map;
import java.util.function.Supplier;

/**
 * GM 조회 화면 (T-CORE-037): {@code /shkgm}, 조회 캐시, {@code %shktown_gm_*%}, 읽기 전용 보관함 화면.
 * 읽기만 한다. 테이블은 다른 기능이 만들며 여기서는 만들지 않는다 (없으면 그 항목만 비어 나온다).
 */
public final class GmBootstrap implements Listener {
    /** 조회 값을 보는 권한. plugin.yml의 shktown.gm과 같다. */
    public static final String PERMISSION = GmCommand.PERMISSION;

    private static final Map<LicenseType, String> NAMES = Map.ofEntries(
            Map.entry(LicenseType.WOODCUTTING, "벌목"), Map.entry(LicenseType.MINING, "채광"),
            Map.entry(LicenseType.FISHING, "낚시"), Map.entry(LicenseType.FARMING, "농사"),
            Map.entry(LicenseType.SKINNING, "도축"), Map.entry(LicenseType.WOODWORKING, "목공"),
            Map.entry(LicenseType.SMELTING, "제련"), Map.entry(LicenseType.CRAFTING, "제작"),
            Map.entry(LicenseType.RECYCLING, "재활용"), Map.entry(LicenseType.COOKING, "요리"),
            Map.entry(LicenseType.THEFT, "절도"), Map.entry(LicenseType.APPRAISAL, "감정"));

    private final GmLookups lookups;
    private final GmActions actions;
    private final GmPlaceholders placeholders;

    private GmBootstrap(GmLookups lookups, GmActions actions, GmPlaceholders placeholders) {
        this.lookups = lookups;
        this.actions = actions;
        this.placeholders = placeholders;
    }

    /**
     * @param slots 전문 슬롯 설정. 없으면 슬롯·장착 목록을 비운다
     * @param civilRules 공무직 규칙 (공무직이 꺼져 있으면 null을 돌려준다)
     */
    public static GmBootstrap start(JavaPlugin plugin, DataSource database, Messages messages,
                                    ProfessionalSlotSettings slots, Supplier<CivilRules> civilRules, AdminAudit audit) {
        var lookups = new GmLookups();
        var loader = new GmSnapshotLoader(database, new BankStorage(), new CreditStorage(), new PremiumStorage(),
                new LifeLicenseRepository(), new ProfessionalProgressRepository(),
                slots == null ? null : new ProfessionalLicenseService(database, slots), new CivilStorage(),
                new PlayerVitalsStorage(), civilRules, type -> NAMES.getOrDefault(type, type.getId()), plugin.getLogger());
        var views = new GmReadOnlyView(plugin, database, new ExtraInventoryStorage(), new StorageBoxStorage(),
                new PremiumStorage(), messages);
        views.enable();
        var config = plugin.getConfig();
        // 이미 만들어진 서버 config.yml에 gm 구간이 없으면 Bukkit은 빈 구간을 준다: 그때는 JAR 기본 동작을 쓴다.
        var source = config.isSet("gm.actions") || config.getDefaults() == null ? config : config.getDefaults();
        var specs = GmActions.load(source.getConfigurationSection("gm.actions"), plugin.getLogger());
        plugin.getLogger().info("GM 화면 실행 동작 " + specs.size() + "개" + (source == config ? "" : " (서버 config.yml에 gm.actions가 없어 JAR 기본값)"));
        var pending = new GmPendingActions(Math.max(10, config.getLong("gm.pending-seconds", 120)) * 1000L);
        var menus = new GmMenus(plugin, messages);
        var actions = new GmActions(plugin, lookups, pending, specs, audit, menus, messages,
                config.getString("gm.cancel-word", "취소").strip(), System::currentTimeMillis, PERMISSION,
                new GmNames(id -> LicenseType.byId(id).map(NAMES::get), civilRules));
        plugin.getServer().getPluginManager().registerEvents(actions, plugin);
        CommandTabs.useGmActions(actions.ids());
        new GmCommand(plugin, lookups, loader, views, actions, menus, messages).enable();
        var bootstrap = new GmBootstrap(lookups, actions,
                new GmPlaceholders(lookups, actions, PERMISSION, BankBootstrap.ZONE, System::currentTimeMillis,
                        civilRules));
        plugin.getServer().getPluginManager().registerEvents(bootstrap, plugin);
        return bootstrap;
    }

    /** {@code %shktown_gm_*%}: PlaceholderAPI 확장에 {@link GmPlaceholders#PREFIX}로 연결한다. */
    public GmPlaceholders placeholders() {
        return placeholders;
    }

    /** GM이 나가면 조회를 지운다 (대상의 정보가 남지 않게). */
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lookups.clear(event.getPlayer().getUniqueId());
    }

    public void close() {
        actions.close();
        lookups.clearAll();
    }
}
