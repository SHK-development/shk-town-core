package kr.shkworld.shktown.core.transit;

import java.util.List;
import java.util.Optional;

/**
 * 버스에 탄 플레이어의 화면 값 ({@code bus_...}, TRANSIT-REQ-054·060). 버스에 타지 않은 플레이어면 {@code bus_state}만
 * {@code none}이고 나머지는 빈 값이다.
 *
 * <ul>
 *   <li>{@code bus_state}: none | stopped | moving</li>
 *   <li>{@code bus_line}, {@code bus_number}: 노선 이름과 번호</li>
 *   <li>{@code bus_current}, {@code bus_next}: 지금 서 있는(이동 중이면 방금 떠난) 정류장과 다음 정류장 이름</li>
 *   <li>{@code bus_eta}: 남은 초. 정차 중이면 출발까지, 이동 중이면 도착까지</li>
 *   <li>{@code bus_dest}, {@code bus_dest_id}: 예약한 하차 정류장(없으면 빈 값), {@code bus_bell}: 하차벨 (yes/no)</li>
 *   <li>{@code bus_premium}: 하차 정류장을 예약할 수 있는가 (yes/no)</li>
 *   <li>{@code bus_hub_count}: 종점에 도착한 횟수, {@code bus_last_loop}: 다음에 종점에 도착하면 내리는가 (yes/no)</li>
 *   <li>{@code bus_stops}: 정류장 수, {@code bus_stop_<n>_id|name|mark|eta}: n번째 정류장. mark는 dest | current | next | 빈 값,
 *       eta는 도착까지 남은 초(지금 서 있는 정류장이면 출발까지)</li>
 * </ul>
 */
public record BusView(boolean stopped, BusRoute route, String currentId, String nextId, int etaSeconds, String destId,
                      boolean bell, boolean premium, List<Station> stops, List<Integer> stopEtas, int hubVisits,
                      boolean lastLoop) {
    public static final String PREFIX = "bus_";

    public BusView {
        stops = List.copyOf(stops);
        stopEtas = List.copyOf(stopEtas);
    }

    /** @param key {@code bus_}로 시작하는 키. @return 모르는 키면 null */
    public static String value(String key, Optional<BusView> view) {
        var name = key.substring(PREFIX.length());
        if (name.startsWith("stop_")) {
            return stop(name.substring("stop_".length()), view);
        }
        return switch (name) {
            case "state" -> view.map(v -> v.stopped ? "stopped" : "moving").orElse("none");
            case "line" -> view.map(v -> v.route.name()).orElse("");
            case "number" -> view.map(v -> v.route.number()).orElse("");
            case "current" -> view.map(v -> v.name(v.currentId)).orElse("");
            case "next" -> view.map(v -> v.name(v.nextId)).orElse("");
            case "eta" -> view.map(v -> Integer.toString(v.etaSeconds)).orElse("");
            case "dest" -> view.map(v -> v.name(v.destId)).orElse("");
            case "dest_id" -> view.map(BusView::destId).orElse("");
            case "bell" -> view.map(v -> yesNo(v.bell)).orElse("");
            case "premium" -> view.map(v -> yesNo(v.premium)).orElse("");
            case "hub_count" -> view.map(v -> Integer.toString(v.hubVisits)).orElse("");
            case "last_loop" -> view.map(v -> yesNo(v.lastLoop)).orElse("");
            case "stops" -> view.map(v -> Integer.toString(v.stops.size())).orElse("");
            default -> null;
        };
    }

    private static String yesNo(boolean value) {
        return value ? "yes" : "no";
    }

    private static String stop(String rest, Optional<BusView> view) {
        var slot = TransitMenu.Slot.parse(rest);
        if (slot.isEmpty() || !List.of("id", "name", "mark", "eta").contains(slot.get().field())) {
            return null;
        }
        int index = slot.get().number() - 1;
        if (view.isEmpty() || index >= view.get().stops.size()) {
            return "";
        }
        var stop = view.get().stops.get(index);
        return switch (slot.get().field()) {
            case "id" -> stop.id();
            case "name" -> stop.name();
            case "eta" -> Integer.toString(view.get().stopEtas.get(index));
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
