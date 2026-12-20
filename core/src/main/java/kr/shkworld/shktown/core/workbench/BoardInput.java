package kr.shkworld.shktown.core.workbench;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * 도마·믹싱볼(클릭 조리, COOK-REQ-010)에 재료를 우클릭으로 투입할 때의 순수 규칙. 투입한 재료의 조합이 어떤 레시피가 될 수
 * 있는지만 본다. 아이템을 옮기는 일은 호출자(플러그인)가 한다.
 *
 * <ul>
 *   <li>{@link #check}: 손에 든 아이템을 투입해도 되는가. 이 조리대의 어떤 레시피에도 재료로 쓰이지 않으면 거절하고, 이미 투입한
 *       재료와 함께 쓰는 레시피가 하나도 없는 조합이 되어도 거절한다. 엉뚱한 재료가 섞여 아무것도 만들 수 없는 상태를 막는다.
 *   <li>{@link #assess}: 지금 투입한 재료의 상태 (만들 수 있음·잠김·재료 더 필요·맞는 레시피 없음). 레시피 선택은
 *       {@link RecipeMatch}를 그대로 쓴다.
 * </ul>
 */
public final class BoardInput {
    private BoardInput() {
    }

    public enum Verdict {
        /** 투입할 수 있다. */
        ACCEPT,
        /** 이 조리대의 어떤 레시피에도 재료로 쓰이지 않는다. */
        NOT_INGREDIENT,
        /** 재료이지만 이미 투입한 재료와 함께 쓰는 레시피가 없다. */
        NO_COMBINATION
    }

    /**
     * @param recipes 이 조리대의 레시피
     * @param placed  이미 투입한 재료 ID
     * @param itemId  손에 든 아이템의 CraftEngine ID (CraftEngine 아이템이 아니면 빈 문자열)
     */
    public static Verdict check(List<Recipe> recipes, Set<String> placed, String itemId) {
        var enabled = recipes.stream().filter(Recipe::enabled).toList();
        if (itemId == null || itemId.isEmpty() || enabled.stream().noneMatch(r -> r.inputs().containsKey(itemId))) {
            return Verdict.NOT_INGREDIENT;
        }
        var kinds = new HashSet<>(placed);
        kinds.add(itemId);
        return enabled.stream().anyMatch(r -> r.inputs().keySet().containsAll(kinds))
                ? Verdict.ACCEPT : Verdict.NO_COMBINATION;
    }

    /** 투입한 재료의 현재 상태. */
    public sealed interface Assessment {
        /** 투입한 재료가 없다. */
        record Empty() implements Assessment {}

        /** 이 레시피를 지금 만들 수 있다. */
        record Ready(Recipe recipe) implements Assessment {}

        /** 재료는 맞지만 등급이 모자라 만들 수 없다. */
        record Locked(Recipe recipe) implements Assessment {}

        /** 재료를 더 넣으면 만들 수 있는 레시피들 (만들 수 있는 것이 앞, 설정 순서). */
        record NeedsMore(List<Recipe> candidates) implements Assessment {}

        /** 이 재료로는 어떤 레시피도 만들 수 없다. */
        record NoRecipe() implements Assessment {}
    }

    /**
     * @param provided 투입한 재료 ID별 수량
     * @param unlocked 이 플레이어가 만들 수 있는 레시피인가
     */
    public static Assessment assess(List<Recipe> recipes, Map<String, Integer> provided, Predicate<Recipe> unlocked) {
        Set<String> kinds = provided.entrySet().stream().filter(e -> e.getValue() > 0).map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        if (kinds.isEmpty()) {
            return new Assessment.Empty();
        }
        var match = RecipeMatch.match(recipes, provided, unlocked);
        if (match.isPresent()) {
            return unlocked.test(match.get()) ? new Assessment.Ready(match.get()) : new Assessment.Locked(match.get());
        }
        var candidates = recipes.stream().filter(Recipe::enabled)
                .filter(r -> r.inputs().keySet().containsAll(kinds)).toList();
        if (candidates.isEmpty()) {
            return new Assessment.NoRecipe();
        }
        var ordered = new java.util.ArrayList<Recipe>();
        candidates.stream().filter(unlocked).forEach(ordered::add);
        candidates.stream().filter(unlocked.negate()).forEach(ordered::add);
        return new Assessment.NeedsMore(List.copyOf(ordered));
    }

    /** 이 레시피를 만들려면 더 올려야 하는 재료 (ID별 부족 개수, 레시피 순서). 다 갖췄으면 빈 맵. */
    public static Map<String, Integer> missing(Recipe recipe, Map<String, Integer> provided) {
        var missing = new java.util.LinkedHashMap<String, Integer>();
        recipe.inputs().forEach((id, required) -> {
            int lack = required - provided.getOrDefault(id, 0);
            if (lack > 0) {
                missing.put(id, lack);
            }
        });
        return missing;
    }
}
