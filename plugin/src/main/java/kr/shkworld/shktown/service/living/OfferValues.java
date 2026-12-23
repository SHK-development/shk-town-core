package kr.shkworld.shktown.service.living;

import java.text.NumberFormat;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import kr.shkworld.shktown.service.living.LivingStatus.Offer;

/**
 * 메뉴가 재료를 아이템 그림과 38/50 같은 수로 보여 주는 데 쓰는 원시 값 (개발자 2026-12-23). 글이 아니라 아이템 ID와 숫자를 따로 준다.
 * <ul>
 *   <li>라이센스 구매: {@code license_price}, {@code license_price_commas}, {@code license_count}, {@code license_<n>_id|need}</li>
 *   <li>다음 승급: {@code next_state}, {@code next_grade}, {@code next_price}, {@code next_price_commas}, {@code next_xp_need|have},
 *       {@code next_count}, {@code next_<n>_id|need|have}</li>
 * </ul>
 * n은 1부터, 많이 필요한 재료가 먼저다. 해당하는 값이 없으면 {@code count}는 0, 나머지는 빈 값이다.
 */
final class OfferValues {
    private static final String NAMESPACE = "shktown:";
    static final Pattern LICENSE = Pattern.compile("(.+)_(license_(?:price|price_commas|count|[1-9]\\d?_(?:id|need)))");
    static final Pattern NEXT = Pattern.compile(
            "(.+)_(next_(?:state|grade|price|price_commas|xp_need|xp_have|count|[1-9]\\d?_(?:id|need|have)))");

    private OfferValues() {}

    /** 많이 필요한 재료부터 (설정 Map은 순서를 보장하지 않는다). */
    static List<Map.Entry<String, Integer>> ordered(Map<String, Integer> materials) {
        return materials.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .toList();
    }

    /** 메뉴에 적는 짧은 ID를 아이템 ID로 바꾼다. */
    static String itemId(String menuId) {
        return menuId.indexOf(':') < 0 ? NAMESPACE + menuId : menuId;
    }

    /** @param offer 살 수 없는 직업이면 null */
    static String license(String field, Offer offer) {
        var name = field.substring("license_".length());
        var materials = offer == null ? List.<Map.Entry<String, Integer>>of() : ordered(offer.materials());
        return switch (name) {
            case "price" -> offer == null ? "" : String.valueOf(offer.price());
            case "price_commas" -> offer == null ? "" : commas(offer.price());
            case "count" -> String.valueOf(materials.size());
            default -> {
                int index = index(name);
                if (index >= materials.size()) {
                    yield "";
                }
                var material = materials.get(index);
                yield name.endsWith("_id") ? menuId(material.getKey()) : String.valueOf(material.getValue());
            }
        };
    }

    /**
     * @param evaluation 라이센스가 없으면 null
     * @param grade      다음 등급 이름
     */
    static String next(String field, PromotionChecklist.Evaluation evaluation, String grade) {
        var name = field.substring("next_".length());
        if (name.equals("state")) {
            return PromotionChecklist.state(evaluation);
        }
        if (evaluation == null || evaluation.rule() == null) {
            return name.equals("count") ? "0" : "";
        }
        if (name.equals("grade")) {
            return grade;
        }
        if (evaluation.locked()) { // 얻을 수 없는 재료를 찾아다니지 않게 조건은 보이지 않는다
            return name.equals("count") ? "0" : "";
        }
        var rule = evaluation.rule();
        return switch (name) {
            case "price" -> String.valueOf(rule.price());
            case "price_commas" -> commas(rule.price());
            case "xp_need" -> String.valueOf(rule.xp());
            case "xp_have" -> String.valueOf(evaluation.xp());
            case "count" -> String.valueOf(evaluation.materials().size());
            default -> {
                int index = index(name);
                if (index >= evaluation.materials().size()) {
                    yield "";
                }
                var material = evaluation.materials().get(index);
                yield name.endsWith("_id") ? menuId(material.id())
                        : String.valueOf(name.endsWith("_need") ? material.need() : material.have());
            }
        };
    }

    private static int index(String name) {
        return Integer.parseInt(name.substring(0, name.indexOf('_'))) - 1;
    }

    private static String menuId(String itemId) {
        return itemId.startsWith(NAMESPACE) ? itemId.substring(NAMESPACE.length()) : itemId;
    }

    private static String commas(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }
}
