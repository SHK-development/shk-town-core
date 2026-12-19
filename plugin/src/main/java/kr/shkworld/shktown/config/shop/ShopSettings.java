package kr.shkworld.shktown.config.shop;

import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.shop.ShopCatalog;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 기관 업무용 물품 상점 설정: config.yml {@code cityhall.shop} (시청 CITYHALL-REQ-013·014·018·019), medical.yml
 * {@code store} (119 MEDICAL-REQ-013·016). 잘못된 값은 IllegalArgumentException으로 거절한다 (상점만 끄고 서버는 계속 켠다).
 *
 * @param agency         지출·창고를 쓰는 공무직 기관 (공금 계정은 그 기관의 {@code duty.fund})
 * @param orderers       주문할 수 있는 직급 코드 ([임시]: 기획서가 주문자를 정하지 않음)
 * @param confirmSeconds 주문 확인을 기다리는 시간
 * @param takeAmount     창고에서 Shift+클릭으로 꺼내는 수량
 * @param icons          창고 화면의 아이템 ID별 대체 바닐라 아이콘 (CraftEngine 아이템 모델이 없을 때만 쓴다)
 * @param allowReturn    창고에 등록된 물품을 본인 인벤토리에서 창고로 돌려넣을 수 있는가 (119는 켬, 시청은 끔)
 */
public record ShopSettings(boolean enabled, String agency, Set<String> orderers, int confirmSeconds,
                           int takeAmount, ShopCatalog catalog, Map<String, String> icons, boolean allowReturn) {
    public static final String DEFAULT_ICON = "PAPER";

    public ShopSettings {
        orderers = Set.copyOf(orderers);
        icons = Map.copyOf(icons);
    }

    /** 창고 화면(6줄)에 올릴 수 있는 아이템 종류의 최대. */
    public static final int MAX_ITEMS = 54;

    /**
     * 공무직 설정과 맞지 않는 곳. 비어 있지 않으면 상점을 켜지 않는다: 지출 기관과 공금 계정이 있어야 하고, 주문자 직급이 그 기관에 있어야
     * 하며, 상품 아이템은 모두 퇴근 회수 목록({@code off-duty-items})과 본인 인벤토리 전용({@code own-inventory-only})에 있어야 한다
     * (그렇지 않으면 업무 물품이 퇴근 뒤에 남거나 거래·보관될 수 있다).
     */
    public List<String> problems(CivilRules rules) {
        var problems = new ArrayList<String>();
        var found = rules.agency(agency);
        if (found.isEmpty() || found.get().duty().isEmpty()) {
            problems.add("공무직 기관이 없거나 근무 체계가 없습니다: " + agency);
            return problems;
        }
        var duty = found.get().duty().get();
        for (var code : orderers) {
            if (found.get().ranks().stream().noneMatch(rank -> rank.code().equals(code))) {
                problems.add("주문자 직급이 " + agency + "에 없습니다: " + code);
            }
        }
        if (!duty.ownInventoryOnly()) {
            problems.add(agency + " duty.own-inventory-only가 꺼져 있어 물품이 거래·보관될 수 있습니다");
        }
        for (var item : catalog.missingFrom(duty.offDutyItems())) {
            problems.add(agency + " duty.off-duty-items에 상점 아이템이 없습니다: " + item);
        }
        if (catalog.itemIds().size() > MAX_ITEMS) {
            problems.add("상점 아이템 종류가 " + MAX_ITEMS + "개를 넘습니다: " + catalog.itemIds().size());
        }
        return problems;
    }

    /** 시청 상점 ({@code cityhall.shop}). */
    public static ShopSettings parse(ConfigurationSection shop) {
        return parse(shop, "cityhall");
    }

    /** @param defaultAgency {@code agency}가 없을 때 쓰는 기관 (시청 {@code cityhall}, 119 {@code medical}) */
    public static ShopSettings parse(ConfigurationSection shop, String defaultAgency) {
        if (shop == null) {
            throw new IllegalArgumentException("상점 설정이 없습니다");
        }
        var agency = shop.getString("agency", defaultAgency);
        if (agency.isBlank()) {
            throw new IllegalArgumentException("상점 agency가 비었습니다");
        }
        int confirm = shop.getInt("confirm-seconds", 30);
        int take = shop.getInt("take-amount", 16);
        if (confirm < 1 || take < 1 || take > 64) {
            throw new IllegalArgumentException("확인 대기 시간은 1초 이상, 꺼내기 수량은 1~64여야 합니다");
        }
        var products = shop.getConfigurationSection("products");
        if (products == null || products.getKeys(false).isEmpty()) {
            throw new IllegalArgumentException("상점 products가 비었습니다");
        }
        var singles = new ArrayList<ShopCatalog.Product>();
        var icons = new LinkedHashMap<String, String>();
        for (var key : products.getKeys(false)) {
            var node = products.getConfigurationSection(key);
            if (node == null) {
                throw new IllegalArgumentException("상품 " + key + " 설정이 올바르지 않습니다");
            }
            var item = node.getString("item", "");
            if (!item.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
                throw new IllegalArgumentException("상품 " + key + "의 item이 CraftEngine ID가 아닙니다: " + item);
            }
            singles.add(new ShopCatalog.Product(key, node.getString("name", key), node.getLong("price", 0),
                    List.of(new ShopCatalog.Part(item, 1))));
            icons.put(item, node.getString("icon", DEFAULT_ICON));
        }
        var bundles = new ArrayList<ShopCatalog.BundleDef>();
        var bundleNode = shop.getConfigurationSection("bundles");
        if (bundleNode != null) {
            for (var key : bundleNode.getKeys(false)) {
                var node = bundleNode.getConfigurationSection(key);
                if (node == null) {
                    throw new IllegalArgumentException("묶음 " + key + " 설정이 올바르지 않습니다");
                }
                bundles.add(new ShopCatalog.BundleDef(key, node.getString("name", key), node.getStringList("items")));
            }
        }
        var catalog = ShopCatalog.of(singles, bundles, shop.getInt("max-quantity", 100));
        return new ShopSettings(shop.getBoolean("enabled", false), agency,
                new LinkedHashSet<>(shop.getStringList("orderers")), confirm, take, catalog, icons,
                shop.getBoolean("allow-return", false));
    }
}
