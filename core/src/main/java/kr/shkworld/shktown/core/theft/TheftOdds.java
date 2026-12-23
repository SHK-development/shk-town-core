package kr.shkworld.shktown.core.theft;

import kr.shkworld.shktown.core.license.ProfessionalGrade;

import java.util.random.RandomGenerator;

/**
 * 절도 성공률 (절도 기획서 §3.다): 기본 70%에 등급마다 +3%p. 락픽 개방과 실제 절도는 같은 확률을 쓰고 서로 독립 판정한다.
 *
 * @param basePercent 3급 성공률
 * @param stepPercent 한 등급 오를 때마다 더하는 %p
 */
public record TheftOdds(double basePercent, double stepPercent) {
    public TheftOdds {
        if (!(basePercent >= 0 && basePercent <= 100) || !(stepPercent >= 0 && basePercent + 4 * stepPercent <= 100)) {
            throw new IllegalArgumentException("성공률은 0~100%여야 합니다: base=" + basePercent + ", step=" + stepPercent);
        }
    }

    public double percent(ProfessionalGrade grade) {
        return basePercent + stepPercent * (ProfessionalGrade.GRADE_3.number() - grade.number());
    }

    /** @param bonus 성공률에 더하는 버프 %p */
    public boolean roll(ProfessionalGrade grade, double bonus, RandomGenerator random) {
        return random.nextDouble() * 100 < percent(grade) + bonus;
    }
}
