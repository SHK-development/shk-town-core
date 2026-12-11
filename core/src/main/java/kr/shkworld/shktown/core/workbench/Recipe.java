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
 */
public record Recipe(String id, String name, String profession, int unlockRank, Map<String, Integer> inputs,
                     Map<String, Integer> outputs, double seconds, double successRate, int successXp, int failureXp,
                     List<FailureRule> failures, long fee, Optional<ToolUse> tool, boolean enabled) {
    public static final int ANY_RANK = Integer.MAX_VALUE;

    public Recipe {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(profession, "profession");
        name = name == null || name.isBlank() ? id : name;
        // 화면의 재료 칸 순서가 설정 순서와 같도록 순서를 보존한다 (Map.copyOf는 실행마다 순서가 바뀐다).
        inputs = Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
        outputs = Collections.unmodifiableMap(new LinkedHashMap<>(outputs));
        failures = List.copyOf(failures);
        tool = Objects.requireNonNull(tool, "tool");
        if (inputs.isEmpty() || outputs.isEmpty()) {
            throw new IllegalArgumentException("레시피 " + id + ": 재료와 결과물이 필요합니다.");
        }
        if (inputs.values().stream().anyMatch(n -> n < 1) || outputs.values().stream().anyMatch(n -> n < 1)) {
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
