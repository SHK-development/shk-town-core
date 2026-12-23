package kr.shkworld.shktown.core.transit;

import java.util.Locale;
import java.util.Optional;

/**
 * 탑승을 예약하고 버스를 기다리는 동안 정류장 화면에 보여 줄 값 (TRANSIT-REQ-082). 키는 접두어 {@code transit_}를 뺀 이름이다.
 *
 * <ul>
 *   <li>{@code wait_state}: waiting(취소할 수 있음), boarding(객실로 옮기는 중), 예약하지 않았으면 none</li>
 *   <li>{@code wait_line}, {@code wait_number}: 예약한 노선의 이름과 번호</li>
 *   <li>{@code wait_eta}: 버스가 올 때까지 남은 초</li>
 *   <li>{@code wait_fare}: 맡아 둔 요금, 천 단위 쉼표</li>
 * </ul>
 */
public record BusWait(BusRoute route, boolean boarding, int seconds, long fare) {
    public static final String PREFIX = "wait_";

    /** @param key {@code wait_}로 시작하는 키. @return 모르는 키면 null */
    public static String value(String key, Optional<BusWait> wait) {
        return switch (key.substring(PREFIX.length())) {
            case "state" -> wait.map(w -> w.boarding ? "boarding" : "waiting").orElse("none");
            case "line" -> wait.map(w -> w.route.name()).orElse("");
            case "number" -> wait.map(w -> w.route.number()).orElse("");
            case "eta" -> wait.map(w -> Integer.toString(w.seconds)).orElse("");
            case "fare" -> wait.map(w -> String.format(Locale.ROOT, "%,d", w.fare)).orElse("");
            default -> null;
        };
    }
}
