package kr.shkworld.shktown.core.workbench;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** 전체 레시피 화면의 필터. 즐겨찾기는 사용자가 정한 순서, 나머지는 등록 순서를 유지한다. */
public enum RecipeFilter {
    ALL,
    FAVORITES,
    /** 제작 자격과 보유 재료를 모두 갖춘 레시피. */
    CRAFTABLE;

    /**
     * @param recipes   등록 순서의 레시피
     * @param favorites 즐겨찾기 ID (사용자 지정 순서). 목록에 없는 ID는 건너뛴다
     * @param craftable 제작 자격을 확인하는 조건 ({@link #CRAFTABLE}에서만 쓴다)
     * @param owned     재료 ID별 보유 수량 ({@link #CRAFTABLE}에서만 쓴다)
     */
    public List<Recipe> apply(List<Recipe> recipes, List<String> favorites, Predicate<Recipe> craftable,
                              ToIntFunction<String> owned) {
        switch (this) {
            case FAVORITES -> {
                var result = new ArrayList<Recipe>();
                for (var id : favorites) {
                    recipes.stream().filter(r -> r.id().equals(id)).findFirst().ifPresent(result::add);
                }
                return List.copyOf(result);
            }
            case CRAFTABLE -> {
                return recipes.stream().filter(craftable).filter(r -> hasMaterials(r, owned)).toList();
            }
            default -> {
                return List.copyOf(recipes);
            }
        }
    }

    /** 1회 생산에 필요한 재료를 모두 가지고 있는가. */
    public static boolean hasMaterials(Recipe recipe, ToIntFunction<String> owned) {
        for (Map.Entry<String, Integer> input : recipe.inputs().entrySet()) {
            if (owned.applyAsInt(input.getKey()) < input.getValue()) {
                return false;
            }
        }
        return true;
    }
}
