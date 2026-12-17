package kr.shkworld.shktown.core.shop;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 기관 업무용 물품 상점의 상품 목록과 주문 금액 계산 (시청 CITYHALL-REQ-013·014, 119 MEDICAL-REQ-013·016). 시청과 119가 같이
 * 쓴다. 상품은 단품(아이템 하나, 단가)과 묶음(단품 여러 개, 가격은 단품 가격의 합)이다. 묶음 가격을 따로 적지 않으므로 단품
 * 가격을 바꾸면 묶음도 따라간다 (시청복·근무복 4부위 = 세트).
 *
 * <p>값 타입만 쓰는 순수 클래스다. 설정 읽기·DB·플레이어 상호작용은 플러그인 쪽이 맡는다.
 */
public final class ShopCatalog {
    /** 주문 한 번에 받는 상품 하나의 아이템 한 종류와 개수. */
    public record Part(String itemId, int count) {
        public Part {
            Objects.requireNonNull(itemId, "itemId");
            if (itemId.isBlank() || count < 1) {
                throw new IllegalArgumentException("아이템과 개수가 올바르지 않습니다: " + itemId + " x" + count);
            }
        }
    }

    /** 상품 하나. {@code name}은 표시 이름, {@code price}는 1개(묶음이면 1세트)의 가격, {@code parts}는 그때 입고되는 아이템이다. */
    public record Product(String key, String name, long price, List<Part> parts) {
        public Product {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(name, "name");
            if (key.isBlank() || price < 1 || parts.isEmpty()) {
                throw new IllegalArgumentException("상품 설정이 올바르지 않습니다: " + key);
            }
            parts = List.copyOf(parts);
        }
    }

    /** 묶음 정의: 묶음 이름과 그 안의 단품 키. */
    public record BundleDef(String key, String name, List<String> members) {}

    /** 주문 계산 결과: {@code lines}는 아이템별 입고 수량(같은 아이템은 합침), {@code total}은 지출 총액. */
    public record Quote(String key, int quantity, List<Part> lines, long total) {}

    public sealed interface Result {
        record Quoted(Quote quote) implements Result {}

        record UnknownProduct(String key) implements Result {}

        /** 수량이 1 미만이거나 한 번에 받는 최대를 넘었다. */
        record BadQuantity(int max) implements Result {}
    }

    private final Map<String, Product> products;
    private final List<Product> singles;
    private final int maxQuantity;

    private ShopCatalog(Map<String, Product> products, List<Product> singles, int maxQuantity) {
        this.products = products;
        this.singles = singles;
        this.maxQuantity = maxQuantity;
    }

    /**
     * @param singles   단품 (키, 단가, 아이템 ID). 키는 중복될 수 없다
     * @param bundles   묶음 (단품 키 목록)
     * @param maxQuantity 한 번에 주문할 수 있는 최대 수량 (오타로 큰 금액이 나가지 않게 한다)
     * @throws IllegalArgumentException 키 중복, 없는 단품 참조, 가격·수량 오류
     */
    public static ShopCatalog of(Collection<Product> singles, Collection<BundleDef> bundles, int maxQuantity) {
        if (maxQuantity < 1) {
            throw new IllegalArgumentException("최대 주문 수량은 1 이상이어야 합니다: " + maxQuantity);
        }
        var all = new LinkedHashMap<String, Product>();
        for (var single : singles) {
            if (all.put(single.key(), single) != null) {
                throw new IllegalArgumentException("상품 이름이 겹칩니다: " + single.key());
            }
        }
        var singleKeys = Set.copyOf(all.keySet());
        for (var bundle : bundles) {
            if (bundle.members().isEmpty()) {
                throw new IllegalArgumentException("묶음에 상품이 없습니다: " + bundle.key());
            }
            long price = 0;
            var parts = new ArrayList<Part>();
            for (var member : bundle.members()) {
                var single = singleKeys.contains(member) ? all.get(member) : null;
                if (single == null) {
                    throw new IllegalArgumentException("묶음 " + bundle.key() + "의 단품이 없습니다: " + member);
                }
                price = Math.addExact(price, single.price());
                parts.addAll(single.parts());
            }
            var merged = new Product(bundle.key(), bundle.name(), price, merge(parts));
            if (all.put(merged.key(), merged) != null) {
                throw new IllegalArgumentException("상품 이름이 겹칩니다: " + bundle.key());
            }
        }
        return new ShopCatalog(java.util.Collections.unmodifiableMap(all), List.copyOf(singles), maxQuantity);
    }

    private static List<Part> merge(List<Part> parts) {
        var counts = new LinkedHashMap<String, Integer>();
        for (var part : parts) {
            counts.merge(part.itemId(), part.count(), Math::addExact);
        }
        return counts.entrySet().stream().map(e -> new Part(e.getKey(), e.getValue())).toList();
    }

    /** 상품 목록 (설정 순서). */
    public List<Product> products() {
        return List.copyOf(products.values());
    }

    /** 단품만 (창고 칸 순서). */
    public List<Product> singles() {
        return singles;
    }

    public int maxQuantity() {
        return maxQuantity;
    }

    /** 이 목록의 모든 아이템 ID (창고 칸·퇴근 회수 점검용). 단품 순서. */
    public Set<String> itemIds() {
        var ids = new java.util.LinkedHashSet<String>();
        singles.forEach(product -> product.parts().forEach(part -> ids.add(part.itemId())));
        return ids;
    }

    /** {@code itemIds} 중 {@code covered}에 없는 것 (퇴근 회수 목록에 빠진 물품을 설정 읽을 때 알리는 데 쓴다). */
    public List<String> missingFrom(Collection<String> covered) {
        return itemIds().stream().filter(id -> !covered.contains(id)).toList();
    }

    /** 이 상점이 파는(창고에 등록된) 아이템인가. 119 창고의 반환은 이 아이템만 받는다. */
    public boolean sells(String itemId) {
        return itemId != null && itemIds().contains(itemId);
    }

    public java.util.Optional<Product> find(String key) {
        return java.util.Optional.ofNullable(products.get(key));
    }

    public Result quote(String key, int quantity) {
        var product = products.get(key);
        if (product == null) {
            return new Result.UnknownProduct(key);
        }
        if (quantity < 1 || quantity > maxQuantity) {
            return new Result.BadQuantity(maxQuantity);
        }
        var lines = product.parts().stream().map(part -> new Part(part.itemId(), Math.multiplyExact(part.count(), quantity)))
                .toList();
        return new Result.Quoted(new Quote(key, quantity, lines, Math.multiplyExact(product.price(), (long) quantity)));
    }

    /**
     * 주문할 수 있는 사람인가: 상점 기관의 근무자(출근 또는 기관장)이고 직급이 {@code orderers}에 있다.
     * 직급은 civil-service.yml의 직급 코드다 (예: mayor, chief).
     */
    public static boolean mayOrder(String agency, boolean working, String rankCode, String shopAgency,
                                   Set<String> orderers) {
        return working && shopAgency.equals(agency) && orderers.contains(rankCode);
    }

    /**
     * 창고를 열고 꺼내고 반환할 수 있는 사람인가: 상점 기관의 근무자(출근 또는 기관장)다. {@code requireActive}이면 AFK인 일반 직원은
     * 제외한다 (119: 출근한 구급대원은 AFK가 아니어야 하고, 청장은 AFK여도 쓴다). 시청은 AFK를 따지지 않는다.
     */
    public static boolean mayUse(String agency, boolean working, boolean head, boolean afk, String shopAgency,
                                 boolean requireActive) {
        return working && shopAgency.equals(agency) && !(requireActive && afk && !head);
    }
}
