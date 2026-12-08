package kr.shkworld.shktown.config.living;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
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

    public static FishingRules load(ConfigurationSection config) {
        var rods = Set.copyOf(config.getStringList("rods"));
        if (rods.isEmpty() || rods.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("낚시 설정 rods가 비어 있습니다.");
        }
        int baseWait = config.getInt("wait.base-ticks");
        var waitTicks = new HashMap<Integer, Integer>();
        for (int grade = MIN_GRADE; grade <= MAX_GRADE; grade++) {
            int ticks = config.getInt("wait.ticks." + grade);
            if (ticks < 1 || ticks > baseWait) {
                throw new IllegalArgumentException("낚시 " + grade + "급 대기 틱은 1 이상 base-ticks(" + baseWait
                        + ") 이하여야 합니다: " + ticks);
            }
            waitTicks.put(grade, ticks);
        }
        int experience = config.getInt("catch.xp-per-catch");
        if (experience < 1) {
            throw new IllegalArgumentException("낚시 catch.xp-per-catch는 1 이상이어야 합니다.");
        }
        var fish = config.getStringList("catch.ids");
        if (fish.isEmpty() || fish.stream().anyMatch(String::isBlank) || Set.copyOf(fish).size() != fish.size()) {
            throw new IllegalArgumentException("낚시 catch.ids가 비어 있거나 중복됩니다.");
        }
        var weights = new HashMap<Integer, List<Integer>>();
        for (int grade = MIN_GRADE; grade <= MAX_GRADE; grade++) {
            var values = config.getIntegerList("catch.weights." + grade);
            if (values.size() != fish.size() || values.stream().anyMatch(v -> v < 0 || v > 100)
                    || values.stream().mapToInt(Integer::intValue).sum() != 100) {
                throw new IllegalArgumentException("낚시 " + grade + "급 어종 확률은 어종 수만큼, 합 100이어야 합니다.");
            }
            weights.put(grade, List.copyOf(values));
        }
        var extras = new LinkedHashMap<String, Integer>();
        var extraSection = config.getConfigurationSection("catch.extras");
        if (extraSection != null) {
            for (String id : extraSection.getKeys(false)) {
                extras.put(id, basisPoints(id, extraSection.getDouble(id)));
            }
        }
        String floatItem = config.getString("float.item", "");
        int floatFactor = config.getInt("float.multiplier");
        if (floatItem.isBlank() || floatFactor < 1) {
            throw new IllegalArgumentException("낚시 float.item과 float.multiplier(1 이상)가 필요합니다.");
        }
        return new FishingRules(rods, baseWait, Map.copyOf(waitTicks), experience, List.copyOf(fish),
                Map.copyOf(weights), java.util.Collections.unmodifiableMap(extras), floatItem, floatFactor);
    }

    /** 확률(%, 소수 둘째 자리까지)을 만분율로. 만분율로 나타낼 수 없는 값은 반올림하지 않고 거부한다. */
    static int basisPoints(String id, double percent) {
        double scaled = percent * 100;
        long rounded = Math.round(scaled);
        if (!(percent >= 0 && percent <= 100) || Math.abs(scaled - rounded) > 1e-6) {
            throw new IllegalArgumentException("낚시 추가 아이템 확률은 0~100%, 소수 둘째 자리까지입니다: " + id + " = " + percent);
        }
        return (int) rounded;
    }

    /** 5급보다 높은 등급(4급 이상)은 5급 규칙을 쓴다. 9급보다 낮은 값은 없다 (라이선스 모델 1~9). */
    static int clamp(int grade) {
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
        int factor = withFloat ? floatFactor : 1;
        var rewards = new ArrayList<Reward>();
        rewards.add(new Reward(fish(grade, random.nextInt(100)), factor));
        for (var extra : extras.entrySet()) {
            if (random.nextInt(EXTRA_SCALE) < extra.getValue()) {
                rewards.add(new Reward(extra.getKey(), factor));
            }
        }
        return List.copyOf(rewards);
    }
}
