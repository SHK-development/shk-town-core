package kr.shkworld.shktown.core.vitals;

/**
 * 버프가 바꾸는 판정. 버프 통합표(2026-12-23)의 한 행이 상수 하나이고 {@link #number()}가 그 번호다. 콘텐츠는 이 값을 직접
 * 더하지 않고 {@link WorkBuffs}(콘텐츠별 합)나 {@link BuffLookup#total}(능력치)로 읽는다.
 *
 * <p>값의 단위는 이름의 앞부분을 따른다.
 * <ul>
 *   <li>CUT_: 고정으로 줄이는 시간(초)</li>
 *   <li>WORKTIME_·FISH_WAIT: 시간 감소율(%). 고정 감소 뒤 (1 + 합)으로 나눈다</li>
 *   <li>EXTRA_·DOUBLE_·KEEP_: 확률(%). 추가 획득·2배 획득·소모 방지</li>
 *   <li>SUCCESS_·PROTECT_: 더하거나 빼는 확률(%p). 성공률 증가·파괴 확률 감소</li>
 *   <li>XP_·BYPRODUCT_·RESTORE_: 기본값에 대한 증가율(%)</li>
 *   <li>SAVE_·_GUARD: 줄어드는 비율(%). 소모·낙하 피해</li>
 *   <li>_SPEED·BREATH·KNOCKBACK: 기본값에 대한 증가율(%)</li>
 *   <li>MAX_·SPEED·REGEN·DAMAGE_: 그대로 더하는 값</li>
 * </ul>
 *
 * <p>74번부터는 통합표에 없고 개조서·인첸트 목록(2026-12-24, enchant-mod.md 5절)이 더한 효과다. 페널티는 같은 효과의 음수로 적는다.
 *
 * <p>16번(농작물 성장시간)은 식이 검토 중이라 없다. 65번(총기 공격력)과 66번(수리)은 종류만 있고 쓸 기능(총기 피해,
 * 의류·악세사리 수리)이 아직 없어 읽는 곳이 없다.
 */
public enum BuffEffect {
    CUT_WOOD(1), WORKTIME_WOOD(2), EXTRA_WOOD(3), DOUBLE_WOOD(4),
    CUT_MINE(5), WORKTIME_MINE(6), EXTRA_MINE(7), DOUBLE_MINE(8),
    CUT_FISH(9), FISH_WAIT(10), EXTRA_FISH(11), DOUBLE_FISH(12),
    EXTRA_FARM(13), DOUBLE_FARM(14), KEEP_SEED(15),
    EXTRA_SLAUGHTER(17), DOUBLE_SLAUGHTER(18), XP_SLAUGHTER(19), BYPRODUCT_SLAUGHTER(20),

    SUCCESS_CRAFT(21), PROTECT_CRAFT(22), EXTRA_CRAFT(23), DOUBLE_CRAFT(24), WORKTIME_CRAFT(25), PROTECT_HAMMER(26),
    KEEP_CRAFT(27),
    /** PROCESS = 목공(가공) */
    SUCCESS_PROCESS(28), PROTECT_PROCESS(29), EXTRA_PROCESS(30), DOUBLE_PROCESS(31), WORKTIME_PROCESS(32), KEEP_PROCESS(33),
    SUCCESS_SMELT(34), PROTECT_SMELT(35), EXTRA_SMELT(36), DOUBLE_SMELT(37), WORKTIME_SMELT(38), KEEP_SMELT(39),
    DOUBLE_RECYCLE(40), WORKTIME_RECYCLE(41),
    EXTRA_COOKING(42), DOUBLE_COOKING(43), CUT_COOKING(44), WORKTIME_COOKING(45), SUCCESS_COOKING(46), PROTECT_COOKING(47),
    SUCCESS_THEFT(48), EXTRA_THEFT(49), DOUBLE_THEFT(50), WORKTIME_THEFT(51),
    EXTRA_APPRAISAL(52), DOUBLE_APPRAISAL(53), SUCCESS_APPRAISAL(54), PROTECT_MAGNIFIER(55), PROTECT_APPRAISAL(56),

    MAX_HEALTH(57), SPEED(58), MAX_HUNGER(59), MAX_THIRST(60), RESTORE_HUNGER(61), RESTORE_THIRST(62), REGEN(63),
    DAMAGE_MELEE(64), DAMAGE_GUN(65),
    /** 수리 성공률(%p). 의류·악세사리 수리가 쓴다. 도구 수리에 적용할지는 수리 스테이션 기획 개정 때 정한다 */
    SUCCESS_REPAIR(66),

    /** 생활 라이센스 전체, 전문 라이센스 전체, 모든 라이센스의 경험치 */
    XP_LIFE(67), XP_PROFESSIONAL(68), XP_ALL(69),
    /** 생활 5종 전체 */
    EXTRA_LIFE(70), DOUBLE_LIFE(71),
    /** 채집(벌목·채광·낚시) 전체 */
    CUT_GATHER(72), WORKTIME_GATHER(73),

    /** 휴대 장비를 주손에 든 동안의 이동속도 */
    HELD_SPEED(74),
    /** 수면에서 헤엄치는 속도와 물속에서 움직이는 속도 */
    SWIM_SPEED(75), DIVE_SPEED(76),
    /** 물속에서 숨을 참는 시간 */
    BREATH(77),
    /** 사다리·덩굴 오르기, 웅크리고 걷기, 뒤로 걷기 */
    CLIMB_SPEED(78), SNEAK_SPEED(79), BACK_SPEED(80),
    /** 배고픔·갈증 소모 감소 */
    SAVE_HUNGER(81), SAVE_THIRST(82),
    FALL_GUARD(83),
    /** 맨손 공격만. 근접 전체는 {@link #DAMAGE_MELEE} */
    DAMAGE_FIST(84),
    /** 근접 공격이 상대를 밀치는 거리 */
    KNOCKBACK(85),
    /** 도구를 쓸 때 내구도가 줄지 않을 확률 */
    KEEP_DURABILITY(86);

    private final int number;

    BuffEffect(int number) {
        this.number = number;
    }

    /** 버프 통합표 번호. */
    public int number() {
        return number;
    }
}
