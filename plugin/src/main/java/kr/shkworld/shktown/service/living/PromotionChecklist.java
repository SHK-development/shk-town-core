package kr.shkworld.shktown.service.living;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import kr.shkworld.shktown.config.living.LivingJobOffers.Promotion;

/**
 * 승급 버튼에 보여 줄 조건 목록(여러 줄). DeluxeMenus가 줄바꿈을 lore 줄로 나눈다.
 * 표시 전용이다: 승급 가능 여부는 승급 명령이 다시 판정한다.
 */
final class PromotionChecklist {
    private final BiFunction<String, Object[], String> text;

    PromotionChecklist(BiFunction<String, Object[], String> text) {
        this.text = text;
    }

    /**
     * @param rule      지금 등급에서의 승급 규칙. 최고 등급이면 null
     * @param balance   잔액. 알 수 없으면 null
     * @param held      재료 ID → 가진 개수
     * @param itemName  재료 ID → 표시 이름
     */
    String render(int grade, int xp, Promotion rule, Double balance,
                  ToIntFunction<String> held, Function<String, String> itemName) {
        if (rule == null) {
            return line("living.status.promo.max");
        }
        var lines = new ArrayList<String>();
        lines.add(line("living.status.promo.step", "from", grade, "to", grade - 1));
        lines.add("");
        boolean ready = xp >= rule.xp();
        lines.add(condition(xp >= rule.xp(), line("living.status.promo.xp"), number(xp), number(rule.xp())));
        var money = line("living.status.promo.money");
        var price = line("living.status.promo.won", "amount", number(rule.price()));
        if (balance == null) {
            ready = false;
            lines.add(line("living.status.promo.unknown", "name", money, "need", price));
        } else {
            ready &= balance >= rule.price();
            lines.add(condition(balance >= rule.price(), money,
                    line("living.status.promo.won", "amount", number((long) Math.floor(balance))), price));
        }
        // 많이 필요한 재료부터 보여 준다 (설정 Map은 순서를 보장하지 않는다).
        var materials = rule.materials().entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .toList();
        for (var material : materials) {
            int have = held.applyAsInt(material.getKey());
            ready &= have >= material.getValue();
            lines.add(condition(have >= material.getValue(), itemName.apply(material.getKey()),
                    number(have), number(material.getValue())));
        }
        lines.add("");
        if (ready) {
            lines.add(line("living.status.promo.ready"));
            lines.add(line("living.status.promo.warning"));
        } else {
            lines.add(line("living.status.promo.blocked"));
        }
        return String.join("\n", lines);
    }

    String noLicense() {
        return line("living.status.promo.no-license");
    }

    private String condition(boolean met, String name, String have, String need) {
        return line(met ? "living.status.promo.met" : "living.status.promo.unmet", "name", name, "have", have, "need", need);
    }

    private String line(String key, Object... pairs) {
        return text.apply(key, pairs);
    }

    private static String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }
}
