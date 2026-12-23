package kr.shkworld.shktown.core.vitals;

import java.util.random.RandomGenerator;

/**
 * 버프 값을 판정 수치에 반영하는 순수 계산 (버프 통합표 2026-12-23, core/buffs.md). 버프 값({@link BuffLookup#total})은 %p·%이며,
 * 각 콘텐츠는 판정하는 순간 읽은 값을 이 계산으로 기존 확률·시간에 더하거나 곱한다.
 */
public final class BuffMath {
    /** 만분율 한 단위 = 0.01%p. 생활 직업의 추가 획득 확률이 이 단위로 판정한다. */
    public static final int SCALE = 10_000;

    /** 버림 직전에 더하는 값: 0.1처럼 이진 소수로 딱 떨어지지 않는 값이 한 단위 아래로 버려지지 않게 한다. */
    private static final double ROUNDING = 1e-9;

    private BuffMath() {}

    /** 확률 %p를 만분율로 (반올림, 음수는 0). */
    public static int basisPoints(double percent) {
        return (int) Math.max(0, Math.round(percent * SCALE / 100));
    }

    /** 만분율 확률에 버프 %p를 더한다. 합이 100%를 넘어도 판정(roll &lt; 합)은 항상 성공일 뿐이라 따로 자르지 않는다. */
    public static int addBasisPoints(int baseBasisPoints, double buffPercent) {
        return baseBasisPoints + basisPoints(buffPercent);
    }

    /** buffPercent% 확률 한 번의 판정. 0 이하면 난수를 쓰지 않고 실패한다. */
    public static boolean chance(double buffPercent, RandomGenerator random) {
        int bp = basisPoints(buffPercent);
        return bp > 0 && random.nextInt(SCALE) < bp;
    }

    /**
     * 작업 시간: (기본 − 고정 감소) ÷ (1 + 감소율), 초의 소수점 둘째 자리부터 버린다. 줄이는 효과가 없으면 기본 시간 그대로이고,
     * 감소가 아무리 커도 0.1초는 남는다. 감소율의 합이 음수면(개조의 시간 증가 페널티) 그만큼 길어진다: × (1 + 증가율).
     */
    public static int reducedTicks(int ticks, double cutSeconds, double percent) {
        double cut = Math.max(0, cutSeconds);
        if (cut == 0 && percent == 0) {
            return ticks;
        }
        double left = ticks / 2.0 - cut * 10;
        double tenths = percent >= 0 ? left / (1 + percent / 100) : left * (1 - percent / 100);
        int result = (int) Math.max(1, Math.floor(tenths + ROUNDING)) * 2;
        return percent >= 0 ? Math.min(ticks, result) : result;
    }

    /** 기본값에 상대 증가율(%)의 합을 한 번 곱하고 소수점 이하를 버린다 (경험치, 음식·음료 회복량). */
    public static int increased(int base, double percent) {
        return (int) Math.floor(base * (100 + Math.max(0, percent)) / 100 + ROUNDING);
    }

    /** 줄어드는 비율(%)을 뺀 양 (소모, 낙하 피해). 100%를 넘게 줄여도 0이고, 음수면 그만큼 늘어난다. */
    public static double saved(double base, double percent) {
        return base * Math.max(0, 1 - percent / 100);
    }

    /** 기본 확률(만분율)에 상대 증가율(%)을 곱한다. 기본 10%에 20%면 12%. */
    public static int scaledChance(int basisPoints, double percent) {
        return (int) Math.round(basisPoints * (100 + Math.max(0, percent)) / 100);
    }

    /** 한 번의 공격(근접) 또는 투사체 하나(총기)의 피해: 기본 + 증가량, 소수점 이하를 버린다. */
    public static double damage(double base, double bonus) {
        return bonus > 0 ? Math.floor(base + bonus + ROUNDING) : base;
    }

    /** 제작 성공률(%)에 버프 %p를 더하고 0~100으로 자른다. */
    public static double successRate(double ratePercent, double buffPercent) {
        return Math.max(0, Math.min(100, ratePercent + buffPercent));
    }

    /** 낱개 파괴 확률(%)에서 보호 %p를 빼고 하한 0%로 자른다. */
    public static double protectedDestroy(double destroyPercent, double protectPercent) {
        return Math.max(0, destroyPercent - Math.max(0, protectPercent));
    }
}
