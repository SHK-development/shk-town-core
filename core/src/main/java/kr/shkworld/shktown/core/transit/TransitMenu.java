package kr.shkworld.shktown.core.transit;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.IntPredicate;

/**
 * 정류장·역·승강장 화면에 보여 줄 값. Bukkit에 의존하지 않는다. 키는 접두어 {@code transit_}를 뺀 이름이다.
 *
 * <ul>
 *   <li>{@code kind}: bus | taxi | train, 정류장·역·승강장 근처가 아니면 빈 값</li>
 *   <li>{@code here_id}, {@code here_name}: 지금 선 정류장</li>
 *   <li>{@code count}: 목적지 수, {@code pages}: 5칸 기준 쪽 수</li>
 *   <li>{@code <n>_id|name|fare|fare_raw|distance}: n번째 칸(1~5). fare는 천 단위 쉼표("원"은 메뉴가 붙인다), fare_raw는
 *       숫자 그대로. 요금이 정해지지 않았으면 둘 다 빈 값, distance는 택시에서 같은 섬일 때만 미터 정수</li>
 *   <li>{@code enough_<n>}: 잔액이 n번째 칸의 요금 이상인가 (yes/no)</li>
 *   <li>{@code p<k>_...}: k쪽의 같은 값 (k는 1부터)</li>
 *   <li>{@code arrival_count}, {@code arrival_<n>_id|line|number|eta|here|fare|enough}: 이 정류장에 오는 버스 (TRANSIT-REQ-054). here가
 *       yes면 지금 서 있고 eta는 출발까지, 아니면 도착까지 남은 초. fare는 천 단위 쉼표, 요금이 없으면 빈 값.
 *       enough는 잔액이 요금 이상인가 (yes/no)</li>
 *   <li>{@code taxi_<g>_count}, {@code taxi_<g>_<n>_id|name|fare|fare_raw|distance|enough}: 택시 목적지를 유형별로
 *       (TRANSIT-REQ-055). g는 building(건물명) | point(승강장) | bus(버스 정류장) | rail(기차역), n은 1부터 노선도 번호순</li>
 *   <li>{@code taxi_cooldown}: 택시를 다시 탈 때까지 남은 초, {@code taxi_cooldown_text}: 같은 값의 문구(없으면 빈 값)</li>
 * </ul>
 */
public final class TransitMenu {
    /** 메뉴 한 쪽의 칸 수 (UI 시안 기준). */
    public static final int SLOTS = 5;

    private static final List<String> OPTION_FIELDS = List.of("id", "name", "fare", "fare_raw", "distance");

    private TransitMenu() {
    }

    /** 이 정류장에 오는 버스. {@code here}면 지금 서 있고 {@code seconds}는 출발까지, 아니면 도착까지 남은 초다. */
    public record Arrival(BusRoute route, boolean here, int seconds, OptionalLong fare, boolean enough) {
    }

    /**
     * 한 플레이어의 화면.
     *
     * @param enough   목적지 목록의 0부터 시작하는 순번에 대해 잔액이 충분한가 (필요한 칸만 물어본다)
     * @param cooldown 택시를 다시 탈 때까지 남은 초
     */
    public record View(Optional<TransitOptions.Here> here, List<TransitOptions.Option> options, IntPredicate enough,
                       List<Arrival> arrivals, int cooldown) {
    }

    /** {@code <n>_<field>} 형식의 키. n은 1 이상이다. */
    record Slot(int number, String field) {
        static Optional<Slot> parse(String text) {
            int cut = text.indexOf('_');
            if (cut < 1 || !text.substring(0, cut).matches("[1-9][0-9]{0,2}")) {
                return Optional.empty();
            }
            return Optional.of(new Slot(Integer.parseInt(text.substring(0, cut)), text.substring(cut + 1)));
        }
    }

    /** @return 모르는 키면 null */
    public static String value(String key, View view) {
        if (key.startsWith("arrival_")) {
            return arrival(key.substring("arrival_".length()), view.arrivals());
        }
        if (key.startsWith("taxi_")) {
            return taxi(key.substring("taxi_".length()), view);
        }
        var options = view.options();
        return switch (key) {
            case "kind" -> view.here().map(h -> h.station().mode().key()).orElse("");
            case "here_id" -> view.here().map(h -> h.station().id()).orElse("");
            case "here_name" -> view.here().map(h -> h.station().name()).orElse("");
            case "count" -> Integer.toString(options.size());
            case "pages" -> Integer.toString((options.size() + SLOTS - 1) / SLOTS);
            default -> paged(key, view);
        };
    }

