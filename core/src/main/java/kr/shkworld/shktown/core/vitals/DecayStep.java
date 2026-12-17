package kr.shkworld.shktown.core.vitals;

/**
 * 한 행동의 감소 규칙: 수량이 {@code per}만큼 쌓일 때마다 {@code amount}를 뺀다 (VITAL-REQ-008·009).
 * 예: 달리기 100블록마다 -1 = {@code new DecayStep(100, 1)}.
 *
 * @param per    한 번 빼는 데 필요한 수량 (0보다 커야 한다)
 * @param amount 한 번에 빼는 양 (1 이상 정수)
 */
public record DecayStep(double per, int amount) {
    public DecayStep {
        if (!(per > 0) || Double.isInfinite(per)) {
            throw new IllegalArgumentException("감소 단위(per)는 0보다 큰 수여야 합니다: " + per);
        }
        if (amount < 1) {
            throw new IllegalArgumentException("감소량(amount)은 1 이상의 정수여야 합니다: " + amount);
        }
    }
}
