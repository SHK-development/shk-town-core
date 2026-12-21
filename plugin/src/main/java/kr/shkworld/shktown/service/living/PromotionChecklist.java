package kr.shkworld.shktown.service.living;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import kr.shkworld.shktown.service.living.LivingStatus.Rule;

/**
 * 승급 조건 표시. 승급 버튼의 조건 목록(여러 줄, DeluxeMenus가 줄바꿈을 lore 줄로 나눈다)과 라이센스 수첩의 항목별 값
 * (LICENSE-REQ-032)을 같은 판정({@link #evaluate})으로 만든다. 표시 전용이다: 승급 가능 여부는 승급 명령이 다시 판정한다.
 */
final class PromotionChecklist {
    /** 수첩 상태 값 ({@code _promote_state}). */
    static final String READY = "ready";
    static final String SHORT = "short";
    static final String MAX = "max";
    static final String NONE = "none";
    /** 아직 열리지 않은 승급 (규칙의 available이 false, THEFT-OPEN-001). 조건 줄은 모두 빈 값이다. */
    static final String LOCKED = "locked";
    /** 조건별 상태 값 ({@code _promote_<조건>_state}). */
    static final String MET = "met";
    private static final java.util.regex.Pattern MATERIAL_FIELD =
            java.util.regex.Pattern.compile("promote_material_(\\d{1,2})(_state)?");

    /** 재료 하나: 표시 이름, 가진 수, 필요한 수. */
    record Material(String name, int have, int need) {
        boolean met() {
            return have >= need;
        }
    }

    /**
     * 지금 등급의 승급 조건 판정. rule이 null이면 최고 등급이다.
     *
     * @param balance 잔액. 알 수 없으면 null (그러면 승급 가능으로 보지 않는다)
     */
    record Evaluation(Rule rule, int xp, Double balance, List<Material> materials) {
        boolean xpMet() {
            return xp >= rule.xp();
        }

        boolean moneyMet() {
            return balance != null && balance >= rule.price();
        }

        boolean materialsMet() {
            return materials.stream().allMatch(Material::met);
        }

        boolean locked() {
            return rule != null && !rule.available();
        }

        boolean ready() {
            return rule != null && !locked() && xpMet() && moneyMet() && materialsMet();
        }
    }

    private final BiFunction<String, Object[], String> text;

    PromotionChecklist(BiFunction<String, Object[], String> text) {
        this.text = text;
    }

    /**
     * @param rule     지금 등급에서의 승급 규칙. 최고 등급이면 null
     * @param held     재료 ID → 가진 개수
     * @param itemName 재료 ID → 표시 이름
     */
    static Evaluation evaluate(int xp, Rule rule, Double balance, ToIntFunction<String> held,
                               Function<String, String> itemName) {
        if (rule == null) {
            return new Evaluation(null, xp, balance, List.of());
        }
        // 많이 필요한 재료부터 보여 준다 (설정 Map은 순서를 보장하지 않는다).
        var materials = rule.materials().entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .map(entry -> new Material(itemName.apply(entry.getKey()), held.applyAsInt(entry.getKey()), entry.getValue()))
                .toList();
        return new Evaluation(rule, xp, balance, materials);
    }

