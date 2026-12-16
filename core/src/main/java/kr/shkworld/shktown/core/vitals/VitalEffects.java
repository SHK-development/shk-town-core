package kr.shkworld.shktown.core.vitals;

import java.util.Map;
import java.util.Optional;

/**
 * 0인 능력치들이 함께 만드는 효과. 감속은 가장 큰 것 하나만 적용하고(배고픔·목마름이 동시에 0이어도 두 배로 느려지지 않는다),
 * 달리기·작업 불가는 하나라도 막으면 막는다. 막은 능력치 중 설정 순서가 가장 앞선 것의 이름으로 안내한다.
 *
 * @param speed        이동 속도 배율 변화 (0이면 감속 없음)
 * @param sprintBlock  달리기를 막는 능력치
 * @param workBlock    생활 작업을 막는 능력치
 */
public record VitalEffects(double speed, Optional<VitalRules> sprintBlock, Optional<VitalRules> workBlock) {
    public static final VitalEffects NONE = new VitalEffects(0, Optional.empty(), Optional.empty());

    /**
     * @param rules  능력치 규칙 (설정 순서)
     * @param levels 능력치 ID → 값. 없는 능력치는 아직 읽지 않은 것이라 효과가 없다
     */
    public static VitalEffects of(Iterable<VitalRules> rules, Map<String, VitalLevel> levels) {
        double speed = 0;
        VitalRules sprint = null;
        VitalRules work = null;
        for (var rule : rules) {
            var level = levels.get(rule.id());
            if (level == null || !level.empty()) {
                continue;
            }
            speed = Math.min(speed, rule.empty().speed());
            if (sprint == null && rule.empty().blockSprint()) {
                sprint = rule;
            }
            if (work == null && rule.empty().blockWork()) {
                work = rule;
            }
        }
        return new VitalEffects(speed, Optional.ofNullable(sprint), Optional.ofNullable(work));
    }

    public boolean any() {
        return speed < 0 || sprintBlock.isPresent() || workBlock.isPresent();
    }
}
