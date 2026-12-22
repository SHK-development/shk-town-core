package kr.shkworld.shktown.core.transit;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntPredicate;

/**
 * 휴대폰 택시 앱과 목적지 화면의 값 ({@code %shktown_transit_taxi_...%}, TRANSIT-REQ-087~091). {@code <k>}는 normal | vip다.
 *
 * <ul>
 *   <li>{@code taxi_<k>_free|total|cooldown|cooldown_text|state}: 종류별 빈 대수, 전체 대수, 재사용 대기(초와 문구), {@link State}</li>
 *   <li>{@code taxi_call_kind|dest|eta}: 부른 택시의 종류, 목적지, 탑승(탄 뒤에는 도착)까지 남은 초. 없으면 빈 값</li>
 *   <li>{@code taxi_kind}, {@code taxi_wait}, {@code taxi_cooldown}, {@code taxi_cooldown_text}: 목적지를 고르고 있는 종류의 값</li>
 *   <li>{@code taxi_<g>_count}, {@code taxi_<g>_<n>_id|name|fare|fare_raw|distance|seconds|enough}: 목적지를 유형별로.
 *       g는 building(건물명) | point(승차장) | bus(버스 정류장) | rail(기차역), n은 1부터 노선도 번호순</li>
 * </ul>
 */
public final class TaxiMenu {
    public static final String PREFIX = "taxi_";

    private static final List<String> OPTION_FIELDS = List.of("id", "name", "fare", "fare_raw", "distance", "seconds", "enough");

    private TaxiMenu() {
    }

    /** 한 종류를 지금 부를 수 있는가, 없다면 왜인가. */
    public enum State {
        READY, COOLDOWN, FULL,
        /** 부를 수 있는 자리가 아니다: 일반은 표지판, VIP는 도로에서 멀다. */
        AWAY,
        /** 프리미엄이 없다. */
        PREMIUM,
        /** 이용할 수 없는 상태이거나 다른 교통을 이용하고 있다. */
        BLOCKED,
        /** 이 종류를 불러 놓고 기다린다. */
        RESERVED,
        /** 이 종류에 타고 있다. */
        RIDING,
        /** 준비되지 않았다: 내부 칸이나 도로 블록이 없거나 요금을 받을 수 없다. */
        OFF;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** 한 종류의 칸. {@code total}이 0이면 대수를 보이지 않는다. */
    public record Status(State state, int free, int total, int cooldown) {
        static final Status OFF = new Status(State.OFF, 0, 0, 0);
    }

    /**
     * 부르거나 타고 있는 택시.
     *
     * @param seconds 기다리는 중이면 탈 때까지, 타고 있으면 도착까지 남은 초
     */
    public record Call(TaxiKind kind, Station to, boolean riding, int seconds) {
    }

    /**
     * 한 플레이어의 화면.
     *
     * @param choosing    목적지를 고르고 있는 종류
     * @param options     그 종류로 갈 수 있는 곳. 부를 수 있는 자리가 아니면 비어 있다
     * @param enough      목적지 순번(0부터)에 대해 잔액이 충분한가
     * @param waitSeconds 결제한 뒤 탈 때까지의 시간
     */
    public record View(Optional<TaxiKind> choosing, List<TransitOptions.Option> options, IntPredicate enough,
                       Map<TaxiKind, Status> status, Optional<Call> call, int waitSeconds) {
        public static final View NOWHERE = new View(Optional.empty(), List.of(), index -> false, Map.of(), Optional.empty(), 0);

        public Status status(TaxiKind kind) {
            return status.getOrDefault(kind, Status.OFF);
        }

        /** 고르고 있는 종류를 다시 부를 때까지 남은 초. */
        public int cooldown() {
            return choosing.map(kind -> status(kind).cooldown()).orElse(0);
        }
    }

    /** @return 모르는 키면 null */
    public static String value(String key, View view) {
        var rest = key.substring(PREFIX.length());
        int cut = rest.indexOf('_');
        var head = cut < 0 ? rest : rest.substring(0, cut);
        var tail = cut < 0 ? "" : rest.substring(cut + 1);
        return switch (head) {
            case "kind" -> view.choosing().map(TaxiKind::key).orElse("");
            case "wait" -> view.choosing().isPresent() ? Integer.toString(view.waitSeconds()) : "";
            case "cooldown" -> cooldown(rest, view.cooldown());
            case "call" -> call(tail, view.call());
            case "normal" -> status(tail, view.status(TaxiKind.NORMAL));
            case "vip" -> status(tail, view.status(TaxiKind.VIP));
            case "building" -> option(tail, TransitMode.BUILDING, view);
            case "point" -> option(tail, TransitMode.TAXI, view);
            case "bus" -> option(tail, TransitMode.BUS, view);
            case "rail" -> option(tail, TransitMode.TRAIN, view);
            default -> null;
        };
    }

    private static String cooldown(String field, int seconds) {
        return switch (field) {
            case "cooldown" -> Integer.toString(seconds);
            case "cooldown_text" -> TransitMenu.duration(seconds);
            default -> null;
        };
    }

    private static String status(String field, Status status) {
        return switch (field) {
            case "state" -> status.state().key();
            case "free" -> status.total() == 0 ? "" : Integer.toString(status.free());
            case "total" -> status.total() == 0 ? "" : Integer.toString(status.total());
            default -> cooldown(field, status.cooldown());
        };
    }

    private static String call(String field, Optional<Call> call) {
        return switch (field) {
            case "kind" -> call.map(value -> value.kind().key()).orElse("");
            case "dest" -> call.map(value -> value.to().name()).orElse("");
            case "eta" -> call.map(value -> Integer.toString(value.seconds())).orElse("");
            default -> null;
        };
    }

    private static String option(String field, TransitMode group, View view) {
        var options = view.options();
        if (field.equals("count")) {
            return Long.toString(options.stream().filter(option -> option.station().mode() == group).count());
        }
        var slot = TransitMenu.Slot.parse(field);
        if (slot.isEmpty() || !OPTION_FIELDS.contains(slot.get().field())) {
            return null;
        }
        int seen = 0;
        for (int index = 0; index < options.size(); index++) {
            if (options.get(index).station().mode() == group && ++seen == slot.get().number()) {
                return slot.get().field().equals("enough") ? view.enough().test(index) ? "yes" : "no"
                        : TransitMenu.field(options.get(index), slot.get().field());
            }
        }
        return slot.get().field().equals("enough") ? "no" : "";
    }
}
