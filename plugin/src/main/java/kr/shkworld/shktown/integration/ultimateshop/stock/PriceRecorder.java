package kr.shkworld.shktown.integration.ultimateshop.stock;

import cn.superiormc.ultimateshop.api.ShopHelper;
import cn.superiormc.ultimateshop.managers.ConfigManager;
import cn.superiormc.ultimateshop.objects.ObjectShop;
import cn.superiormc.ultimateshop.objects.buttons.ObjectItem;
import cn.superiormc.ultimateshop.utils.MathUtil;
import kr.shkworld.shktown.core.market.CommonPriceFormula;
import kr.shkworld.shktown.core.market.PriceSeries;
import kr.shkworld.shktown.persistence.market.PriceHistoryStorage;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * 재고 관리 상품의 공통 시세·재고를 주기적으로 기록한다. UltimateShop 값은 메인 스레드에서 읽고 DB와 계산은
 * 비동기로 한다. 실패해도 상점 거래와 거래 보호에는 영향을 주지 않는다.
 */
final class PriceRecorder {
    /** UltimateShop이 서버 거래 횟수를 비동기로 읽으므로 첫 기록은 늦춘다 (읽기 전에는 0회로 보인다). */
    private static final long FIRST_RECORD_DELAY_TICKS = 20L * 30;
    private static final Duration PURGE_PERIOD = Duration.ofDays(1);

    private final JavaPlugin plugin;
    private final PriceHistoryStorage storage;
    private final Duration interval;
    private final Duration retention;
    private final AtomicBoolean busy = new AtomicBoolean();
    /** 초기 로드 뒤에는 {@code busy}를 잡은 비동기 작업만 만진다. */
    private final Map<String, PriceSeries> series = new HashMap<>();
    private volatile Map<String, PriceSeries.View> views = Map.of();
    private long lastPurge;

    PriceRecorder(JavaPlugin plugin, PriceHistoryStorage storage, Duration interval, Duration retention) {
        this.plugin = plugin;
        this.storage = storage;
        this.interval = interval;
        this.retention = retention;
    }

    PriceSeries.View view(String shop, String product) {
        return views.get(key(shop, product));
    }

    void start() {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                storage.initialize();
                var now = System.currentTimeMillis();
                storage.load(now - memorySpan()).forEach(this::remember);
                publish(now);
                plugin.getServer().getScheduler().runTaskTimer(plugin, this::record,
                        FIRST_RECORD_DELAY_TICKS, interval.toSeconds() * 20);
                plugin.getLogger().info("상점 시세 이력 기록을 시작합니다 (주기 " + interval.toMinutes() + "분, 보관 "
                        + retention.toDays() + "일).");
            } catch (SQLException | IOException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "상점 시세 이력을 켜지 못했습니다. 상점 거래에는 영향이 없습니다.", e);
            }
        });
    }

    /** 메인 스레드. 이전 기록이 아직 저장 중이면 이번 주기는 건너뛴다. */
    private void record() {
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        List<PriceHistoryStorage.Row> rows;
        try {
            rows = collect(System.currentTimeMillis());
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> save(rows));
        } catch (RuntimeException | LinkageError e) {
            busy.set(false);
            plugin.getLogger().log(Level.WARNING, "상점 시세를 읽지 못해 이번 기록을 건너뜁니다.", e);
        }
    }

    private void save(List<PriceHistoryStorage.Row> rows) {
        try {
            var now = System.currentTimeMillis();
            if (!rows.isEmpty()) {
                storage.insert(rows);
                rows.forEach(this::remember);
            }
            publish(now);
            if (now - lastPurge >= PURGE_PERIOD.toMillis()) {
                storage.deleteBefore(now - retention.toMillis());
                lastPurge = now;
            }
        } catch (SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "상점 시세 이력을 저장하지 못했습니다 (다음 주기에 다시 시도).", e);
        } finally {
            busy.set(false);
        }
    }

    private List<PriceHistoryStorage.Row> collect(long now) {
        var rows = new ArrayList<PriceHistoryStorage.Row>();
        for (ObjectShop shop : ConfigManager.configManager.getShops()) {
            for (ObjectItem item : shop.getProductList()) {
                var stock = item.getItemConfig().getConfigurationSection("shk-stock");
                if (stock == null) {
                    continue;
                }
                var cache = ShopHelper.getServerUseTimesCache(item);
                var bought = cache.getBuyUseTimes();
                var sold = cache.getSellUseTimes();
                rows.add(new PriceHistoryStorage.Row(item.getShop(), item.getProduct(), new PriceSeries.Sample(now,
                        price(item, "buy-prices", bought, sold),
                        price(item, "sell-prices", bought, sold),
                        stock.getInt("initial") - (long) bought + sold)));
            }
        }
        return rows;
    }

    /** 다음 1개의 공통 가격. 계산할 수 없는 설정이면 {@code null} (재고만 기록한다). */
    private BigDecimal price(ObjectItem item, String key, int bought, int sold) {
        ConfigurationSection prices = item.getItemConfig().getConfigurationSection(key);
        if (prices == null || prices.getKeys(false).size() != 1) {
            return null;
        }
        var price = prices.getConfigurationSection(prices.getKeys(false).iterator().next());
        if (price == null || !CommonPriceFormula.supported(price.getKeys(false))) {
            return null;
        }
        var amount = evaluate(price.getString("amount"), bought, sold);
        if (amount == null) {
            return null;
        }
        var min = evaluate(price.getString("min-amount"), bought, sold);
        var max = evaluate(price.getString("max-amount"), bought, sold);
        if (min == null && price.contains("min-amount") || max == null && price.contains("max-amount")) {
            return null;
        }
        var value = CommonPriceFormula.clamp(amount, min, max);
        return ConfigManager.configManager.getBoolean("math.static-scale")
                ? MathUtil.applyConfiguredScale(value) : value;
    }

    private static BigDecimal evaluate(String formula, int bought, int sold) {
        if (formula == null) {
            return null;
        }
        return CommonPriceFormula.substitute(formula, bought, sold)
                .flatMap(MathUtil::tryCalculate)
                .orElse(null);
    }

    private void remember(PriceHistoryStorage.Row row) {
        series.computeIfAbsent(key(row.shopId(), row.productId()), unused -> new PriceSeries()).add(row.sample());
    }

    private void publish(long now) {
        var next = new HashMap<String, PriceSeries.View>();
        series.forEach((key, value) -> {
            value.prune(now - memorySpan());
            next.put(key, value.view(now, interval));
        });
        views = Map.copyOf(next);
    }

    /** 가장 긴 그래프(30일)와 보관 기간 중 짧은 쪽만 메모리에 둔다. */
    private long memorySpan() {
        return Math.min(retention.toMillis(), PriceSeries.Window.MONTH.length().toMillis() + interval.toMillis());
    }

    private static String key(String shop, String product) {
        return shop + '\n' + product;
    }
}
