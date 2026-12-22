package kr.shkworld.shktown.core.transit;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * 기차표 구매와 탑승 취소 화면의 값.
 *
 * <ul>
 *   <li>{@code ticket_price|total} 천 단위 쉼표, {@code ticket_have} 가진 표, {@code ticket_affordable} 잔액으로 살 수 있는 장수,
 *       {@code ticket_available} 지금 살 수 있는가 (yes/no)</li>
 *   <li>{@code train_state} none 또는 waiting, {@code train_eta} 출발까지 남은 초, {@code train_dest} 도착역</li>
 * </ul>
 */
public final class TrainMenu {
    private static final List<String> KEYS = List.of("ticket_price", "ticket_total", "ticket_have", "ticket_affordable",
            "ticket_available", "train_state", "train_eta", "train_dest");

    private TrainMenu() {
    }

    /** @param quantity 화면에서 고른 장수 */
    public record Tickets(long price, int quantity, int have, Optional<BigDecimal> balance, boolean available) {
    }

    public record Waiting(String destination, int seconds) {
    }

    public static boolean handles(String key) {
        return KEYS.contains(key);
    }

    public static String value(String key, Tickets tickets, Optional<Waiting> waiting) {
        return switch (key) {
            case "ticket_price" -> String.format("%,d", tickets.price());
            case "ticket_total" -> String.format("%,d", tickets.price() * tickets.quantity());
            case "ticket_have" -> String.valueOf(tickets.have());
            case "ticket_affordable" -> tickets.balance().map(balance -> balance.max(BigDecimal.ZERO)
                    .divideToIntegralValue(BigDecimal.valueOf(tickets.price())).toBigInteger().toString()).orElse("0");
            case "ticket_available" -> tickets.available() ? "yes" : "no";
            case "train_state" -> waiting.isPresent() ? "waiting" : "none";
            case "train_eta" -> waiting.map(train -> String.valueOf(train.seconds())).orElse("");
            case "train_dest" -> waiting.map(Waiting::destination).orElse("");
            default -> null;
        };
    }
}
