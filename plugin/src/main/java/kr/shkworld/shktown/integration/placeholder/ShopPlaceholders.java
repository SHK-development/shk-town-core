package kr.shkworld.shktown.integration.placeholder;

import cn.superiormc.ultimateshop.api.ShopHelper;
import cn.superiormc.ultimateshop.managers.CacheManager;
import cn.superiormc.ultimateshop.managers.ConfigManager;
import cn.superiormc.ultimateshop.methods.Product.SellProductMethod;
import cn.superiormc.ultimateshop.methods.ProductTradeStatus;
import cn.superiormc.ultimateshop.objects.ObjectShop;
import cn.superiormc.ultimateshop.objects.buttons.ObjectItem;
import cn.superiormc.ultimateshop.objects.items.GiveResult;
import cn.superiormc.ultimateshop.objects.items.ItemStorage;
import cn.superiormc.ultimateshop.objects.items.TakeResult;
import cn.superiormc.ultimateshop.objects.items.ThingType;
import kr.shkworld.shktown.core.market.PriceSeries;
import kr.shkworld.shktown.integration.ultimateshop.stock.SelectedQuantities;
import kr.shkworld.shktown.integration.ultimateshop.stock.TradeResults;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;

/**
 * 상점 화면(Glyphwork)에서 쓰는 읽기 전용 placeholder. 거래는 하지 않는다.
 *
 * <p>형식: {@code %shkshop_<종류>_<상점>_<상품>%}. 상점 ID에는 '_'가 있어도 된다.
 * 시세 이력 종류({@code change-*}, {@code trend-*}, {@code hist-*})는 {@link PriceSeries#text}를 따른다.
 * {@code sellallamount}·{@code sellalltotal}은 선택 수량과 무관하게 지금 '모두 판매'가 팔 수량과 그 견적이다.
 *
 * <p>{@code blocked}는 거래 취소 리스너와 같은 판정({@code UltimateShopGuard#accepting})이다. {@code canbuy}·
 * {@code cansell}은 재고·보유량만 보므로 화면은 {@code blocked}가 {@code no}일 때만 거래 버튼을 활성으로 보여야 한다.
 * 상점 보호가 비정상이면 이 확장 자체가 등록되지 않아 원문이 그대로 남는다.
 */
public final class ShopPlaceholders extends PlaceholderExpansion {

    private static final String UNKNOWN = "-";

    private final SelectedQuantities quantities;

    private final TradeResults results;

    private final BiFunction<String, String, PriceSeries.View> history;

    public ShopPlaceholders(SelectedQuantities quantities, TradeResults results,
                            BiFunction<String, String, PriceSeries.View> history,
                            BooleanSupplier tradable) {
        this.tradable = tradable;
        this.quantities = quantities;
        this.results = results;
        this.history = history;
    }

    private final BooleanSupplier tradable;

    @Override
    public String getIdentifier() {
        return "shkshop";
    }

    @Override
    public String getAuthor() {
        return "SHK TOWN";
    }

