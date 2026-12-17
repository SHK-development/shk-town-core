package kr.shkworld.shktown.core.health;

/**
 * 기절 규칙 값 (의료대원 기획서 3.바 d, 정리표 「데미지 밸런스」 C5).
 *
 * @param health 기절할 때 주는 별도의 기절 체력 (C5 = 20)
 */
public record FaintRules(double health, long withMedicsMillis, long withoutMedicsMillis, long minGraceMillis) {
    public FaintRules {
        if (!(health > 0) || withoutMedicsMillis <= 0 || withMedicsMillis < withoutMedicsMillis || minGraceMillis <= 0) {
            throw new IllegalArgumentException("기절 규칙 값이 올바르지 않습니다: 체력 " + health + ", 시간 " + withMedicsMillis
                    + "/" + withoutMedicsMillis + ", 유예 " + minGraceMillis);
        }
    }
}
