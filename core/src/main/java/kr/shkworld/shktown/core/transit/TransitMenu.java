package kr.shkworld.shktown.core.transit;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

/**
 * 교통 이용 메뉴(UI의 {@code shk-transit})에 보여 줄 값 (ui/npc-gui.md 8.6). Bukkit에 의존하지 않는다. 키는 접두어
 * {@code transit_}를 뺀 이름이다.
 *
 * <ul>
 *   <li>{@code kind}: bus | taxi | train, 정류장·역·승강장 근처가 아니면 빈 값</li>
 *   <li>{@code here_id}, {@code here_name}: 지금 선 정류장</li>
 *   <li>{@code count}: 목적지 수, {@code pages}: 5칸 기준 쪽 수</li>
 *   <li>{@code <n>_id|name|fare|fare_raw|distance}: n번째 칸(1~5). fare는 천 단위 쉼표("원"은 메뉴가 붙인다), fare_raw는
 *       숫자 그대로. 요금이 정해지지 않았으면 둘 다 빈 값, distance는 택시에서
 *       같은 월드일 때만 미터 정수</li>
 *   <li>{@code <n>_line|wait}: 버스에서 n번째 목적지로 가는 노선 이름과 그 버스가 여기 올 때까지 남은 초. 다른 수단은 빈 값</li>
 *   <li>{@code enough_<n>}: 잔액이 n번째 칸의 요금 이상인가 (yes/no)</li>
 *   <li>{@code p<k>_...}: k쪽의 같은 값 (k는 1부터. 메뉴가 쪽을 넘기려 할 때 쓴다)</li>
 * </ul>
 */
public final class TransitMenu {
    /** 메뉴 한 쪽의 칸 수 (UI 시안 기준). */
    public static final int SLOTS = 5;

    private TransitMenu() {
    }

    /** 여기서 어느 목적지로 가는 버스: 노선 이름과 도착까지 남은 초. */
    public record BusCall(String line, int waitSeconds) {
    }

    /** 버스 노선 정보 없이 읽는다 ({@code line}·{@code wait}는 빈 값). */
    public static String value(String key, Optional<TransitOptions.Here> here, List<TransitOptions.Option> options,
                               IntPredicate enough) {
        return value(key, here, options, enough, index -> Optional.empty());
    }

    /**
     * @param enough 목적지 목록의 0부터 시작하는 순번에 대해 잔액이 충분한가 (필요한 칸만 물어본다)
     * @param bus    같은 순번의 목적지로 가는 버스 (버스 정류장이 아니면 비어 있음)
     * @return 모르는 키면 null
     */
    public static String value(String key, Optional<TransitOptions.Here> here, List<TransitOptions.Option> options,
                               IntPredicate enough, IntFunction<Optional<BusCall>> bus) {
        switch (key) {
            case "kind":
                return here.map(h -> h.station().mode().key()).orElse("");
            case "here_id":
                return here.map(h -> h.station().id()).orElse("");
            case "here_name":
                return here.map(h -> h.station().name()).orElse("");
            case "count":
                return Integer.toString(options.size());
            case "pages":
                return Integer.toString((options.size() + SLOTS - 1) / SLOTS);
            default:
                break;
        }
        int page = 1;
        var rest = key;
        if (rest.startsWith("p")) {
            int cut = rest.indexOf('_');
            var number = cut > 1 ? number(rest.substring(1, cut)) : -1;
            if (number < 1) {
                return null;
            }
            page = number;
            rest = rest.substring(cut + 1);
        }
        int offset = (page - 1) * SLOTS;
        if (rest.startsWith("enough_")) {
            int slot = number(rest.substring("enough_".length()));
            if (slot < 1 || slot > SLOTS) {
                return slot == -1 ? null : "no";
            }
            int index = offset + slot - 1;
            return index < options.size() && enough.test(index) ? "yes" : "no";
        }
        int cut = rest.indexOf('_');
        int slot = cut > 0 ? number(rest.substring(0, cut)) : -1;
        if (slot < 1) {
            return null;
        }
        var field = rest.substring(cut + 1);
        if (!field.equals("id") && !field.equals("name") && !field.equals("fare") && !field.equals("fare_raw")
                && !field.equals("distance") && !field.equals("line") && !field.equals("wait")) {
            return null;
        }
        int index = offset + slot - 1;
        if (slot > SLOTS || index >= options.size()) {
            return "";
        }
        var option = options.get(index);
        return switch (field) {
            case "id" -> option.station().id();
            case "name" -> option.station().name();
            case "fare" -> option.fare().isPresent() ? String.format(Locale.ROOT, "%,d", option.fare().getAsLong()) : "";
            case "fare_raw" -> option.fare().isPresent() ? Long.toString(option.fare().getAsLong()) : "";
            case "line" -> bus.apply(index).map(BusCall::line).orElse("");
            case "wait" -> bus.apply(index).map(call -> Integer.toString(call.waitSeconds())).orElse("");
            default -> option.distance().isPresent() ? Long.toString(Math.round(option.distance().getAsDouble())) : "";
        };
    }

    /** 양의 정수만. 숫자가 아니면 -1, 0 이하이면 0. */
    private static int number(String text) {
        try {
            return Math.max(0, Integer.parseInt(text));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
