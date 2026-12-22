package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.credit.CreditCommands;
import kr.shkworld.shktown.command.storage.StorageCommands;
import kr.shkworld.shktown.config.VerifiedVersions;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.market.MarketProtection;
import kr.shkworld.shktown.listener.parttime.PartTimeShifts;
import kr.shkworld.shktown.listener.treasury.DeficitAlerts;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.core.storage.StoragePrices;
import kr.shkworld.shktown.listener.storage.StoragePurchaseMenu;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.integration.placeholder.FacilityPlaceholders;
import kr.shkworld.shktown.service.facility.FacilityStatus;
import kr.shkworld.shktown.integration.ultimateshop.ShopRefill;
import kr.shkworld.shktown.listener.storage.StorageSessions;
import kr.shkworld.shktown.listener.store.StoreBuyback;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.storage.StorageBoxStorage;
import kr.shkworld.shktown.service.economy.ItemPurchaseService;
import kr.shkworld.shktown.service.economy.ItemPurchases;
import kr.shkworld.shktown.service.storage.StorageExpansion;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;

/** 편의시설(S15): 크레딧 지갑, 개인 창고, 편의점 매입·재고 충전, 잠수 알바. */
public final class FacilityBootstrap {
    private final PlayerTasks tasks;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;
    private StorageSessions storage;

    /** @param purchases 검증된 MeowEco가 없으면 null (게임머니 결제만 막는다) */
    public FacilityBootstrap(JavaPlugin plugin, DataSource database, Messages messages, ItemPurchaseService purchases,
                             String currency, ServiceGate gate, TreasuryStorage treasury, DeficitAlerts alerts,
                             kr.shkworld.shktown.config.location.Locations locations, kr.shkworld.shktown.service.audit.AdminAudit audit)
            throws IOException, SQLException {
        this.audit = audit;
        tasks = new PlayerTasks(plugin, database);
        var credits = new CreditStorage();
        credits.initialize(database);
        new CreditCommands(plugin, database, credits, messages, audit).enable();
        if (plugin.getServer().getPluginManager().isPluginEnabled("CraftEngine")) {
            enableCreditCards(plugin, credits, gate, messages);
        }
        enableStore(plugin, messages, gate);
        var jobs = enablePartTime(plugin, database, treasury, alerts, messages, gate, locations.refs());
        partTime = jobs;
        var boxes = new StorageBoxStorage();
        var prices = enableStorage(plugin, database, messages, purchases, currency, gate, boxes, credits);
        enablePlaceholders(plugin, database, credits, boxes, prices, jobs);
    }

    /** 크레딧 카드 사용 (T-CORE-031). config.yml credit.cards가 잘못되면 카드 사용만 끈다. */
    private void enableCreditCards(JavaPlugin plugin, CreditStorage credits, ServiceGate gate, Messages messages) {
        var section = plugin.getConfig().getConfigurationSection("credit.cards");
        var amounts = new java.util.LinkedHashMap<String, Long>();
        if (section != null) {
            for (var key : section.getKeys(false)) {
                amounts.put(key, section.getLong(key));
            }
        }
        kr.shkworld.shktown.core.credit.CreditCards cards;
        try {
            cards = new kr.shkworld.shktown.core.credit.CreditCards(amounts);
        } catch (IllegalArgumentException e) {
            plugin.getLogger().log(Level.SEVERE, "config.yml credit.cards가 올바르지 않아 크레딧 카드 사용을 끕니다.", e);
            return;
        }
        if (cards.amounts().isEmpty()) {
            plugin.getLogger().info("크레딧 카드 사용: 꺼짐 (credit.cards 비어 있음)");
            return;
        }
        new kr.shkworld.shktown.listener.credit.CreditCardListener(plugin, credits, tasks, cards, gate, messages).enable();
        plugin.getLogger().info("크레딧 카드 사용: " + cards.amounts().size() + "종");
    }

    /** @return 가격 설정이 잘못되어 창고를 시작하지 않으면 null */
    private StoragePrices enableStorage(JavaPlugin plugin, DataSource database, Messages messages,
                                        ItemPurchaseService purchases, String currency, ServiceGate gate,
                                        StorageBoxStorage boxes, CreditStorage credits)
            throws IOException, SQLException {
        StoragePrices prices;
        try {
            prices = new StoragePrices(
                    new BigDecimal(plugin.getConfig().getString("storage.first-row-price", "30000")),
                    plugin.getConfig().getLongList("storage.expansion-credits"));
        } catch (IllegalArgumentException e) {
            plugin.getLogger().log(Level.SEVERE, "config.yml storage 가격이 올바르지 않아 개인 창고를 시작하지 않습니다.", e);
            return null;
        }
        boxes.initialize(database);
        storage = new StorageSessions(plugin, database, boxes, tasks, gate, messages);
        storage.enable();
        var menu = new StoragePurchaseMenu(plugin, boxes, credits, prices,
                new StorageExpansion(database, credits, boxes, prices),
                purchases == null ? null : new ItemPurchases(plugin, tasks, purchases), currency, storage, tasks, gate,
                messages);
        menu.enable();
        new StorageCommands(plugin, database, boxes, storage, menu, audit).enable();
        return prices;
    }

    private static void enablePlaceholders(JavaPlugin plugin, DataSource database, CreditStorage credits,
                                           StorageBoxStorage boxes, StoragePrices prices, PartTimeShifts jobs) {
        var server = plugin.getServer();
        if (!server.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            return;
        }
        var status = new FacilityStatus(player -> {
            try (var c = database.getConnection()) {
                // 창고를 시작하지 않았으면 테이블이 없을 수 있다.
                return new FacilityStatus.Wallet(credits.balance(c, player),
                        prices == null ? Map.of() : boxes.rows(c, player));
            }
        }, prices, jobs, server::isPrimaryThread,
                task -> server.getScheduler().runTaskAsynchronously(plugin, task), System::currentTimeMillis,
                error -> plugin.getLogger().log(Level.WARNING, "편의시설 메뉴 값을 읽지 못했습니다.", error));
        new FacilityPlaceholders(plugin, status).enable();
    }

