package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.civil.CityHallWeeklyCommand;
import kr.shkworld.shktown.command.civil.CivilCommands;
import kr.shkworld.shktown.config.ServerYaml;
import kr.shkworld.shktown.config.cityhall.CityHallTaxiSettings;
import kr.shkworld.shktown.config.location.Locations;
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
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

    public CityHallBootstrap(JavaPlugin plugin, DataSource database, Messages messages, Locations locations,
                             PlayEvents events) {
        this.plugin = plugin;
        this.database = database;
        this.messages = messages;
        this.locations = locations;
        this.events = events;
    }

    /** 시청 전입 위치: 인라인 위치 또는 {ref: <지점 id>}. 없거나 ref를 풀 수 없으면 null (옮기지 않음, 풀 수 없으면 경고). */
    private Location location(ConfigurationSection section, String key) {
        return locations.refs().location(section, key, "config.yml cityhall.arrival." + key).orElse(null);
    }

    /** 신규 시민 전입 대기·심화 (CITYHALL-REQ-002·003). 켜지면 {@code /공무 안내 <이름>}을 붙인다. 기본 꺼짐. */
    public void arrivals(Map<String, CivilCommands.Extension> civil) {
        var section = plugin.getConfig().getConfigurationSection("cityhall.arrival");
        if (section == null || !section.getBoolean("enabled", false)) {
            return;
        }
        try {
            var settings = new CityHallArrivals.Settings(true,
                    section.getLong("wait-seconds", 300) * 1000L, section.getLong("check-ticks", 20),
                    location(section, "waiting-location"), location(section, "advanced-location"),
                    section.getStringList("advanced-commands"), section.getLong("advanced-commands-delay-ticks", 0),
                    section.getStringList("guided-commands"));
            var storage = new ArrivalStorage();
            storage.initialize(database);
            var staffPermission = plugin.getConfig().getString("cityhall.staff-permission", "shktown.civil.cityhall.duty");
            var arrivals = new CityHallArrivals(plugin, messages, settings, storage, new PlayerTasks(plugin, database),
                    CityHallHelp.staffOnDuty(staffPermission));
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
                sender.sendMessage(messages.get("cityhall.weekly-unavailable"));
                return true;
            });
            return;
        }
        try {
            var config = plugin.getConfig();
            var storage = new ArrivalStorage();
            storage.initialize(database);
            var ranks = new HashSet<>(config.getStringList("cityhall.weekly.viewer-ranks"));
            if (!config.isList("cityhall.weekly.viewer-ranks")) {
                ranks.addAll(List.of("mayor", "manager"));
            }
            new CityHallWeeklyCommand(plugin, messages, civil, storage, new PlayerTasks(plugin, database),
                    config.getString("cityhall.weekly.agency", "cityhall"), ranks,
                    () -> kr.shkworld.shktown.config.time.TimeSettings.seconds("cityhall-arrival",
                            config.getLong("cityhall.arrival.wait-seconds", 300)),
                    ZoneId.of(config.getString("cityhall.weekly.zone", "Asia/Seoul"))).enable();
        } catch (IOException | SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "시청 주간 기록을 초기화하지 못했습니다 (config.yml cityhall.weekly·DB 확인).", e);
            command.setExecutor((sender, c, label, args) -> {
                sender.sendMessage(messages.get("cityhall.weekly-unavailable"));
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
                    CityHallHelp.staffOnDuty(hall.getString("staff-permission", "shktown.civil.cityhall.duty")),
                    new SafeTeleportMover(plugin), destination);
            taxi.playEvents(events);
            taxi.enable();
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
            agencyShop(treasury, alerts, civil, gate, settings, AgencyStockStorage.cityHall(),
                    ShopPurchases.CITYHALL_REF_PREFIX, AgencyShop.Profile.CITY_HALL);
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
            agencyShop(treasury, alerts, civil, gate, settings, AgencyStockStorage.medical(),
                    ShopPurchases.MEDICAL_REF_PREFIX, AgencyShop.Profile.MEDICAL);
        } catch (IOException | SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "119 창고를 초기화하지 못했습니다 (medical.yml store·civil-service.yml·DB 확인).", e);
        }
    }

    /** 기관 물품 상점 공통 연결: 재고 테이블 준비와 주문·창고 명령 등록. */
    private void agencyShop(TreasuryStorage treasury, DeficitAlerts alerts, CivilService civil, ServiceGate gate,
                            ShopSettings settings, AgencyStockStorage stock, String refPrefix, AgencyShop.Profile profile)
            throws IOException, SQLException {
        if (civil == null) {
            plugin.getLogger().severe(profile.logTag() + " 상점은 공무직이 켜져 있어야 합니다 (civil-service.yml 확인).");
            return;
        }
        stock.initialize(database);
        new AgencyShop(plugin, messages, gate, profile, settings, civil, new PlayerTasks(plugin, database),
                new ShopPurchases(treasury, stock, refPrefix), stock, alerts).enable();
        plugin.getLogger().info(profile.logTag() + " 상품 " + settings.catalog().products().size() + "종");
    }
}
