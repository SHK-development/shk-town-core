package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.npc.NpcDeals;
import kr.shkworld.shktown.command.civil.CityHallWeeklyCommand;
import kr.shkworld.shktown.command.civil.CivilCommands;
import kr.shkworld.shktown.config.ServerYaml;
import kr.shkworld.shktown.config.cityhall.CityHallTaxiSettings;
import kr.shkworld.shktown.config.civil.CivilConfig;
import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.config.reload.LiveConfigs;
import kr.shkworld.shktown.config.shop.ShopSettings;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.listener.cityhall.CityHallArrivals;
import kr.shkworld.shktown.listener.cityhall.CityHallHelp;
import kr.shkworld.shktown.listener.cityhall.CityHallTaxi;
import kr.shkworld.shktown.listener.shop.AgencyShop;
import kr.shkworld.shktown.listener.treasury.DeficitAlerts;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.cityhall.ArrivalStorage;
import kr.shkworld.shktown.persistence.shop.AgencyStockStorage;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.service.civil.CivilService;
import kr.shkworld.shktown.service.shop.ShopPurchases;
import kr.shkworld.shktown.service.transit.SafeTeleportMover;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.logging.Level;

/**
 * 시청·기관 창고 기능 연결: 전입 대기, 택시권, 시청 물품 상점, 119 창고 ({@code SHKTown}에서 분리, T-CORE-020).
 * 각 기능은 설정이 꺼져 있으면 만들지 않고, 초기화에 실패하면 그 기능만 끄고 로그를 남긴다.
 */
public final class CityHallBootstrap {
    private final JavaPlugin plugin;
    private final DataSource database;
    private final Messages messages;
    private final Locations locations;
    private final PlayEvents events;
    private final LiveConfigs configs;
    private final NpcDeals npc;
    private final Predicate<Player> staffOnDuty;

    public CityHallBootstrap(JavaPlugin plugin, DataSource database, Messages messages, Locations locations,
                             PlayEvents events, LiveConfigs configs, NpcDeals npc, Predicate<Player> staffOnDuty) {
        this.plugin = plugin;
        this.database = database;
        this.messages = messages;
        this.locations = locations;
        this.events = events;
        this.configs = configs;
        this.npc = npc;
        this.staffOnDuty = staffOnDuty;
    }

    /** 시청 전입 위치: 인라인 위치 또는 {ref: <지점 id>}. 없거나 ref를 풀 수 없으면 null (옮기지 않음, 풀 수 없으면 경고). */
    private Location location(ConfigurationSection section, String key) {
        return locations.refs().location(section, key, "config.yml cityhall.arrival." + key).orElse(null);
    }

    /** 위치를 적었는데 풀지 못했고 지금은 위치가 있으면 거절한다 (켤 때부터 없던 위치는 넘긴다). */
    private Location nextLocation(ConfigurationSection arrival, String key, Location now) {
        var next = location(arrival, key);
        if (next == null && now != null && arrival.isSet(key)) {
            throw new IllegalArgumentException("cityhall.arrival." + key + " 위치를 찾을 수 없습니다");
        }
        return next;
    }

    private CityHallArrivals.Settings arrivalSettings(ConfigurationSection section, Location waiting, Location advanced) {
        return new CityHallArrivals.Settings(true, section.getLong("wait-seconds", 300) * 1000L,
                section.getLong("check-ticks", 20), waiting, advanced, section.getStringList("advanced-commands"), section.getLong("advanced-commands-delay-ticks", 0),
                section.getStringList("guided-commands"));
    }

