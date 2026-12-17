package kr.shkworld.shktown.core.health;

/**
 * 회복 수단 하나 (정리표 「체력 회복」). 실제 회복은 {@code capRatio × 최대 체력}에서 멈춘다.
 *
 * @param total   1회 사용 총 회복량. 음수면 상한까지 전부 (119 주사기)
 * @param seconds 나눠 회복하는 시간. 0이면 즉시
 */
public record HealRule(double capRatio, double total, int seconds) {
    public HealRule {
        if (!(capRatio > 0 && capRatio <= 1) || seconds < 0 || total == 0 || Double.isNaN(total)) {
            throw new IllegalArgumentException("회복 수단 값이 올바르지 않습니다: 상한 " + capRatio + ", 양 " + total + ", 초 " + seconds);
        }
    }

    public double cap(int max) {
        return capRatio * max;
    }

    /** 지금 값에 이 회복을 한 번(또는 한 조각) 더한 값. 상한을 이미 넘었으면 그대로 (깎지 않는다). */
    public static double heal(double current, double amount, double cap) {
        if (current >= cap) {
            return current;
        }
        return Math.min(cap, current + amount);
    }
}
