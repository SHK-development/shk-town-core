package kr.shkworld.shktown.core.market;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 상점 거래의 사전·완료 잔액을 짝지어 이상 징후를 찾는다 (market.md MARKET-DEC-004).
 *
 * <p><b>방향만 본다</b>: 구매인데 잔액이 줄지 않았거나, 판매인데 늘지 않았으면 이상이다. 샌드박스에서 확인한
 * 실패(7.1 T3·T4·T8)는 모두 "거래 완료, 대금 변화 0"이었다. 이 검사는 <b>이상 징후 탐지 수단일 뿐 결제가
 * 정확히 성공했다는 보장이 아니다</b>. 금액이 일부만 빠진 경우는 잡지 못하고, 같은 순간 다른 잔액 변경이 겹치면
 * 오탐할 수 있다(차단 쪽으로 실패).
 *
 * <p>메인 스레드 전용(UltimateShop 거래는 메인 스레드에서 순차 실행). 사전 이벤트 뒤 완료 이벤트가 오지 않는
 * 정상 실패(재고·잔액 부족 등)는 같은 플레이어의 다음 사전 이벤트가 덮어써서 오탐하지 않는다.
 */
public final class TradeMonitor {
    /** Vault 잔액은 double이다. 반올림 잡음보다 크고 최소 화폐 단위(0.01)보다 작다. */
    public static final double EPSILON = 0.005;

    public record Pending(String key, boolean buy, boolean moneyLeg, double before) {}

    public sealed interface Verdict permits Ok, Unchecked, Anomaly {}

    public record Ok(double moved) implements Verdict {}

    public record Unchecked(String reason) implements Verdict {}

    /** 완료 이벤트에 짝이 되는 사전 기록이 없음 (MARKET-RISK-012). 정상 거래에서는 생기지 않는다. */
    public static final String NO_PAIR = "짝이 되는 사전 기록 없음";

    public record Anomaly(String detail) implements Verdict {}

    private final Map<UUID, Pending> pending = new HashMap<>();

    public void before(UUID player, String key, boolean buy, boolean moneyLeg, double balance) {
        pending.put(player, new Pending(key, buy, moneyLeg, balance));
    }

    public Verdict after(UUID player, String key, boolean buy, double balance) {
        var started = pending.remove(player);
        if (started == null || !started.key().equals(key) || started.buy() != buy) {
            return new Unchecked(NO_PAIR);
        }
        return judge(player, started, balance);
    }

    public void forget(UUID player) {
        pending.remove(player);
    }

    static Verdict judge(UUID player, Pending started, double after) {
        if (!started.moneyLeg()) {
            return new Unchecked("Vault 대금 없는 거래");
        }
        boolean moved = started.buy() ? after < started.before() - EPSILON : after > started.before() + EPSILON;
        if (moved) {
            return new Ok(Math.abs(after - started.before()));
        }
        return new Anomaly(String.format(Locale.ROOT,
                "%s 완료인데 잔액이 %s: player=%s 상품=%s 잔액 %.4f -> %.4f",
                started.buy() ? "구매" : "판매", started.buy() ? "줄지 않음" : "늘지 않음",
                player, started.key(), started.before(), after));
    }
}