    private static String paged(String key, View view) {
        int page = 1;
        var rest = key;
        if (rest.startsWith("p")) {
            var parsed = Slot.parse(rest.substring(1));
            if (parsed.isEmpty()) {
                return null;
            }
            page = parsed.get().number();
            rest = parsed.get().field();
        }
        int offset = (page - 1) * SLOTS;
        if (rest.startsWith("enough_")) {
            var slot = Slot.parse(rest.substring("enough_".length()) + "_");
            if (slot.isEmpty()) {
                return null;
            }
            return slot.get().number() <= SLOTS && enough(view, offset + slot.get().number() - 1) ? "yes" : "no";
        }
        var slot = Slot.parse(rest);
        if (slot.isEmpty() || !OPTION_FIELDS.contains(slot.get().field())) {
            return null;
        }
        int index = offset + slot.get().number() - 1;
        return slot.get().number() > SLOTS || index >= view.options().size() ? ""
                : field(view.options().get(index), slot.get().field());
    }

    private static String arrival(String rest, List<Arrival> arrivals) {
        if (rest.equals("count")) {
            return Integer.toString(arrivals.size());
        }
        var slot = Slot.parse(rest);
        if (slot.isEmpty() || !List.of("id", "line", "number", "eta", "here", "fare", "enough").contains(slot.get().field())) {
            return null;
        }
        if (slot.get().number() > arrivals.size()) {
            return "";
        }
        var arrival = arrivals.get(slot.get().number() - 1);
        return switch (slot.get().field()) {
            case "id" -> arrival.route().id();
            case "enough" -> arrival.enough() ? "yes" : "no";
            case "line" -> arrival.route().name();
            case "number" -> arrival.route().number();
            case "eta" -> Integer.toString(arrival.seconds());
            case "fare" -> fare(arrival.fare(), "%,d");
            default -> arrival.here() ? "yes" : "no";
        };
    }

    private static String taxi(String rest, View view) {
        if (rest.equals("cooldown")) {
            return Integer.toString(view.cooldown());
        }
        if (rest.equals("cooldown_text")) {
            return duration(view.cooldown());
        }
        int cut = rest.indexOf('_');
        var group = switch (cut < 0 ? "" : rest.substring(0, cut)) {
            case "building" -> TransitMode.BUILDING;
            case "point" -> TransitMode.TAXI;
            case "bus" -> TransitMode.BUS;
            case "rail" -> TransitMode.TRAIN;
            default -> null;
        };
        if (group == null) {
            return null;
        }
        var field = rest.substring(cut + 1);
        var options = view.options();
        boolean atStand = view.here().filter(h -> h.station().mode() == TransitMode.TAXI).isPresent();
        if (field.equals("count")) {
            return atStand ? Long.toString(options.stream().filter(o -> o.station().mode() == group).count()) : "0";
        }
        var slot = Slot.parse(field);
        if (slot.isEmpty() || !slot.get().field().equals("enough") && !OPTION_FIELDS.contains(slot.get().field())) {
            return null;
        }
        int seen = 0;
        for (int index = 0; atStand && index < options.size(); index++) {
            if (options.get(index).station().mode() == group && ++seen == slot.get().number()) {
                return slot.get().field().equals("enough") ? enough(view, index) ? "yes" : "no"
                        : field(options.get(index), slot.get().field());
            }
        }
        return slot.get().field().equals("enough") ? "no" : "";
    }

    private static boolean enough(View view, int index) {
        return index < view.options().size() && view.enough().test(index);
    }

    private static String field(TransitOptions.Option option, String field) {
        return switch (field) {
            case "id" -> option.station().id();
            case "name" -> option.station().name();
            case "fare" -> fare(option.fare(), "%,d");
            case "fare_raw" -> fare(option.fare(), "%d");
            default -> option.distance().isPresent() ? Long.toString(Math.round(option.distance().getAsDouble())) : "";
        };
    }

    private static String fare(OptionalLong fare, String format) {
        return fare.isPresent() ? String.format(Locale.ROOT, format, fare.getAsLong()) : "";
    }

    /** 남은 시간 문구 (예: 4분 12초). 0이면 빈 값. */
    public static String duration(int seconds) {
        if (seconds <= 0) {
            return "";
        }
        int minutes = seconds / 60;
        int rest = seconds % 60;
        return minutes == 0 ? rest + "초" : rest == 0 ? minutes + "분" : minutes + "분 " + rest + "초";
    }
}