    /** 승급 버튼의 조건 목록. from·to는 지금 등급과 다음 등급의 표시 이름 (최고 등급이면 쓰지 않음). */
    String render(String from, String to, Evaluation evaluation) {
        var rule = evaluation.rule();
        if (rule == null) {
            return line("living.status.promo.max");
        }
        var lines = new ArrayList<String>();
        lines.add(line("living.status.promo.step", "from", from, "to", to));
        lines.add("");
        if (evaluation.locked()) {
            lines.add(line("living.status.promo.locked")); // 얻을 수 없는 재료를 찾아다니지 않게 조건은 보이지 않는다
            return String.join("\n", lines);
        }
        lines.add(condition(evaluation.xpMet(), line("living.status.promo.xp"), number(evaluation.xp()), number(rule.xp())));
        var money = line("living.status.promo.money");
        var price = won(rule.price());
        if (evaluation.balance() == null) {
            lines.add(line("living.status.promo.unknown", "name", money, "need", price));
        } else {
            lines.add(condition(evaluation.moneyMet(), money, won((long) Math.floor(evaluation.balance())), price));
        }
        for (var material : evaluation.materials()) {
            lines.add(condition(material.met(), material.name(), number(material.have()), number(material.need())));
        }
        lines.add("");
        if (evaluation.ready()) {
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

    /**
     * 라이센스 수첩 값 하나 (LICENSE-REQ-032). field는 {@code promote}, {@code promote_state},
     * {@code promote_<xp|money|materials>}, {@code promote_<xp|money|materials>_state},
     * 재료 칸별 {@code promote_material_<n>}("이름 가진/필요"), {@code promote_material_<n>_state}(met·short, n은 1부터, 많이
     * 필요한 순 — 폰 폭에 한 줄이 넘쳐 UI/UX 요청 2026-12-17).
     * 조건 줄과 조건 상태는 미보유·최고 등급·준비 중({@link #LOCKED})이거나 해당 조건이 없으면 빈 값이다.
     *
     * @param evaluation 미보유면 null
     * @return 모르는 field면 null
     */
    String notebook(String field, Evaluation evaluation) {
        String state = evaluation == null ? NONE : evaluation.rule() == null ? MAX
                : evaluation.locked() ? LOCKED : evaluation.ready() ? READY : SHORT;
        switch (field) {
            case "promote":
                return line(switch (state) { // 키를 그대로 적어 MessagesTest가 누락을 잡게 한다 (QA T-QA-033)
                    case READY -> "living.status.promote.ready";
                    case SHORT -> "living.status.promote.short";
                    case MAX -> "living.status.promote.max";
                    case LOCKED -> "living.status.promote.locked";
                    default -> "living.status.promote.none";
                });
            case "promote_state":
                return state;
            default:
                break;
        }
        var material = MATERIAL_FIELD.matcher(field);
        if (material.matches()) {
            int index = Integer.parseInt(material.group(1)) - 1;
            if (evaluation == null || evaluation.rule() == null || evaluation.locked() || index < 0
                    || index >= evaluation.materials().size()) {
                return "";
            }
            var item = evaluation.materials().get(index);
            return material.group(2) != null ? met(item.met()) : line("living.status.promote.material",
                    "name", item.name(), "have", number(item.have()), "need", number(item.need()));
        }
        boolean stateOnly = field.endsWith("_state");
        var condition = stateOnly ? field.substring(0, field.length() - "_state".length()) : field;
        if (!List.of("promote_xp", "promote_money", "promote_materials").contains(condition)) {
            return null;
        }
        if (evaluation == null || evaluation.rule() == null || evaluation.locked()) {
            return "";
        }
        var rule = evaluation.rule();
        return switch (condition) {
            case "promote_xp" -> stateOnly ? met(evaluation.xpMet())
                    : line("living.status.promote.xp-line", "have", number(evaluation.xp()), "need", number(rule.xp()));
            case "promote_money" -> stateOnly ? met(evaluation.moneyMet())
                    : line("living.status.promote.money-line", "have", evaluation.balance() == null ? "?"
                            : won((long) Math.floor(evaluation.balance())), "need", won(rule.price()));
            default -> {
                if (evaluation.materials().isEmpty()) {
                    yield "";
                }
                if (stateOnly) {
                    yield met(evaluation.materialsMet());
                }
                var parts = evaluation.materials().stream().map(m -> line("living.status.promote.material",
                        "name", m.name(), "have", number(m.have()), "need", number(m.need()))).toList();
                yield line("living.status.promote.materials-line", "materials", String.join(", ", parts));
            }
        };
    }

    private static String met(boolean met) {
        return met ? MET : SHORT;
    }

    private String condition(boolean met, String name, String have, String need) {
        return line(met ? "living.status.promo.met" : "living.status.promo.unmet", "name", name, "have", have, "need", need);
    }

    private String won(long amount) {
        return line("living.status.promo.won", "amount", number(amount));
    }

    private String line(String key, Object... pairs) {
        return text.apply(key, pairs);
    }

    private static String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }
}
