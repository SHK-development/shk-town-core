package kr.shkworld.shktown.core.vitals;

import java.util.random.RandomGenerator;

/**
 * 버프 값을 판정 수치에 반영하는 순수 계산 (요리 명세 COOK-REQ-040~044). 버프 값({@link BuffLookup#total})은 %p·%이며,
 * 각 콘텐츠는 판정하는 순간 읽은 값을 이 계산으로 기존 확률·시간에 더하거나 곱한다.
 */
public final class BuffMath {
    /** 만분율 한 단위 = 0.01%p. 생활 직업의 추가 획득 확률이 이 단위로 판정한다. */
    public static final int SCALE = 10_000;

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

    /** 작업 시간 단축: 시간 × (1 − 단축%/100). 단축은 0~100으로 자르고, 결과는 최소 1틱. */
    public static int shortenedTicks(int ticks, double reducePercent) {
        double factor = 1 - Math.max(0, Math.min(100, reducePercent)) / 100;
        return Math.max(1, (int) Math.round(ticks * factor));
    }

    /** 시간에 곱하는 배율 (1 − 단축%/100), 0~1로 자른다. */
    public static double timeFactor(double reducePercent) {
        return 1 - Math.max(0, Math.min(100, reducePercent)) / 100;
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
