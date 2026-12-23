package kr.shkworld.shktown.core.vitals;

/**
 * 수영과 사다리 속도를 %만큼 바꾸는 속성 값. 바닐라에는 "몇 % 빠르게"인 속성이 없어, 바닐라 이동식에서 거꾸로 구한다.
 *
 * <p>물속(26.3 {@code LivingEntity.travelInWater}): 매 틱 가속 a를 더한 뒤 감쇠 s를 곱해 최고 속도가 a / (1 − s)에 비례한다. 효율 e는
 * s를 0.546 쪽으로, a를 0.02에서 걷기 속도 쪽으로 e만큼 당긴다. 땅을 딛지 않으면 e의 절반만 쓴다. 사다리: 매 틱 0.2 − 중력만큼 오른다.
 */
public final class MoveMath {
    private static final double WATER_ACCELERATION = 0.02;
    private static final double WATER_SLOWDOWN = 0.8;
    private static final double WATER_SLOWDOWN_SPRINTING = 0.9;
    private static final double LAND_SLOWDOWN = 0.546;
    private static final double CLIMB = 0.2;
    private static final double GRAVITY = 0.08;

    private MoveMath() {}

    /**
     * 헤엄치는 속도를 percent%만큼 올리는 물속 이동 효율 속성(0~1).
     *
     * @param walkSpeed 지금 이동속도 속성 값 (달리기 포함)
     */
    public static double waterEfficiency(double percent, boolean sprinting, boolean onGround, double walkSpeed) {
        if (percent <= 0) {
            return 0; // 속성이 0 아래로 내려가지 않아 느리게는 할 수 없다
        }
        double slowdown = sprinting ? WATER_SLOWDOWN_SPRINTING : WATER_SLOWDOWN;
        double wanted = waterSpeed(0, slowdown, walkSpeed) * (1 + percent / 100);
        // wanted = (a + (w − a)e) / (1 − s + (s − l)e) 를 e로 푼다
        double divisor = walkSpeed - WATER_ACCELERATION - wanted * (slowdown - LAND_SLOWDOWN);
        double needed = divisor <= 0 ? 1 : (wanted * (1 - slowdown) - WATER_ACCELERATION) / divisor;
        return Math.min(1, needed * (onGround ? 1 : 2));
    }

    /** 효율 e가 실제로 쓰일 때의 최고 속도에 비례하는 값. */
    static double waterSpeed(double efficiency, double slowdown, double walkSpeed) {
        return (WATER_ACCELERATION + (walkSpeed - WATER_ACCELERATION) * efficiency)
                / (1 - slowdown + (slowdown - LAND_SLOWDOWN) * efficiency);
    }

    /** 사다리를 오르는 속도를 percent%만큼 바꾸기 위해 중력에 더할 값. */
    public static double climbGravity(double percent) {
        return -(CLIMB - GRAVITY) * percent / 100;
    }
}
