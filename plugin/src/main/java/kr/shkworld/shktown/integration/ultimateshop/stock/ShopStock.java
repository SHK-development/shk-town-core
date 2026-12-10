package kr.shkworld.shktown.integration.ultimateshop.stock;

import cn.superiormc.ultimateshop.api.ItemFinishTransactionEvent;
import cn.superiormc.ultimateshop.managers.CacheManager;
import cn.superiormc.ultimateshop.objects.buttons.ObjectItem;
import cn.superiormc.ultimateshop.objects.caches.ObjectUseTimesCache;
import kr.shkworld.shktown.integration.placeholder.ShopPlaceholders;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 재고 상점(`shk-stock` 상품)의 상한 처리와 화면용 명령·placeholder. 구 SHKShopStock 플러그인을 옮긴 것이다.
 *
 * <p>UltimateShop 버전 확인은 상점 보호({@code MarketProtection})가 이미 했으므로 보호가 켜진 경우에만 호출한다.
 */
public final class ShopStock implements Listener {

    private static final String LEGACY_PLUGIN = "SHKShopStock";

    private final JavaPlugin plugin;

    public ShopStock(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** @return 구 플러그인과 겹쳐 아무것도 켜지 않았으면 {@code false} */
    public boolean enable() {
        if (plugin.getServer().getPluginManager().getPlugin(LEGACY_PLUGIN) instanceof JavaPlugin legacy) {
            plugin.getLogger().severe(LEGACY_PLUGIN + " 플러그인이 함께 설치되어 있어 SHKTown의 재고 상점 기능을 켜지 않습니다. "
                    + "구 JAR(shk-town-shop-stock)을 제거한 뒤 서버를 다시 시작해야 합니다.");
            forwardCommand(legacy, "shkshopqty");
            forwardCommand(legacy, "shkshoptrade");
            return false;
        }

        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTask(plugin, this::normalizeLoadedStocks);

        SelectedQuantities quantities = new SelectedQuantities();
        plugin.getCommand("shkshopqty").setExecutor(quantities);

        if (plugin.getServer().getPluginManager().getPlugin("PlaceholderAPI") != null) {
            TradeResults results = new TradeResults();
            ShopPlaceholders placeholders = new ShopPlaceholders(quantities, results);
            placeholders.register();
            plugin.getCommand("shkshoptrade").setExecutor(new TradeCommand(placeholders, results));
        }

        plugin.getLogger().info("UltimateShop 재고 상한 처리를 활성화했습니다.");
        return true;
    }

    /** 같은 이름의 명령이 이 플러그인에 잡혀도 화면이 부르는 구 플러그인 명령이 계속 동작하게 넘긴다. */
    private void forwardCommand(JavaPlugin legacy, String name) {
        var own = plugin.getCommand(name);
        own.setExecutor((sender, command, label, args) -> {
            var target = legacy.getCommand(name);
            return target == null || target.execute(sender, label, args);
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onTransactionFinished(ItemFinishTransactionEvent event) {
        ObjectItem item = event.getItem();

        ObjectUseTimesCache cache = CacheManager.cacheManager.serverCache.getUseTimesCache(item);

        capStock(item, cache);
    }

    private void normalizeLoadedStocks() {
        CacheManager.cacheManager.serverCache.getUseTimesCache().forEach(this::capStock);
    }

    private void capStock(ObjectItem item, ObjectUseTimesCache cache) {
        ConfigurationSection stock = item.getItemConfig().getConfigurationSection("shk-stock");

        if (stock == null) {
            return;
        }

        if (!stock.isInt("max") || !stock.isInt("initial")) {
            plugin.getLogger().severe(item.getShop() + "/" + item.getProduct() + ": shk-stock.max와 initial은 정수로 설정해야 합니다.");
            return;
        }

        int maximum = stock.getInt("max");
        int initial = stock.getInt("initial");

        if (maximum < 1 || initial < 0 || initial > maximum) {
            plugin.getLogger().severe(item.getShop() + "/" + item.getProduct() + ": 재고 설정이 잘못되었습니다. 0 <= initial <= max, max >= 1이어야 합니다.");
            return;
        }

        long bought = cache.getBuyUseTimes();
        long sold = cache.getSellUseTimes();

        long allowedSold = bought + maximum - initial;

        if (sold > allowedSold) {
            cache.setSellUseTimes(Math.toIntExact(allowedSold), true, true);
        }
    }
}
