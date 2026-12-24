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
 *   <li>다음 승급: {@code next_state}, {@code next_grade}, {@code next_price}, {@code next_price_commas}, {@code next_xp_need|have}(글로 보일 때는 뒤에 {@code _commas}),
 *       {@code next_count}, {@code next_<n>_id|need|have}</li>
 * </ul>
 * 단추를 켤지는 {@code license_ready}, {@code delivery_<퀘스트>_ready}, {@code exchange_<항목>_ready}, 승급은 {@code promote_state}가 말한다.
 * n은 1부터, 많이 필요한 재료가 먼저다. 해당하는 값이 없으면 {@code count}는 0, 나머지는 빈 값이다.
 */
final class OfferValues {
    private static final String NAMESPACE = "shktown:";
    static final Pattern LICENSE = Pattern.compile("(.+)_(license_(?:price|price_commas|count|[1-9]\\d?_(?:id|need)))");
    static final Pattern NEXT = Pattern.compile(
            "(.+)_(next_(?:state|grade|price|price_commas|xp_(?:need|have)(?:_commas)?|count|[1-9]\\d?_(?:id|need|have)))");

    /** 단추를 켤지: 라이센스 구매, 납품, 교환. */
    static final Pattern READY = Pattern.compile("(.+)_(license|delivery|exchange)(?:_(.+))?_ready");
    /** {@link #READY} 값: 팔지 않거나 없는 항목. */
    static final String NONE = "none";

    private OfferValues() {}

    /**
     * 라이센스를 살 수 있는가: {@code ready}, 돈이나 재료가 모자라면 {@code short}, 이미 있으면 {@code owned}, 선행 라이센스가 없으면
     * {@code locked}, 팔지 않으면 {@code none}.
     *
     * @param offer   살 수 없는 직업이면 null
     * @param balance 알 수 없으면 null (그러면 살 수 있다고 하지 않는다)
     */
    static String licenseReady(Offer offer, boolean owned, boolean history, Double balance,
                               java.util.function.ToIntFunction<String> held) {
        if (owned) {
            return LivingStatus.OWNED;
        }
        if (offer == null) {
            return NONE;
        }
        if (!history) {
            return PromotionChecklist.LOCKED;
        }
        return balance != null && balance >= offer.price() && offer.materials().entrySet().stream()
                .allMatch(material -> held.applyAsInt(material.getKey()) >= material.getValue())
                ? PromotionChecklist.READY : PromotionChecklist.SHORT;
    }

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
            case "xp_need_commas" -> commas(rule.xp());
            case "xp_have_commas" -> commas(evaluation.xp());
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
