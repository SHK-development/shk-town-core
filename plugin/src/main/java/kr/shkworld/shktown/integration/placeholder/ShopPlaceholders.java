package kr.shkworld.shktown.integration.placeholder;

import cn.superiormc.ultimateshop.api.ShopHelper;
import cn.superiormc.ultimateshop.managers.CacheManager;
import cn.superiormc.ultimateshop.managers.ConfigManager;
import cn.superiormc.ultimateshop.methods.Product.BuyProductMethod;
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
 * <p>{@code blocked}는 거래 취소 리스너와 같은 판정({@code UltimateShopGuard#accepting})이다. {@code canbuy}는
 * 선택 수량·재고·잔액·한도·가방 공간({@code buyblock}이 그 이유, 목록 화면용 {@code buyblock1}은 수량 1 기준·2초 캐시),
 * {@code cansell}은 보유량만 보고 둘 다 시장 차단은 보지 않으므로
 * 화면은 {@code blocked}가 {@code no}일 때만 거래 버튼을 활성으로 보여야 한다.
 * 상점 보호가 비정상이면 이 확장 자체가 등록되지 않아 원문이 그대로 남는다.
 */
public final class ShopPlaceholders extends PlaceholderExpansion {

    private static final String UNKNOWN = "-";

    private final SelectedQuantities quantities;

    private final TradeResults results;

    private final BiFunction<String, String, PriceSeries.View> history;

    public ShopPlaceholders(SelectedQuantities quantities, TradeResults results,
                            BiFunction<String, String, PriceSeries.View> history,
                            BooleanSupplier tradable, java.util.function.IntSupplier refillMinutes) {
        this.tradable = tradable;
        this.refillMinutes = refillMinutes;
        this.quantities = quantities;
        this.results = results;
        this.history = history;
    }

    private final BooleanSupplier tradable;
    /** 편의점 재고 충전 주기(분, config.yml store.refill-minutes에 time.yml 배율을 곱한 값). 메뉴 안내 문구가 같은 값을 쓰게 한다 (UI/UX). */
    private final java.util.function.IntSupplier refillMinutes;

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
        if (params.equals("refill_minutes")) {
            return String.valueOf(refillMinutes.getAsInt());
        }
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
            // 버튼 상태는 실행 검증과 같아야 한다 (실플레이 QA: 10개 보유에 30개 판매, 독립 QA: 잔액 0원에 구매 버튼 활성).
            case "canbuy" -> buyBlock(player, item).equals("none") ? "yes" : "no";
            case "buyblock" -> buyBlock(player, item);
            // 목록·카드 표지용: 선택 수량과 무관하게 1개 기준, 2초 캐시 (UI 요청 2026-12-16, 카드 여러 장 × 매 틱 갱신)
            case "buyblock1" -> buyBlockForOne(player, shop, product, item);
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

    /**
     * 선택 수량으로 지금 구매하면 막히는 첫 이유. 화면용 판정이며 실제 거래는 {@code shkshoptrade}가 다시 검증한다.
     * <ul>
     *   <li>{@code quantity}: 선택 수량 없음 (거래 명령도 수량 0을 거부한다)</li>
     *   <li>{@code stock}: Core 재고 관리 상품의 재고 &lt; 선택 수량</li>
     *   <li>{@code money}: 잔액 부족, {@code cost}: 재료가 드는 교환 상품의 대금·재료 부족</li>
     *   <li>{@code limit}: UltimateShop 구매 조건·개인/서버 구매 한도</li>
     *   <li>{@code space}: 가방에 받을 자리가 없음</li>
     *   <li>{@code error}: 상품·캐시를 아직 읽을 수 없음</li>
     *   <li>{@code none}: 막는 조건 없음</li>
     * </ul>
     * 잔액·한도·조건은 UltimateShop 구매 메서드를 검사 전용(test, 결제·지급·거래 이벤트·안내 문구 없음)으로 불러 그대로 따른다.
     * 검사 전용 모드는 가방 공간을 보지 않으므로 공간은 같은 지급 계산({@code playerCanGive})으로 따로 본다.
     * 시장 차단은 {@code blocked}가 따로 알린다.
     */
    String buyBlock(Player player, ObjectItem item) {
        return buyBlock(player, item, quantities.get(player.getUniqueId()));
    }

    /** {@code buyblock1} 캐시 유지 시간. 실제 거래는 {@code shkshoptrade}가 다시 검증하므로 표지가 잠깐 늦어도 안전하다. */
    static final long ONE_TTL_MILLIS = 2_000;

    /**
     * 캐시 항목. 값과 함께 계산 당시의 잔액·Core 재고·마지막 거래 결과(객체 자체)를 둔다. 셋 중 하나라도 바뀌면 2초가 지나지
     * 않았어도 다시 계산한다 (UI 요청 2026-12-16: 거래·잔액·재고 변동 즉시 반영). 다른 플러그인의 입출금도 잔액 비교로 잡는다.
     */
    private record Cached(String value, long expiresAt, double balance, Long stock, TradeResults.Result trade, long bag) {}

    private final java.util.Map<String, Cached> oneCache = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 수량 1 기준 {@link #buyBlock(Player, ObjectItem, int)} (값 집합 같음, quantity는 나오지 않음). 키는 (플레이어, 상점, 상품).
     * 잔액·재고·거래 결과·가방 상태가 그대로이면 2초 동안 같은 값을 쓴다. 그 밖의 조건(구매 조건)은 최대 2초 늦을 수 있고,
     * 실제 거래는 {@code shkshoptrade}가 다시 검증한다.
     */
    String buyBlockForOne(Player player, String shop, String product, ObjectItem item) {
        long now = System.currentTimeMillis();
        String key = player.getUniqueId() + "|" + shop + "|" + product;
        double balance = balance(player);
        Long stock = stockAmount(item);
        var trade = results.get(player.getUniqueId());
        long bag = BagState.of(player.getInventory().getStorageContents());
        var cached = oneCache.get(key);
        if (cached != null && cached.expiresAt() > now && cached.balance() == balance
                && java.util.Objects.equals(cached.stock(), stock) && cached.trade() == trade && cached.bag() == bag) {
            return cached.value();
        }
        String value = buyBlock(player, item, 1);
        if (oneCache.size() > 4_096) {
            oneCache.values().removeIf(entry -> entry.expiresAt() <= now); // 나간 플레이어 등 만료 항목 정리
        }
        // error(캐시 로딩 중)는 다음 호출에서 바로 다시 본다
        if (!value.equals("error")) {
            oneCache.put(key, new Cached(value, now + ONE_TTL_MILLIS, balance, stock, trade, bag));
        } else {
            oneCache.remove(key);
        }
        return value;
    }

    /** Vault 잔액. 경제 플러그인이 없으면 NaN (NaN끼리는 같지 않아 캐시를 쓰지 않는다). */
    private static double balance(Player player) {
        var registration = org.bukkit.Bukkit.getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
        return registration == null ? Double.NaN : registration.getProvider().getBalance(player);
    }

    String buyBlock(Player player, ObjectItem item, int quantity) {
        if (quantity < 1) {
            return "quantity";
        }

        Long stock = stockAmount(item);

        if (stock != null && stock < quantity) {
            return "stock";
        }

        var playerCache = CacheManager.cacheManager.getObjectCache(player);
        var serverCache = CacheManager.cacheManager.serverCache;

        // 불러오는 중인 캐시로 검사하면 UltimateShop이 플레이어에게 오류 문구를 보낸다.
        if (playerCache == null || playerCache.canNotModify() || serverCache == null || serverCache.canNotModify()) {
            return "error";
        }

        ProductTradeStatus status = BuyProductMethod.startBuy(ItemStorage.of(player.getInventory()), item, player,
                false, true, quantity);

        if (status == null) {
            return "error";
        }

        switch (status.getStatus()) {
            case DONE -> { }
            case NOT_ENOUGH -> {
                return shortage(player, item, quantity, status.getTakeResult());
            }
            case PERMISSION, PLAYER_MAX, SERVER_MAX, REQUIRE_CONDITION_NOT_MEET -> {
                return "limit";
            }
            default -> {
                return "error";
            }
        }

        GiveResult reward = item.getReward().give(player, ShopHelper.getBuyUseTimes(item, player), quantity);

        for (var entry : reward.getResultMap().entrySet()) {
            if (!entry.getKey().playerCanGive(player, entry.getValue().doubleValue()).isCanGive()) {
                return "space";
            }
        }

        return "none";
    }

    /**
     * 무엇이 모자란가: 가격 항목마다 직접 확인한다 (돈 = 보유 금액, 재료 = 보유 개수). 돈이 모자라면 money, 돈은 되는데 재료가
     * 모자라면 cost. UltimateShop 결과 맵의 항목 종류로 가르면 돈 + 재료(price-mode ALL) 상품에서 돈이 충분해도 money가 나왔다
     * (UI/UX·QA L4-5 고기 조리, 2026-12-16). 항목별로 판단하지 못하면 예전 방식(결과 맵)으로 가른다.
     */
    private static String shortage(Player player, ObjectItem item, int quantity, TakeResult result) {
        boolean money = false;
        boolean cost = false;
        try {
            var storage = ItemStorage.of(player.getInventory());
            var amounts = item.getBuyPrice().getAmount(player, ShopHelper.getBuyUseTimes(item, player), quantity);
            for (var entry : amounts.entrySet()) {
                var price = entry.getKey();
                if (price.empty || price.playerHasEnough(storage, player, false, entry.getValue().doubleValue())) {
                    continue;
                }
                if (isMoney(price.type)) {
                    money = true;
                } else {
                    cost = true;
                }
            }
        } catch (RuntimeException error) {
            return onlyMoney(result) ? "money" : "cost";
        }
        if (money) {
            return "money";
        }
        if (cost) {
            return "cost";
        }
        return onlyMoney(result) ? "money" : "cost";
    }

    private static boolean isMoney(ThingType type) {
        return type == ThingType.HOOK_ECONOMY || type == ThingType.VANILLA_ECONOMY;
    }

    private static boolean onlyMoney(TakeResult price) {
        return price == null || price.getResultMap().keySet().stream()
                .allMatch(thing -> thing.type == ThingType.HOOK_ECONOMY || thing.type == ThingType.VANILLA_ECONOMY);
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
