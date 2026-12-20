package kr.shkworld.shktown.core.workbench;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 요리 조리대 화면에 올려놓은 재료가 지금 어떤 상태인지 (COOK-REQ-011·012). 플레이어는 레시피를 고르지 않고 재료를 올리므로,
 * 화면은 이 진단으로 "무엇이 만들어지는지, 안 되면 왜 안 되는지"를 알려 준다. 판단만 하고 아무것도 바꾸지 않는다.
 *
 * <p>맞는 레시피를 찾는 규칙은 {@link RecipeMatch}를 그대로 쓴다. 맞는 것이 없을 때만 가장 가까운 레시피를 찾아 안내한다.
 */
public sealed interface BenchDiagnosis {
    /** 아무것도 올리지 않았다. */
    record Empty() implements BenchDiagnosis {}

    /** 이 재료로 만들 수 있다 (지금 만들 수 있는 등급이다). */
    record Ready(Recipe recipe) implements BenchDiagnosis {}

    /** 재료는 맞지만 이 플레이어는 아직 만들 수 없는 레시피다 (등급 부족). */
    record Locked(Recipe recipe) implements BenchDiagnosis {}

    /** 올린 재료가 모두 이 레시피의 재료인데 모자란다. {@code missing}은 더 필요한 ID와 수량 (레시피 재료 순서). */
    record NeedMore(Recipe recipe, Map<String, Integer> missing) implements BenchDiagnosis {}

    /** 이 레시피의 재료는 갖췄지만 레시피에 없는 재료가 섞여 있다. {@code extra}는 빼야 하는 재료 ID. */
    record Surplus(Recipe recipe, Set<String> extra) implements BenchDiagnosis {}

    /** 올린 재료로 만들 수 있는 레시피가 없다. */
    record NoRecipe() implements BenchDiagnosis {}

    /**
     * @param recipes  이 조리대의 레시피 (설정 순서)
     * @param provided 올려놓은 재료 ID별 수량 (0 이하는 없는 것으로 본다)
     * @param unlocked 이 플레이어가 만들 수 있는 레시피인가
     */
    static BenchDiagnosis diagnose(List<Recipe> recipes, Map<String, Integer> provided, Predicate<Recipe> unlocked) {
        var have = new LinkedHashMap<String, Integer>();
        provided.forEach((id, amount) -> {
            if (amount > 0) {
                have.put(id, amount);
            }
        });
        if (have.isEmpty()) {
            return new Empty();
        }
        var matched = RecipeMatch.match(recipes, have, unlocked);
        if (matched.isPresent()) {
            return unlocked.test(matched.get()) ? new Ready(matched.get()) : new Locked(matched.get());
        }
        var enabled = recipes.stream().filter(Recipe::enabled).toList();
        // 올린 재료가 모두 어떤 레시피의 재료이고 수량만 모자란 경우: 만들 수 있는 레시피 중 가장 적게 모자란 것을 안내한다.
        var closest = enabled.stream()
                .filter(r -> r.inputs().keySet().containsAll(have.keySet()))
                .min(Comparator.<Recipe, Boolean>comparing(r -> !unlocked.test(r))
                        .thenComparingInt(r -> shortfall(r, have))); // Stream.min은 같은 값이면 먼저 나온 것을 고른다 (설정 순서)
        if (closest.isPresent()) {
            var recipe = closest.get();
            return unlocked.test(recipe) ? new NeedMore(recipe, missing(recipe, have)) : new Locked(recipe);
        }
        // 레시피 재료는 갖췄는데 다른 재료가 섞인 경우.
        var surplus = enabled.stream()
                .filter(r -> have.keySet().containsAll(r.inputs().keySet()))
                .filter(r -> r.inputs().entrySet().stream().allMatch(e -> have.get(e.getKey()) >= e.getValue()))
                .min(Comparator.<Recipe, Boolean>comparing(r -> !unlocked.test(r))
                        .thenComparingInt(r -> have.size() - r.inputs().size()));
        if (surplus.isPresent()) {
            var extra = new LinkedHashSet<>(have.keySet());
            extra.removeAll(surplus.get().inputs().keySet());
            return new Surplus(surplus.get(), extra);
        }
        return new NoRecipe();
    }

    private static int shortfall(Recipe recipe, Map<String, Integer> have) {
        return missing(recipe, have).values().stream().mapToInt(Integer::intValue).sum();
    }

    private static Map<String, Integer> missing(Recipe recipe, Map<String, Integer> have) {
        var missing = new LinkedHashMap<String, Integer>();
        recipe.inputs().forEach((id, need) -> {
            int lack = need - have.getOrDefault(id, 0);
            if (lack > 0) {
                missing.put(id, lack);
            }
        });
        return missing;
    }
}
