package kr.shkworld.shktown.core.workbench;

import java.util.Map;
import java.util.random.RandomGenerator;

/** 성공 판정. 최종 성공률 = 레시피 기본 + 등급 보너스 + 작업대 보너스 (0~100으로 자름). */
public final class CraftRoll {
    private CraftRoll() {}

    public sealed interface Outcome {
        record Success() implements Outcome {}

        /** destroy는 비어 있을 수 있다 (실패했지만 파괴 없음). */
        record Failure(Map<String, Integer> destroy) implements Outcome {}
    }

    public static double successRate(Recipe recipe, double gradeBonus, Station station) {
        return Math.max(0, Math.min(100, recipe.successRate() + gradeBonus + station.successBonus()));
    }

    /** random은 [0,1) 균등 난수원. 성공 판정 한 번, 실패면 결과 판정 한 번을 뽑는다. */
    public static Outcome roll(Recipe recipe, double rate, RandomGenerator random) {
        if (random.nextDouble() * 100 < rate) {
            return new Outcome.Success();
        }
        double pick = random.nextDouble() * 100;
        double cumulative = 0;
        for (var rule : recipe.failures()) {
            cumulative += rule.chance();
            if (pick < cumulative) {
                return new Outcome.Failure(rule.destroy());
            }
        }
        return new Outcome.Failure(Map.of());
    }
}
