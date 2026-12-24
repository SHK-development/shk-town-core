package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.admin.MarketCommands;
import kr.shkworld.shktown.config.VerifiedVersions;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.market.MarketProtection;
import kr.shkworld.shktown.integration.ultimateshop.ProtectionGate;
import kr.shkworld.shktown.integration.ultimateshop.UltimateShopGuard;
import kr.shkworld.shktown.integration.ultimateshop.stock.ShopStock;
import kr.shkworld.shktown.persistence.market.MarketSchema;
import kr.shkworld.shktown.persistence.market.TripMarker;
import kr.shkworld.shktown.service.market.ShopBreaker;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;

/** 상점 보호(UltimateShop 거래 차단·접속 조건)와 상점 차단기. DB·설정 오류와 무관하게 다른 초기화보다 먼저 켠다. */
public final class MarketBootstrap {
    private static final int MARKET_SYNC_PERIOD_SECONDS = 60;
    private static final String SHOP_COMMAND = "ultimateshop";
    private static final String SHOP_COMMAND_PERMISSION = "shktown.market.command";
    private final JavaPlugin plugin;
    private MarketProtection marketProtection;
    private ShopBreaker shopBreaker;
    private UltimateShopGuard shopGuard;
    private ShopStock shopStock;

    public MarketBootstrap(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public MarketProtection protection() {
        return marketProtection;
    }

    public ShopBreaker breaker() {
        return shopBreaker;
    }

    /** 상점 보호 리스너가 없으면(UltimateShop 없음) 아무것도 하지 않는다. */
    public void onStockPurchase(java.util.function.LongConsumer sink) {
        if (shopGuard != null) {
            shopGuard.onStockPurchase(sink);
        }
    }

    /** UltimateShop이 있으면 보호를 켜고(실패 시 FAILED), 접속 조건·상태 점검·명령·DB 재시도를 항상 등록한다. */
    public void enable(ServiceGate gate, kr.shkworld.shktown.message.Messages messages,
                       kr.shkworld.shktown.service.audit.AdminAudit audit) {
        var logger = plugin.getLogger();
        shopBreaker = new ShopBreaker(new TripMarker(plugin.getDataFolder().toPath().resolve("market-breaker.trip")),
                Clock.systemUTC(), () -> marketProtection.healthy(), UUID::randomUUID, logger);
        var shop = plugin.getServer().getPluginManager().getPlugin("UltimateShop");
        BooleanSupplier listening = () -> true;
        if (shop == null) {
            marketProtection = MarketProtection.notRequired();
            logger.info("UltimateShop이 없어 상점 보호를 켜지 않습니다.");
        } else {
            closeShopCommand(messages);
            var vault = plugin.getServer().getServicesManager().getRegistration(Economy.class) != null;
            var version = shop.getPluginMeta().getVersion();
            var verified = VerifiedVersions.ULTIMATESHOP;
            if (!verified.includes(plugin.getConfig(), version)) {
                logger.severe("UltimateShop " + version + "의 거래 동작을 확인했으면 config.yml의 " + verified.key()
                        + "에 이 버전을 넣고 재시작하세요. 그 전까지 상점 거래를 모두 막습니다.");
            }
            var problem = MarketProtection.startupProblem(version, verified.list(plugin.getConfig()), vault);
            marketProtection = problem.map(MarketProtection::failed).orElseGet(MarketProtection::active);
            if (marketProtection.needsGuard()) {
                // FAILED여도 등록한다: 이때 리스너는 bypass 계정을 포함해 모든 거래를 취소한다 (MARKET-DEC-007).
                try {
                    var guard = new UltimateShopGuard(plugin, shopBreaker, marketProtection, gate, messages);
                    guard.enable();
                    shopGuard = guard;
                    if (marketProtection.guarding()) {
                        listening = guard::registered;
                        logger.info("UltimateShop " + version + " 상점 보호를 켰습니다 (DB 상태 확인 전까지 거래 차단).");
                    } else {
                        logger.warning("상점 보호 기능 비정상: 모든 상점 거래를 취소하는 리스너만 등록했습니다.");
                    }
                } catch (RuntimeException | LinkageError e) {
                    logger.log(Level.SEVERE, "상점 보호 리스너를 등록하지 못했습니다 (보호 비정상이면 bypass 계정의 거래를 막을 수 없음).", e);
                    marketProtection.fail("보호 리스너 등록 실패: " + e);
                }
            }
        }
        new ProtectionGate(plugin, marketProtection, shop, listening).enable();
        new MarketCommands(plugin, shopBreaker, marketProtection, audit).enable();
        if (shopGuard != null && marketProtection.guarding()) {
            try {
                var stock = new ShopStock(plugin, shopGuard::accepting);
                if (stock.enable()) {
                    shopStock = stock;
                }
            } catch (RuntimeException | LinkageError e) {
                logger.log(Level.SEVERE, "재고 상점 기능을 시작하지 못했습니다. 재고 상한이 적용되지 않습니다.", e);
            }
        }
        // 상점 차단기 DB 동기화 주기 (config.yml market.sync-period-seconds, 기본 60초)
        int seconds = kr.shkworld.shktown.config.ConfigInts.within(plugin.getConfig().getConfigurationSection("market"),
                "sync-period-seconds", MARKET_SYNC_PERIOD_SECONDS, 10, 3600, logger::warning);
        plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, () -> {
            try {
                shopBreaker.sync();
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.WARNING, "상점 차단기 DB 동기화 실패 (상점 거래 차단 유지, " + seconds + "초 후 재시도)", e);
            }
        }, 20L * seconds, 20L * seconds);
    }

    /**
     * 일반 유저의 {@code /shop}을 막는다 (POL-061). UltimateShop은 모두에게 메인 메뉴와 sellall, sellhand를 열어 두고, 인자 없는
     * {@code /shop}은 권한도 확인하지 않아 기본 예제 상점에서 바닐라 물건을 팔 수 있다. NPC와 화면의 거래는 콘솔이 하므로 그대로 된다.
     */
    private void closeShopCommand(kr.shkworld.shktown.message.Messages messages) {
        var command = plugin.getServer().getPluginCommand(SHOP_COMMAND);
        if (command == null) {
            plugin.getLogger().severe("UltimateShop의 /shop 명령을 찾지 못해 막지 못했습니다. 일반 유저가 기본 상점에서 거래할 수 있습니다.");
            return;
        }
        command.setPermission(SHOP_COMMAND_PERMISSION);
        command.permissionMessage(messages.get("common.no-permission"));
    }

    /** 차단기 DB 준비. 실패해도 다른 기능은 계속 초기화하고, 상점 거래는 차단 상태로 남는다. */
    public void attachDatabase(DataSource database) {
        if (shopStock != null) {
            shopStock.startHistory(database);
        }
        try {
            MarketSchema.initialize(database);
            shopBreaker.attach(database);
            kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
                try {
                    shopBreaker.sync();
                    plugin.getLogger().info("상점 차단기 상태 확인: " + shopBreaker.snapshot().state()
                            + " v" + shopBreaker.snapshot().version());
                } catch (SQLException | RuntimeException e) {
                    plugin.getLogger().log(Level.SEVERE, "상점 차단기 상태를 읽지 못했습니다 (상점 거래 차단, 1분마다 재시도)", e);
                }
            });
        } catch (SQLException | IOException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "상점 차단기 테이블을 준비하지 못했습니다. 상점 거래는 차단 상태로 남습니다.", e);
        }
    }
}
