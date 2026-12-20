package kr.shkworld.shktown.core.workbench;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 올려놓은 재료로 레시피를 찾는다 (요리 조리대의 슬롯·우클릭 투입, COOK-REQ-010~012). 플레이어가 레시피를 고르지 않고 재료를
 * 넣으므로, 넣은 재료의 <b>종류가 레시피 재료 종류와 같고</b> 각 수량이 레시피 이상인 레시피를 고른다. 종류가 하나라도 더 있거나
 * 모자라면 맞지 않는다 (다른 레시피의 재료가 섞인 채 일부만 쓰이는 일을 막는다). 수량이 넘치면 남은 만큼 다음 회차에 쓴다.
 *
 * <p>여럿이 맞으면 ① 지금 만들 수 있는(해금된) 것 ② 한 회차에 쓰는 재료 수가 많은 것 ③ 설정 순서를 고른다.
 */
public final class RecipeMatch {
    private RecipeMatch() {
    }

    /**
     * @param recipes  이 조리대의 레시피 (설정 순서)
     * @param provided 올려놓은 재료 ID별 수량 (0 이하는 없는 것으로 본다)
     * @param unlocked 이 플레이어가 만들 수 있는 레시피인가
     * @return 맞는 레시피. 잠긴 레시피만 맞으면 그것을 돌려주므로, 호출자가 해금을 다시 확인해 잠김을 안내한다
     */
    public static Optional<Recipe> match(List<Recipe> recipes, Map<String, Integer> provided, Predicate<Recipe> unlocked) {
        var kinds = provided.entrySet().stream().filter(e -> e.getValue() > 0).map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toSet());
        if (kinds.isEmpty()) {
            return Optional.empty();
        }
        Comparator<Recipe> preference = Comparator.<Recipe, Boolean>comparing(r -> !unlocked.test(r))
                .thenComparing(Comparator.comparingInt(RecipeMatch::perRound).reversed());
        return recipes.stream()
                .filter(Recipe::enabled)
                .filter(r -> r.inputs().keySet().equals(kinds))
                .filter(r -> r.inputs().entrySet().stream().allMatch(e -> provided.getOrDefault(e.getKey(), 0) >= e.getValue()))
                .min(preference); // Stream.min은 같은 값이면 먼저 나온 것을 고른다 (설정 순서)
    }

    private static int perRound(Recipe recipe) {
        return recipe.inputs().values().stream().mapToInt(Integer::intValue).sum();
    }
}