    private static void enableStore(JavaPlugin plugin, Messages messages, ServiceGate gate) {
        var plugins = plugin.getServer().getPluginManager();
        var shop = plugins.getPlugin("UltimateShop");
        if (shop != null && shop.isEnabled()
                && VerifiedVersions.ULTIMATESHOP.includes(plugin.getConfig(), shop.getPluginMeta().getVersion())) {
            ShopRefill.schedule(plugin);
        }
        if (plugins.isPluginEnabled("Vault")) {
            try {
                var store = plugin.getConfig().getConfigurationSection("store");
                long price = store == null ? StoreBuyback.DEFAULT_PRICE_PER_ITEM
                        : kr.shkworld.shktown.config.ConfigInts.optionalLong(store, "price-per-item", StoreBuyback.DEFAULT_PRICE_PER_ITEM);
                if (price > StoreBuyback.DEFAULT_PRICE_PER_ITEM) {
                    // 편의점은 제외 목록 밖의 모든 아이템을 같은 값에 산다. 상점 최저 구매가보다 비싸면 사서 되파는 무한 수익이 생긴다 (QA R-3)
                    plugin.getLogger().warning("store.price-per-item = " + price + "원: 상점에서 이보다 싸게 파는 아이템이 있으면 "
                            + "사서 되파는 무한 수익이 생깁니다. 모든 상점 최저 구매가 이하인지 확인하세요.");
                }
                new StoreBuyback(plugin, plugin.getConfig().getStringList("store.sell-excluded"),
                        plugins.isPluginEnabled("CraftEngine") ? CustomItems::id : item -> "", gate, messages, price).enable();
            } catch (IllegalArgumentException e) {
                // 돈과 관련된 값이라 기본값으로 대신하지 않고 매입을 끈다
                plugin.getLogger().severe("config.yml store 매입가가 올바르지 않아 편의점 매입을 끕니다: " + e.getMessage());
            }
        }
    }

    private PartTimeShifts enablePartTime(JavaPlugin plugin, DataSource database, TreasuryStorage treasury, DeficitAlerts alerts,
                                Messages messages, ServiceGate gate, kr.shkworld.shktown.config.location.LocationRefs refs) {
        if (!plugin.getServer().getPluginManager().isPluginEnabled("Vault")) {
            return null;
        }
        var config = plugin.getConfig();
        kr.shkworld.shktown.core.parttime.PartTimeWages wages;
        try {
            wages = kr.shkworld.shktown.config.parttime.PartTimeConfig.wages(config.getConfigurationSection("parttime"),
                    plugin.getLogger()::warning);
        } catch (IllegalArgumentException e) {
            plugin.getLogger().log(Level.SEVERE, "config.yml parttime 값이 올바르지 않아 잠수 알바를 시작하지 않습니다.", e);
            return null;
        }
        var seats = new LinkedHashMap<String, PartTimeShifts.Seat>();
        var section = seatSection(config);
        if (section != null) {
            for (var id : section.getKeys(false)) {
                var name = section.getString(id + ".name", id);
                // location은 인라인 위치 또는 {ref: <지점 id>} (locations.md). ref를 풀 수 없으면 그 자리만 건너뛴다.
                var location = refs.location(section, id + ".location", "config.yml parttime.seats." + id + ".location");
                if (location.isEmpty() && kr.shkworld.shktown.config.location.LocationRefs.refAt(section, id + ".location") != null) {
                    continue;
                }
                // 자동 퇴근 위치(선택, T-CORE-045). 풀 수 없는 ref면 경고만 하고 옮기지 않는다.
                var leave = refs.location(section, id + ".leave-location", "config.yml parttime.seats." + id + ".leave-location");
                seats.put(id, new PartTimeShifts.Seat(name, location.orElse(null),
                        section.getString(id + ".facility", ""), section.getString(id + ".branch", ""),
                        section.getString(id + ".job", name), leave.orElse(null)));
            }
        }
        var shifts = new PartTimeShifts(plugin, treasury, alerts, tasks, wages, seats, gate, messages, audit);
        shifts.enable();
        return shifts;
    }

    /**
     * 알바 자리 구간. 서버 config.yml에 {@code parttime.seats}가 있으면 비어 있어도({@code seats: {}}) 그대로 쓴다: 자리가 없으면
     * 모든 알바가 꺼진다 (알파 제외 용도). 이미 만들어진 서버 config.yml에 이 키 자체가 없을 때만 JAR 기본 자리를 쓴다.
     */
    static org.bukkit.configuration.ConfigurationSection seatSection(org.bukkit.configuration.Configuration config) {
        var source = config.isSet("parttime.seats") || config.getDefaults() == null ? config : config.getDefaults();
        return source.getConfigurationSection("parttime.seats");
    }

    private PartTimeShifts partTime;

    /** 잠수 알바. 설정이 잘못돼 켜지 않았으면 null. */
    public PartTimeShifts partTime() {
        return partTime;
    }

    /** 안전 종료 대기 조건 중 아직 저장하지 않은 창고 수. DB 작업 수는 {@code PlayerTasks.pendingAll}이 센다. */
    public int unsavedStorage() {
        return storage == null ? 0 : storage.unsaved();
    }

    /** DB를 닫기 전에 부른다. */
    public void close() {
        if (storage != null) {
            storage.close();
        }
    }
}
