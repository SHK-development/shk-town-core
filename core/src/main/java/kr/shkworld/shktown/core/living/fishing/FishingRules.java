package kr.shkworld.shktown.core.living.fishing;

import kr.shkworld.shktown.core.vitals.BuffMath;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * 낚시 규칙 (docs/specs/living/fishing.md). 서버 시작 시 {@code fishing.yml}을 한 번 읽고 검증한다. 잘못되면 예외를
 * 던져 낚시 모듈만 꺼진다 (다른 생활 직업은 그대로, OPERATIONS-DEC-003 (3)).
 *
 * @param rods        낚시를 허용하는 CraftEngine 낚싯대 ID (FISHING-REQ-014)
 * @param baseWait    CustomFishing config.yml의 고정 대기 틱 (fishing-wait-time.min/max). 등급 보정은 이 값과의 차이
 * @param waitTicks   등급별 대기 틱 (FISHING-REQ-004)
 * @param fish        어종 CraftEngine ID, 순서는 weights와 같다
 * @param weights     등급별 어종 확률(%) (FISHING-REQ-005)
 * @param extras      추가·희귀 아이템 만분율 확률, 독립 판정 (FISHING-REQ-007)
 * @param floatItem   낚시찌 CraftEngine ID (FISHING-REQ-008)
 * @param floatFactor 낚시찌 사용 시 최종 수량 배수
 */
public record FishingRules(Set<String> rods, int baseWait, Map<Integer, Integer> waitTicks, int experience,
                           List<String> fish, Map<Integer, List<Integer>> weights, Map<String, Integer> extras,
                           String floatItem, int floatFactor) {
    public static final int MIN_GRADE = 5;
    public static final int MAX_GRADE = 9;
    public static final int EXTRA_SCALE = 10_000;

    /** 지급할 아이템 하나. amount는 낚시찌 배수까지 적용된 최종 수량이다. */
    public record Reward(String item, int amount) {}

    /** 확률(%, 소수 둘째 자리까지)을 만분율로. 만분율로 나타낼 수 없는 값은 반올림하지 않고 거부한다. */
    public static int basisPoints(String id, double percent) {
        double scaled = percent * 100;
        long rounded = Math.round(scaled);
        if (!(percent >= 0 && percent <= 100) || Math.abs(scaled - rounded) > 1e-6) {
            throw new IllegalArgumentException("낚시 추가 아이템 확률은 0~100%, 소수 둘째 자리까지입니다: " + id + " = " + percent);
        }
        return (int) rounded;
    }

    /** 5급보다 높은 등급(4급 이상)은 5급 규칙을 쓴다. 9급보다 낮은 값은 없다 (라이선스 모델 1~9). */
    public static int clamp(int grade) {
        return Math.min(MAX_GRADE, Math.max(MIN_GRADE, grade));
    }

    /** CustomFishing 대기 효과에 더할 틱 (0 이하). */
    public int waitAdder(int grade) {
        return waitTicks.get(clamp(grade)) - baseWait;
    }

    /** 어종 판정. roll은 0~99. */
    public String fish(int grade, int roll) {
        var values = weights.get(clamp(grade));
        int cumulative = 0;
        for (int i = 0; i < values.size(); i++) {
            cumulative += values.get(i);
            if (roll < cumulative) {
                return fish.get(i);
            }
        }
        throw new IllegalArgumentException("roll은 0~99여야 합니다: " + roll);
    }

    /**
     * 미니게임 성공 1회의 보상 (FISHING-REQ-009 계산 순서): 기본 물고기 1개 → 추가·희귀 아이템 독립 판정(각 1개) →
     * (다른 획득량 증가 효과는 아직 없음) → 낚시찌가 있으면 모든 수량 × floatFactor. 판정 확률은 낚시찌와 무관하다.
     */
    public List<Reward> roll(int grade, boolean withFloat, RandomGenerator random) {
        return roll(grade, withFloat, 0, random);
    }

    /**
     * 버프를 더한 보상 (COOK-REQ-040). 기본 물고기에는 확률이 없으므로 {@code extraBuffPercent}%로 같은 물고기를 1개 더
     * 판정하고(희귀 아이템 판정보다 앞, 낚시찌 배수보다 먼저), 나머지 계산은 {@link #roll(int, boolean, RandomGenerator)}와 같다.
     */
    public List<Reward> roll(int grade, boolean withFloat, double extraBuffPercent, RandomGenerator random) {
        int factor = withFloat ? floatFactor : 1;
        var rewards = new ArrayList<Reward>();
        int base = 1 + (BuffMath.chance(extraBuffPercent, random) ? 1 : 0);
        rewards.add(new Reward(fish(grade, random.nextInt(100)), base * factor));
        for (var extra : extras.entrySet()) {
            if (random.nextInt(EXTRA_SCALE) < extra.getValue()) {
                rewards.add(new Reward(extra.getKey(), factor));
            }
        }
        return List.copyOf(rewards);
    }
}
