package kr.shkworld.shktown.core.workbench;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 작업대 레시피 (공통 생산 엔진). 목공·제련·제작·요리·재활용이 같은 형식을 쓴다. 수치는 모두 설정에서 온다.
 *
 * @param profession 이 레시피를 쓰는 콘텐츠(라이선스 ID와 같다, 예: woodworking)
 * @param unlockRank 해금 등급 번호(작을수록 높은 등급, 전문 3급=5). 플레이어 등급 번호가 이 값 이하여야 한다.
 *                   {@link #ANY_RANK}이면 라이선스만 있으면 된다(정제점토).
 * @param seconds    한 번 생산에 걸리는 시간(초)
 * @param successRate 기본 성공률(%, 0~100)
 * @param failures   실패 시 결과 후보. chance(%)의 합이 100보다 작으면 나머지 확률로 아무것도 파괴하지 않는다.
 * @param fee        한 번 생산할 때 내는 이용료(원). 0이면 받지 않는다.
 * @param rewards    보상표(재활용). 비어 있지 않으면 성공률·실패 결과·고정 결과물 대신 보상마다 독립 판정하고, 재료는
 *                   결과와 관계없이 모두 소모한다. 하나라도 얻으면 성공이다 (재활용 기획서 바·자).
 * @param unitDestroy 실패 시 투입 재료 개당 파괴 확률(%). 0보다 크면 {@code failures} 대신 재료 1개마다 독립 판정해 파괴하고
 *                    나머지는 그대로 둔다 (목공·제련 개정 12-16, 결정 D-007: 개당 20% 파괴/80% 반환).
 * @param hammer     제작의 망치: 한 번 생산할 때 인벤토리에서 1개 소모하며, 실패하면 일정 확률로만 소모한다
 *                   (제작 기획서 CRAFT-REQ-010). 도구 내구도({@code tool})와 함께 쓸 수 없다.
 * @param returns    성공했을 때 결과물에 더해 돌려주는 아이템 (취사용 스토브가 메인·곁들임에 붙은 그릇을 돌려줄 때, COOK-REQ-012).
 *                   재료로 소모되지 않고 따로 지급하며, 실패하면 주지 않는다. 결과물과 같은 아이템이면 합쳐 준다.
 * @param blueprint  필요한 도면 아이템 ID. 있으면 인벤토리에서 이 도면을 찾아 쓴다: 성공하면 소모하고, 실패하면 남은
 *                   기회를 1 줄인다 (CRAFT-REQ-014·017, {@link Blueprints}). 규칙 수치는 직업 설정이 정한다.
 */
public record Recipe(String id, String name, String profession, int unlockRank, Map<String, Integer> inputs,
                     Map<String, Integer> outputs, double seconds, double successRate, int successXp, int failureXp,
                     List<FailureRule> failures, long fee, Optional<ToolUse> tool, boolean enabled,
                     List<Reward> rewards, double unitDestroy, Optional<Hammer> hammer, Optional<String> blueprint,
                     Map<String, Integer> returns) {
    public static final int ANY_RANK = Integer.MAX_VALUE;

    /** 성공 시 따로 돌려주는 아이템이 없는 레시피. */
    public Recipe(String id, String name, String profession, int unlockRank, Map<String, Integer> inputs,
                  Map<String, Integer> outputs, double seconds, double successRate, int successXp, int failureXp,
                  List<FailureRule> failures, long fee, Optional<ToolUse> tool, boolean enabled, List<Reward> rewards,
                  double unitDestroy, Optional<Hammer> hammer, Optional<String> blueprint) {
        this(id, name, profession, unlockRank, inputs, outputs, seconds, successRate, successXp, failureXp, failures, fee,
                tool, enabled, rewards, unitDestroy, hammer, blueprint, Map.of());
    }

    /** 고정 결과물 레시피 (목공·제련·제작). */
    public Recipe(String id, String name, String profession, int unlockRank, Map<String, Integer> inputs,
                  Map<String, Integer> outputs, double seconds, double successRate, int successXp, int failureXp,
                  List<FailureRule> failures, long fee, Optional<ToolUse> tool, boolean enabled) {
        this(id, name, profession, unlockRank, inputs, outputs, seconds, successRate, successXp, failureXp, failures, fee,
                tool, enabled, List.of(), 0);
    }

    /** 보상표 레시피 (재활용). */
    public Recipe(String id, String name, String profession, int unlockRank, Map<String, Integer> inputs,
                  Map<String, Integer> outputs, double seconds, double successRate, int successXp, int failureXp,
                  List<FailureRule> failures, long fee, Optional<ToolUse> tool, boolean enabled, List<Reward> rewards) {
        this(id, name, profession, unlockRank, inputs, outputs, seconds, successRate, successXp, failureXp, failures, fee,
                tool, enabled, rewards, 0);
    }

    /** 재료 개당 파괴가 있는 레시피 (목공·제련). 망치·도면은 쓰지 않는다. */
    public Recipe(String id, String name, String profession, int unlockRank, Map<String, Integer> inputs,
                  Map<String, Integer> outputs, double seconds, double successRate, int successXp, int failureXp,
                  List<FailureRule> failures, long fee, Optional<ToolUse> tool, boolean enabled, List<Reward> rewards,
                  double unitDestroy) {
        this(id, name, profession, unlockRank, inputs, outputs, seconds, successRate, successXp, failureXp, failures, fee,
                tool, enabled, rewards, unitDestroy, Optional.empty(), Optional.empty());
    }

    public Recipe {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(profession, "profession");
        name = name == null || name.isBlank() ? id : name;
        // 화면의 재료 칸 순서가 설정 순서와 같도록 순서를 보존한다 (Map.copyOf는 실행마다 순서가 바뀐다).
        inputs = Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
        outputs = Collections.unmodifiableMap(new LinkedHashMap<>(outputs));
        returns = Collections.unmodifiableMap(new LinkedHashMap<>(returns));
        failures = List.copyOf(failures);
        tool = Objects.requireNonNull(tool, "tool");
        rewards = List.copyOf(rewards);
        hammer = Objects.requireNonNull(hammer, "hammer");
        blueprint = Objects.requireNonNull(blueprint, "blueprint");
        if (blueprint.isPresent() && blueprint.get().isBlank()) {
            throw new IllegalArgumentException("레시피 " + id + ": 도면 아이템 ID가 비어 있습니다.");
        }
        if (hammer.isPresent() && tool.isPresent()) {
            throw new IllegalArgumentException("레시피 " + id + ": 망치와 도구 내구도(tool)를 함께 쓸 수 없습니다.");
        }
        if ((hammer.isPresent() || blueprint.isPresent()) && !rewards.isEmpty()) {
            throw new IllegalArgumentException("레시피 " + id + ": 보상표 레시피에는 망치·도면을 쓰지 않습니다.");
        }
        if (inputs.isEmpty() || (outputs.isEmpty() && rewards.isEmpty())) {
            throw new IllegalArgumentException("레시피 " + id + ": 재료와 결과물(또는 보상표)이 필요합니다.");
        }
        if (!rewards.isEmpty() && (!outputs.isEmpty() || !failures.isEmpty())) {
            throw new IllegalArgumentException("레시피 " + id + ": 보상표 레시피에는 outputs·failure를 함께 쓸 수 없습니다.");
        }
        if (!(unitDestroy >= 0 && unitDestroy <= 100)) {
            throw new IllegalArgumentException("레시피 " + id + ": 재료 개당 파괴 확률은 0~100이어야 합니다.");
        }
        if (unitDestroy > 0 && (!failures.isEmpty() || !rewards.isEmpty())) {
            throw new IllegalArgumentException("레시피 " + id + ": failure-unit-destroy는 failure 목록·보상표와 함께 쓸 수 없습니다.");
        }
        if (inputs.values().stream().anyMatch(n -> n < 1) || outputs.values().stream().anyMatch(n -> n < 1)
                || returns.values().stream().anyMatch(n -> n < 1)) {
            throw new IllegalArgumentException("레시피 " + id + ": 수량은 1 이상이어야 합니다.");
        }
        if (!(seconds > 0) || seconds > 3600) {
            throw new IllegalArgumentException("레시피 " + id + ": 생산 시간은 0초 초과 3600초 이하여야 합니다.");
        }
        if (successRate < 0 || successRate > 100) {
            throw new IllegalArgumentException("레시피 " + id + ": 성공률은 0~100이어야 합니다.");
        }
        if (successXp < 0 || failureXp < 0 || fee < 0) {
            throw new IllegalArgumentException("레시피 " + id + ": 경험치·이용료는 음수일 수 없습니다.");
        }
        double total = failures.stream().mapToDouble(FailureRule::chance).sum();
        if (total > 100.0001) {
            throw new IllegalArgumentException("레시피 " + id + ": 실패 결과 확률 합이 100을 넘습니다.");
        }
        for (var rule : failures) {
            for (var entry : rule.destroy().entrySet()) {
                if (entry.getValue() > inputs.getOrDefault(entry.getKey(), 0)) {
                    throw new IllegalArgumentException("레시피 " + id + ": 실패 시 파괴 수량이 재료 수량보다 많습니다 ("
                            + entry.getKey() + ").");
                }
            }
        }
    }

    public boolean rewardTable() {
        return !rewards.isEmpty();
    }

    /** 화면 아이콘으로 쓸 아이템: 보상표(재활용)면 분해 대상(첫 재료), 아니면 첫 결과물. */
    public String iconItem() {
        return rewards.isEmpty() ? outputs.keySet().iterator().next() : inputs.keySet().iterator().next();
    }

    /** 한 번에 받을 수 있는 최대 결과물 (공간 확인용). 보상표면 아이템별 판정 횟수 합, 아니면 고정 결과물. */
    public Map<String, Integer> maxOutputs() {
        if (rewards.isEmpty()) {
            return outputs;
        }
        var max = new LinkedHashMap<String, Integer>();
        rewards.forEach(r -> max.merge(r.item(), r.rolls(), Integer::sum));
        return Collections.unmodifiableMap(max);
    }

    /**
     * 성공했을 때 지급하는 모든 아이템: 결과물({@link #maxOutputs()})에 {@link #returns}를 더한 것. 공간 확인과 지급이 같은 값을
     * 쓰게 한다. 같은 아이템은 합친다.
     */
    public Map<String, Integer> successItems() {
        if (returns.isEmpty()) {
            return maxOutputs();
        }
        var all = new LinkedHashMap<>(maxOutputs());
        returns.forEach((item, amount) -> all.merge(item, amount, Integer::sum));
        return Collections.unmodifiableMap(all);
    }

    public boolean unlockedFor(int rank) {
        return unlockRank == ANY_RANK || rank <= unlockRank;
    }

    /** 실패 결과 한 가지: chance(%) 확률로 destroy의 재료를 파괴한다. */
    public record FailureRule(double chance, Map<String, Integer> destroy) {
        public FailureRule {
            destroy = Map.copyOf(destroy);
            if (chance < 0 || chance > 100) {
                throw new IllegalArgumentException("실패 결과 확률은 0~100이어야 합니다.");
            }
            if (destroy.values().stream().anyMatch(n -> n < 0)) {
                throw new IllegalArgumentException("파괴 수량은 음수일 수 없습니다.");
            }
        }
    }

    /** 보상 한 가지: chance(%)로 rolls번 독립 판정하고, 성공할 때마다 item 1개. */
    public record Reward(String item, double chance, int rolls) {
        public Reward {
            Objects.requireNonNull(item, "item");
            if (!(chance >= 0 && chance <= 100)) {
                throw new IllegalArgumentException("보상 확률은 0~100이어야 합니다: " + item);
            }
            if (rolls < 1 || rolls > 64) {
                throw new IllegalArgumentException("보상 판정 횟수는 1~64여야 합니다: " + item);
            }
        }
    }

    /**
     * 제작용 망치. 성공하면 1개를 쓰고, 실패하면 {@code failureConsume}% 확률로만 1개를 쓴다 (나머지는 그대로 남는다).
     *
     * @param item           망치 아이템 ID (등급이 다른 망치로 대신할 수 없다)
     * @param failureConsume 실패 시 망치가 소모될 확률(%, 0~100)
     */
    public record Hammer(String item, double failureConsume) {
        public Hammer {
            Objects.requireNonNull(item, "item");
            if (item.isBlank()) {
                throw new IllegalArgumentException("망치 아이템 ID가 비어 있습니다.");
            }
            if (!(failureConsume >= 0 && failureConsume <= 100)) {
                throw new IllegalArgumentException("망치 실패 소모 확률은 0~100이어야 합니다.");
            }
        }
    }

    /** 생산에 필요한 도구(인벤토리에 있어야 한다)와 한 번 생산할 때 줄어드는 내구도. */
    public record ToolUse(String item, int durability) {
        public ToolUse {
            Objects.requireNonNull(item, "item");
            if (durability < 0) {
                throw new IllegalArgumentException("도구 내구도 소모는 음수일 수 없습니다.");
            }
        }
    }
}
