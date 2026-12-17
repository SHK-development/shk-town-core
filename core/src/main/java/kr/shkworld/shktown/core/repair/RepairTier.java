package kr.shkworld.shktown.core.repair;

/**
 * 남은 내구도 비율 구간 (repair.md 1.3). 화면 반올림 전 비율로 정한다: 정수 곱셈으로 비교해 나눗셈 오차를 없앤다.
 * 최대 내구도(100%)는 수리 대상이 아니므로 구간이 없다 ({@link #of}가 null).
 */
public enum RepairTier {
    GREEN, YELLOW, RED, BLACK;

    /**
     * @param greenMin  초록 하한(%), 이 비율 이상이고 100% 미만이면 초록
     * @param yellowMin 노랑 하한(%), 이 비율 이상이면 노랑, 그 아래 0% 초과는 빨강, 0은 검정(고장)
     * @return 구간. 이미 최대 내구도 이상이면 null (수리 대상 아님)
     */
    public static RepairTier of(long current, long max, int greenMin, int yellowMin) {
        if (max <= 0) {
            throw new IllegalArgumentException("최대 내구도는 1 이상이어야 합니다: " + max);
        }
        if (current >= max) {
            return null;
        }
        if (current <= 0) {
            return BLACK;
        }
        if (current * 100 >= (long) greenMin * max) {
            return GREEN;
        }
        if (current * 100 >= (long) yellowMin * max) {
            return YELLOW;
        }
        return RED;
    }

    /** 설정 키 (fees.green 등). */
    public String key() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
