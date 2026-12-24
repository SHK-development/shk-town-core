package kr.shkworld.shktown.core.workbench;

import kr.shkworld.shktown.core.vitals.BuffMath;

import java.util.LinkedHashMap;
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

    /** 보상표(재활용)에서 하나라도 얻을 확률(%): 모든 판정이 실패할 확률의 나머지. bonus는 {@link #rollRewards}와 같다. */
    public static double anyRewardRate(Recipe recipe, double bonus) {
        double none = 1;
        for (var reward : recipe.rewards()) {
            none *= Math.pow(1 - rewardChance(reward, bonus) / 100, reward.rolls());
        }
        return (1 - none) * 100;
    }

    private static double rewardChance(Recipe.Reward reward, double bonus) {
        return Math.max(0, Math.min(100, reward.chance() + bonus));
    }

    /**
     * 보상표 판정 (재활용). 보상마다 rolls번, 각각 min(100, chance + bonus)% 독립 판정한다. 보너스는 등급·작업대 %p를
     * 더한 값이고 누적·중복하지 않는다. 결과는 얻은 아이템과 개수(얻은 것만), 비어 있으면 실패다.
     */
    public static Map<String, Integer> rollRewards(Recipe recipe, double bonus, RandomGenerator random) {
        var got = new LinkedHashMap<String, Integer>();
        for (var reward : recipe.rewards()) {
            double chance = rewardChance(reward, bonus);
            for (int i = 0; i < reward.rolls(); i++) {
                if (random.nextDouble() * 100 < chance) {
                    got.merge(reward.item(), 1, Integer::sum);
                }
            }
        }
        return got;
    }

    /**
     * 제작 망치를 이번 판정에서 쓰는가 (CRAFT-REQ-010): 성공하면 항상 1개, 실패하면 {@code failureConsume}% 확률로만 1개.
     * 망치 판정은 재료·성공 판정과 독립이다. 망치가 없는 레시피는 false.
     *
     * @param protectPercent 실패할 때 파괴 확률에서 빼는 버프 %p (하한 0%)
     */
    public static boolean hammerConsumed(Recipe recipe, boolean success, double protectPercent, RandomGenerator random) {
        if (recipe.hammer().isEmpty()) {
            return false;
        }
        return success || random.nextDouble() * 100
                < BuffMath.protectedDestroy(recipe.hammer().get().failureConsume(), protectPercent);
    }

    /** 성공했을 때 실제로 쓰는 재료: 낱개마다 {@code keepPercent}% 확률로 쓰지 않고 남긴다. */
    public static Map<String, Integer> consumed(Map<String, Integer> inputs, double keepPercent, RandomGenerator random) {
        if (keepPercent <= 0) {
            return inputs;
        }
        var used = new LinkedHashMap<String, Integer>();
        inputs.forEach((item, amount) -> {
            int left = 0;
            for (int i = 0; i < amount; i++) {
                if (!BuffMath.chance(keepPercent, random)) {
                    left++;
                }
            }
            if (left > 0) {
                used.put(item, left);
            }
        });
        return used;
    }

    /**
     * random은 [0,1) 균등 난수원. 성공 판정 한 번, 실패면 결과 판정 한 번을 뽑는다. 재료 개당 파괴({@link Recipe#unitDestroy()})
     * 레시피는 실패 시 재료 1개마다 독립으로 뽑아, 파괴된 개수만 돌려준다 (나머지는 그대로 남는다).
     */
    public static Outcome roll(Recipe recipe, double rate, RandomGenerator random) {
        return roll(recipe, rate, 0, random);
    }

    /**
     * 파괴 방지 버프를 반영한 판정 (COOK-REQ-042): 재료 개당 파괴 확률에서 {@code protectPercent}%p를 빼고(하한 0%) 낱개로
     * 판정한다. 파괴 확률이 0이 되면 개수만큼 난수를 뽑지 않는다. 낱개 파괴가 없는 레시피(실패표)는 영향이 없다.
     */
    public static Outcome roll(Recipe recipe, double rate, double protectPercent, RandomGenerator random) {
        if (random.nextDouble() * 100 < rate) {
            return new Outcome.Success();
        }
        double unitDestroy = BuffMath.protectedDestroy(recipe.unitDestroy(), protectPercent);
        if (recipe.unitDestroy() > 0) {
            if (unitDestroy <= 0) {
                return new Outcome.Failure(Map.of());
            }
            var destroy = new LinkedHashMap<String, Integer>();
            recipe.inputs().forEach((item, amount) -> {
                int lost = 0;
                for (int i = 0; i < amount; i++) {
                    if (random.nextDouble() * 100 < unitDestroy) {
                        lost++;
                    }
                }
                if (lost > 0) {
                    destroy.put(item, lost);
                }
            });
            return new Outcome.Failure(destroy);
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
