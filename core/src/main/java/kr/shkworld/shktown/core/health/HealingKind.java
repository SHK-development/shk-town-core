package kr.shkworld.shktown.core.health;

/**
 * 치료 아이템 한 종류 (VITAL-REQ-005). 회복량·상한·지속 시간은 {@link HealRule}(health.yml {@code heals:}, 정리표 「체력 회복」)이고,
 * 사용 시간만 이 클래스가 더한다.
 *
 * @param name       health.yml {@code heals:}의 키 (bandage, first_aid_kit, syringe, ems_syringe)
 * @param rule       회복 규칙. {@code seconds > 0}이면 그 시간 동안 나눠 회복하는 지속 회복, 0이면 즉시 회복
 * @param useSeconds 아이템을 쓰는 데 드는 시간 (붕대 4, 구급상자 8, 주사기 4)
 */
public record HealingKind(String name, HealRule rule, double useSeconds) {
    public HealingKind {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("치료 아이템 이름이 비었습니다.");
        }
        if (useSeconds < 0 || Double.isNaN(useSeconds)) {
            throw new IllegalArgumentException("치료 아이템 " + name + ": 사용 시간은 0 이상이어야 합니다: " + useSeconds);
        }
        if (rule.seconds() > 0 && rule.total() <= 0) {
            throw new IllegalArgumentException("치료 아이템 " + name + ": 지속 회복은 총량이 양수여야 합니다.");
        }
    }

    /** 일정 시간 나눠 회복하는가 (붕대·구급상자). */
    public boolean overTime() {
        return rule.seconds() > 0;
    }

    /** 지속 회복의 초당 회복량 (붕대 2, 구급상자 4). */
    public double ratePerSecond() {
        return rule.total() / rule.seconds();
    }

    /**
     * 이 회복이 멈추는 체력. 최대보다 낮은 상한(70%)은 <b>기본 최대 체력</b> 기준으로 고정한다: 최대 체력이 늘어도 70은 그대로다
     * (VITAL-REQ-007). 상한이 100%인 주사기는 지금 최대 체력까지다.
     */
    public double cap(int baseMax, int max) {
        return rule.capRatio() >= 1 ? max : rule.cap(baseMax);
    }

    /** 상한과 같다고 보는 오차. 지속 회복이 부동소수 누적으로 상한 바로 아래에 멈춰도 다시 쓰지 않게 한다. */
    private static final double EPS = 1e-9;

    /** 지금 쓸 수 있는가: 체력이 상한 미만일 때만 (붕대·구급상자 70 미만, 주사기는 가득이 아닐 때). */
    public boolean usable(double current, int baseMax, int max) {
        return current < cap(baseMax, max) - EPS;
    }

    /** 즉시 회복 아이템을 쓴 뒤의 체력. 총량이 음수면 상한까지 전부. 상한을 이미 넘었으면 그대로. */
    public double instant(double current, int baseMax, int max) {
        double cap = cap(baseMax, max);
        return rule.total() < 0 ? Math.max(current, cap) : HealRule.heal(current, rule.total(), cap);
    }
}
