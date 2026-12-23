package kr.shkworld.shktown.core.equipment;

import java.util.random.RandomGenerator;

import kr.shkworld.shktown.core.equipment.EquipmentRules.Result;

/**
 * 개조 한 번의 규칙 (ENCH-REQ-022~024).
 *
 * @param seconds     한 번에 걸리는 시간(초)
 * @param tries       새 개조서의 시도 횟수
 * @param successRate 기본 성공률(%)
 * @param boosterRate 촉진제 1개가 더하는 성공률(%p)
 * @param boosterMax  한 번에 쓰는 최대 촉진제
 * @param wearRate    실패했을 때 최대 내구도 1이 줄어들 확률(%)
 */
public record ModRules(int seconds, int tries, double successRate, double boosterRate, int boosterMax, double wearRate) {
    public ModRules {
        if (seconds < 0 || tries < 1 || boosterMax < 0 || !(boosterRate >= 0) || !(successRate >= 0 && successRate <= 100)
                || !(wearRate >= 0 && wearRate <= 100)) {
            throw new IllegalArgumentException("개조 규칙의 값이 범위를 벗어났습니다.");
        }
    }

    /** 화면 표시와 판정이 함께 쓰는 성공률(%). */
    public double rate(int boosters) {
        return Math.min(100, successRate + boosterRate * Math.clamp(boosters, 0, boosterMax));
    }

    /** 한 번 판정한다. 난수는 성공 여부에 하나, 실패했을 때만 최대 내구도 감소에 하나를 쓴다. */
    public Result roll(int boosters, RandomGenerator random) {
        if (random.nextDouble() * 100 < rate(boosters)) {
            return Result.SUCCESS;
        }
        return random.nextDouble() * 100 < wearRate ? Result.WORN : Result.KEPT;
    }
}
