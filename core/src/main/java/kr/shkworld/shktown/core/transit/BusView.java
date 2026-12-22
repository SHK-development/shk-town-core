package kr.shkworld.shktown.core.transit;

import java.util.List;
import java.util.Optional;

/**
 * 버스를 기다리거나 타고 있는 플레이어의 화면 값 ({@code bus_...}, TRANSIT-REQ-054). 키의 뜻은 아래와 같고, 버스와 상관없는
 * 플레이어면 {@code bus_state}만 {@code none}이고 나머지는 빈 값이다.
 *
 * <ul>
 *   <li>{@code bus_state}: none | waiting | stopped | moving</li>
 *   <li>{@code bus_line}, {@code bus_number}: 노선 이름과 번호</li>
 *   <li>{@code bus_current}, {@code bus_next}: 지금 서 있는(이동 중이면 방금 떠난) 정류장과 다음 정류장 이름</li>
 *   <li>{@code bus_eta}: 남은 초. 기다리는 중이면 내 정류장 도착까지, 정차 중이면 출발까지, 이동 중이면 도착까지</li>
 *   <li>{@code bus_dest}, {@code bus_dest_id}: 내릴 정류장, {@code bus_bell}: 하차 벨 (yes/no)</li>
 *   <li>{@code bus_stops}: 정류장 수, {@code bus_stop_<n>_id|name|mark}: n번째 정류장. mark는 dest | current | next | 빈 값</li>
 * </ul>
 */
public record BusView(State state, BusRoute route, String currentId, String nextId, int etaSeconds, String destId,
                      boolean bell, List<Station> stops) {
    public static final String PREFIX = "bus_";

    public enum State {
        WAITING("waiting"), STOPPED("stopped"), MOVING("moving");

        private final String key;

        State(String key) {
            this.key = key;
        }
    }

    public BusView {
        stops = List.copyOf(stops);
    }

    /** @param key {@code bus_}로 시작하는 키. @return 모르는 키면 null */
    public static String value(String key, Optional<BusView> view) {
        var name = key.substring(PREFIX.length());
        if (name.startsWith("stop_")) {
            return stop(name.substring("stop_".length()), view);
        }
        return switch (name) {
            case "state" -> view.map(v -> v.state.key).orElse("none");
            case "line" -> view.map(v -> v.route.name()).orElse("");
            case "number" -> view.map(v -> v.route.number()).orElse("");
            case "current" -> view.map(v -> v.name(v.currentId)).orElse("");
            case "next" -> view.map(v -> v.name(v.nextId)).orElse("");
            case "eta" -> view.map(v -> Integer.toString(v.etaSeconds)).orElse("");
            case "dest" -> view.map(v -> v.name(v.destId)).orElse("");
            case "dest_id" -> view.map(BusView::destId).orElse("");
            case "bell" -> view.map(v -> v.bell ? "yes" : "no").orElse("");
            case "stops" -> view.map(v -> Integer.toString(v.stops.size())).orElse("");
            default -> null;
        };
    }

    private static String stop(String rest, Optional<BusView> view) {
        int cut = rest.indexOf('_');
        if (cut < 1 || !rest.substring(0, cut).matches("[1-9][0-9]{0,2}")) {
            return null;
        }
        var field = rest.substring(cut + 1);
        if (!List.of("id", "name", "mark").contains(field)) {
            return null;
        }
        int index = Integer.parseInt(rest.substring(0, cut)) - 1;
        if (view.isEmpty() || index >= view.get().stops.size()) {
            return "";
        }
        var stop = view.get().stops.get(index);
        return switch (field) {
            case "id" -> stop.id();
            case "name" -> stop.name();
            default -> view.get().mark(stop.id());
        };
    }

    private String mark(String id) {
        if (id.equals(destId)) {
            return "dest";
        }
        if (id.equals(currentId)) {
            return "current";
        }
        return id.equals(nextId) ? "next" : "";
    }

    private String name(String id) {
        return stops.stream().filter(stop -> stop.id().equals(id)).map(Station::name).findFirst().orElse("");
    }
}