    @Override
    public String getVersion() {
        return "1.0";
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onPlaceholderRequest(Player player, String params) {
        if (player == null) {
            return UNKNOWN;
        }

        if (params.equals("qty")) {
            return String.valueOf(quantities.get(player.getUniqueId()));
        }

        if (params.startsWith("result_")) {
            return result(results.get(player.getUniqueId()), params.substring("result_".length()));
        }

        int kindEnd = params.indexOf('_');
        int itemStart = params.lastIndexOf('_');

        if (kindEnd < 0 || itemStart <= kindEnd) {
            return null;
        }

        String kind = params.substring(0, kindEnd);
        String shop = params.substring(kindEnd + 1, itemStart);
        String product = params.substring(itemStart + 1);

        ObjectItem item = ShopHelper.getItemFromID(shop, product);

        if (item == null) {
            return UNKNOWN;
        }

        // 가격 계산은 사용 횟수 캐시를 읽기만 한다. 먼저 불러오지 않으면 0회로 보고 기본가를 낸다.
        ShopHelper.getServerUseTimesCache(item);
        ShopHelper.getPlayerUseTimesCache(item, player);

        return switch (kind) {
            case "stock" -> stock(item);
            // 쉼표 없는 숫자 (화면 계산·비교용). 재고 관리 상품이 아니면 UNKNOWN.
            case "stockraw" -> stockAmount(item) == null ? UNKNOWN : String.valueOf(stockAmount(item));
            case "owned" -> String.valueOf(owned(player, item));
            case "buy" -> buyTotal(player, item, 1);
            case "sell" -> sellTotal(player, item, 1);
            case "buytotal" -> buyTotal(player, item, quantities.get(player.getUniqueId()));
            case "selltotal" -> sellTotal(player, item, quantities.get(player.getUniqueId()));
            // 버튼 상태는 실행 검증과 같아야 한다: 선택 수량(없으면 1)만큼 재고·보유량이 있어야 yes (실플레이 QA: 10개 보유에 30개 판매).
            case "canbuy" -> stockAmount(item) == null || stockAmount(item) >= selected(player) ? "yes" : "no";
            case "cansell" -> owned(player, item) >= selected(player) ? "yes" : "no";
            case "blocked" -> tradable.getAsBoolean() ? "no" : "yes";
            case "sellallamount" -> String.valueOf(sellAllAmount(player, shop, product));
            case "sellalltotal" -> sellTotal(player, item, sellAllAmount(player, shop, product));
            default -> PriceSeries.text(history.apply(shop, product), kind);
        };
    }

    private static String result(TradeResults.Result result, String field) {
        return switch (field) {
            case "state" -> result.state();
            case "amount" -> format(BigDecimal.valueOf(result.amount()));
            case "money" -> format(result.money()) + "원";
            default -> null;
        };
    }

    private int selected(Player player) {
        return Math.max(1, quantities.get(player.getUniqueId()));
    }

    /** 재고 관리 상품만 값이 있다. 재고 = initial - 누적 구매 + 누적 판매. */
    private String stock(ObjectItem item) {
        Long amount = stockAmount(item);

        return amount == null ? UNKNOWN : format(BigDecimal.valueOf(amount));
    }

    private Long stockAmount(ObjectItem item) {
        ConfigurationSection stock = item.getItemConfig().getConfigurationSection("shk-stock");

        if (stock == null) {
            return null;
        }

        var cache = ShopHelper.getServerUseTimesCache(item);
        return stock.getInt("initial") - (long) cache.getBuyUseTimes() + cache.getSellUseTimes();
    }

    /** 합계를 따로 계산하지 않고 거래와 같은 UltimateShop 가격 계산을 사용한다. */
    private String buyTotal(Player player, ObjectItem item, int amount) {
        if (amount < 1) {
            return "0원";
        }

        TakeResult result = item.getBuyPrice().take(
                ItemStorage.of(player.getInventory()),
                player,
                ShopHelper.getBuyUseTimes(item, player),
                amount,
                false);

        // 교환 상품(돈 + 재료, 예: 고기 조리)은 돈만 합친다. 재료 수량을 원으로 더하면 안 된다.
        var money = result.getResultMap().entrySet().stream()
                .filter(entry -> entry.getKey().type == ThingType.HOOK_ECONOMY || entry.getKey().type == ThingType.VANILLA_ECONOMY)
                .map(Map.Entry::getValue)
                .toList();
        return result.getResultMap().isEmpty() ? UNKNOWN : format(money.stream().reduce(BigDecimal.ZERO, BigDecimal::add)) + "원";
    }

    private String sellTotal(Player player, ObjectItem item, int amount) {
        if (amount < 1) {
            return "0원";
        }

        GiveResult result = item.getSellPrice().give(player, ShopHelper.getSellUseTimes(item, player), amount);

        return money(result.getResultMap().values());
    }

    /**
     * 거래 명령의 '모두 판매'는 보유량 전부를 한 번에 팔거나 한 개도 팔지 않는다. 그 판정을 UltimateShop의 판매 메서드를
     * 검사 전용(둘째 인자 {@code true}: 상품을 가져가지 않고, 대금·거래 이벤트 없음)으로 불러 그대로 따른다.
     * 거래 이벤트에서 막는 Core 상점 보호는 {@code tradable}로 확인한다.
     */
    private int sellAllAmount(Player player, String shop, String product) {
        ObjectShop objectShop = ConfigManager.configManager.getShop(shop);
        ObjectItem item = objectShop == null ? null : objectShop.getProductNotHidden(player, product);

        if (item == null || !tradable.getAsBoolean()) {
            return 0;
        }

        int quantity = owned(player, item);
        var playerCache = CacheManager.cacheManager.getObjectCache(player);
        var serverCache = CacheManager.cacheManager.serverCache;

        // 불러오는 중인 캐시로 검사하면 UltimateShop이 플레이어에게 오류 문구를 보낸다.
        if (quantity < 1 || playerCache == null || playerCache.canNotModify()
                || serverCache == null || serverCache.canNotModify()) {
            return 0;
        }

        ProductTradeStatus status = SellProductMethod.startSell(ItemStorage.of(player.getInventory()), item, player,
                false, true, false, false, quantity, 1.0);

        return status != null && status.getStatus() == ProductTradeStatus.Status.DONE ? quantity : 0;
    }

    public int owned(Player player, ObjectItem item) {
        int total = 0;

        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) {
                continue;
            }

            ItemStack[] probe = {stack.clone()};

            TakeResult match = item.getReward().take(ItemStorage.of(probe), player, 1, 1, false);

            if (!match.empty && match.getResultBoolean()) {
                total += stack.getAmount();
            }
        }

        return total;
    }

    private static String money(Collection<BigDecimal> values) {
        if (values.isEmpty()) {
            return UNKNOWN;
        }

        return format(values.stream().reduce(BigDecimal.ZERO, BigDecimal::add)) + "원";
    }

    private static String format(BigDecimal value) {
        DecimalFormat format = new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(Locale.US));
        format.setRoundingMode(RoundingMode.DOWN);
        return format.format(value);
    }
}