    /** 신규 시민 전입 대기·심화 (CITYHALL-REQ-002·003). 켜지면 {@code /공무 안내 <이름>}을 붙인다. 기본 꺼짐. */
    public void arrivals(Map<String, CivilCommands.Extension> civil) {
        var section = plugin.getConfig().getConfigurationSection("cityhall.arrival");
        if (section == null || !section.getBoolean("enabled", false)) {
            return;
        }
        try {
            var settings = arrivalSettings(section, location(section, "waiting-location"),
                    location(section, "advanced-location"));
            var storage = new ArrivalStorage();
            storage.initialize(database);
            var arrivals = new CityHallArrivals(plugin, messages, settings, storage, new PlayerTasks(plugin, database),
                    staffOnDuty);
            arrivals.playEvents(events);
            arrivals.enable();
            civil.put("안내", new CivilCommands.Extension() {
                @Override
                public void run(Player player, String[] args) {
                    arrivals.guide(player, args);
                }

                @Override
                public List<String> complete(Player player, String prefix) {
                    return arrivals.waitingNames(prefix);
                }
            });
            var live = new AtomicReference<>(settings);
            configs.registerLocatedKeys(yaml -> {
                var arrival = yaml.getConfigurationSection("cityhall.arrival");
                if (arrival == null) {
                    throw new IllegalArgumentException("cityhall.arrival이 없습니다");
                }
                var next = arrivalSettings(arrival,
                        nextLocation(arrival, "waiting-location", live.get().waitingLocation()),
                        nextLocation(arrival, "advanced-location", live.get().advancedLocation()));
                return LiveConfigs.Change.of(() -> {
                    live.set(next);
                    arrivals.reload(next);
                });
            }, "cityhall.arrival.wait-seconds", "cityhall.arrival.waiting-location", "cityhall.arrival.advanced-location",
                    "cityhall.arrival.advanced-commands", "cityhall.arrival.advanced-commands-delay-ticks",
                    "cityhall.arrival.guided-commands");
            plugin.getLogger().info("시청 전입: 대기 " + settings.waitMillis() / 1000 + "초");
        } catch (IOException | SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "시청 전입을 초기화하지 못했습니다 (cityhall.arrival·DB 확인).", e);
        }
    }

    /**
     * 시청 주간 안내 기록 조회 {@code /시청 주간 기록} (시청 기획서 2.바, T-CORE-041). 볼 사람을 직급으로 가리므로 공무직이 켜져
     * 있어야 한다. 기록은 전입 대기({@link #arrivals})가 남기며, 전입이 꺼져 있어도 지난 기록은 볼 수 있게 표를 준비한다.
     */
    public void weekly(CivilService civil) {
        var command = Objects.requireNonNull(plugin.getCommand("시청"), "plugin.yml에 없는 명령: 시청");
        if (civil == null) {
            command.setExecutor((sender, c, label, args) -> {
                messages.send(sender, "cityhall.weekly-unavailable");
                return true;
            });
            return;
        }
        try {
            var storage = new ArrivalStorage();
            storage.initialize(database);
            var weekly = new CityHallWeeklyCommand(plugin, messages, civil, storage, new PlayerTasks(plugin, database),
                    CityHallWeeklyCommand.View.parse(plugin.getConfig()),
                    () -> kr.shkworld.shktown.config.time.TimeSettings.seconds("cityhall-arrival",
                            plugin.getConfig().getLong("cityhall.arrival.wait-seconds", 300)));
            weekly.enable();
            configs.registerKeys(yaml -> {
                var next = CityHallWeeklyCommand.View.parse(yaml);
                return LiveConfigs.Change.of(() -> weekly.reload(next));
            }, "cityhall.weekly");
        } catch (IOException | SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "시청 주간 기록을 초기화하지 못했습니다 (config.yml cityhall.weekly·DB 확인).", e);
            command.setExecutor((sender, c, label, args) -> {
                messages.send(sender, "cityhall.weekly-unavailable");
                return true;
            });
        }
    }

    /**
     * 시청 택시권 사용 (CITYHALL-REQ-016). 목적지는 전입 대기와 같은 cityhall.arrival.waiting-location(위치 레지스트리 ref 지원)이고,
     * 없으면 택시권은 안내만 한다. 근무 판정은 이동권과 같은 노드. 기본 꺼짐.
     */
    public void taxi() {
        try {
            var hall = plugin.getConfig().getConfigurationSection("cityhall");
            var settings = CityHallTaxiSettings.parse(hall == null ? null : hall.getConfigurationSection("taxi"));
            if (!settings.enabled()) {
                return;
            }
            var arrival = hall.getConfigurationSection("arrival");
            var destination = arrival == null ? null : location(arrival, "waiting-location");
            if (destination == null) {
                plugin.getLogger().warning("시청 택시권: cityhall.arrival.waiting-location이 없어 택시권은 안내만 합니다.");
            }
            var taxi = new CityHallTaxi(plugin, messages, settings,
                    staffOnDuty,
                    new SafeTeleportMover(plugin), destination);
            taxi.playEvents(events);
            taxi.enable();
            var place = new AtomicReference<>(destination);
            configs.registerLocatedKeys(yaml -> {
                var next = CityHallTaxiSettings.parse(yaml.getConfigurationSection("cityhall.taxi"));
                var section = yaml.getConfigurationSection("cityhall.arrival");
                var to = section == null ? null : nextLocation(section, "waiting-location", place.get());
                return LiveConfigs.Change.of(() -> {
                    place.set(to);
                    taxi.reload(next, to);
                });
            }, "cityhall.taxi.ticket-item", "cityhall.taxi.cooldown-seconds", "cityhall.taxi.search-range",
                    "cityhall.arrival.waiting-location");
            plugin.getLogger().info("시청 택시권: 쿨다운 " + settings.cooldownMillis() / 1000 + "초 [임시]");
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "시청 택시권을 초기화하지 못했습니다 (config.yml cityhall.taxi 확인).", e);
        }
    }

    /**
     * 시청 업무 물품 상점 (CITYHALL-REQ-013·014·018·019). 공무직이 꺼져 있거나 config.yml cityhall.shop이 공무직 설정과
     * 맞지 않으면 상점만 끈다. 기본은 꺼짐.
     */
    public void shop(TreasuryStorage treasury, DeficitAlerts alerts, CivilService civil, ServiceGate gate) {
        try {
            var section = plugin.getConfig().getConfigurationSection("cityhall.shop");
            if (section == null || !section.getBoolean("enabled", false)) {
                return;
            }
            var settings = ShopSettings.parse(section);
            var shop = agencyShop(treasury, alerts, civil, gate, settings, AgencyStockStorage.cityHall(),
                    ShopPurchases.CITYHALL_REF_PREFIX, AgencyShop.Profile.CITY_HALL);
            if (shop != null) {
                configs.registerKeys(yaml -> shopChange(shop,
                        ShopSettings.parse(yaml.getConfigurationSection("cityhall.shop"))), "cityhall.shop.orderers",
                        "cityhall.shop.max-quantity", "cityhall.shop.confirm-seconds", "cityhall.shop.take-amount",
                        "cityhall.shop.products", "cityhall.shop.bundles", "cityhall.shop.allow-return");
            }
        } catch (IOException | SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "시청 물품 상점을 초기화하지 못했습니다 (config.yml cityhall.shop·civil-service.yml·DB 확인).", e);
        }
    }

    /**
     * 119 창고 (MEDICAL-REQ-013·014·016). medical.yml {@code store}가 없거나 꺼져 있으면(기본) 만들지 않고, 공무직 설정과
     * 맞지 않으면 119 창고만 끈다.
     */
    public void medicalStore(TreasuryStorage treasury, DeficitAlerts alerts, CivilService civil, ServiceGate gate) {
        try {
            var section = ServerYaml.load(plugin, "medical.yml").getConfigurationSection("store");
            if (section == null || !section.getBoolean("enabled", false)) {
                return;
            }
            var settings = ShopSettings.parse(section, "medical");
            var shop = agencyShop(treasury, alerts, civil, gate, settings, AgencyStockStorage.medical(),
                    ShopPurchases.MEDICAL_REF_PREFIX, AgencyShop.Profile.MEDICAL);
            if (shop != null) {
                configs.register("medical", yaml -> shopChange(shop,
                        ShopSettings.parse(yaml.getConfigurationSection("store"), "medical")));
            }
        } catch (IOException | SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "119 창고를 초기화하지 못했습니다 (medical.yml store·civil-service.yml·DB 확인).", e);
        }
    }

    private static LiveConfigs.Change shopChange(AgencyShop shop, ShopSettings next) {
        shop.checkReload(next);
        return LiveConfigs.Change.of(() -> shop.reload(next));
    }

    /** 기관 물품 상점 공통 연결: 재고 테이블 준비와 주문·창고 명령 등록. 공무직이 꺼져 있으면 null. */
    private AgencyShop agencyShop(TreasuryStorage treasury, DeficitAlerts alerts, CivilService civil, ServiceGate gate,
                            ShopSettings settings, AgencyStockStorage stock, String refPrefix, AgencyShop.Profile profile)
            throws IOException, SQLException {
        if (civil == null) {
            plugin.getLogger().severe(profile.logTag() + " 상점은 공무직이 켜져 있어야 합니다 (civil-service.yml 확인).");
            return null;
        }
        stock.initialize(database);
        var shop = new AgencyShop(plugin, messages, gate, profile, settings, civil, new PlayerTasks(plugin, database),
                new ShopPurchases(treasury, stock, refPrefix), stock, alerts, npc);
        shop.enable();
        // 공무직 설정에서 상점 물품이 퇴근 회수 목록을 벗어나면 그 변경을 거절한다
        configs.register("civil-service", yaml -> {
            shop.checkRules(CivilConfig.parse(yaml));
            return LiveConfigs.Change.of(() -> { });
        });
        plugin.getLogger().info(profile.logTag() + " 상품 " + settings.catalog().products().size() + "종");
        return shop;
    }
}
