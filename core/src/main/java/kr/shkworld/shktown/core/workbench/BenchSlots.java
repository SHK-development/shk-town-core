package kr.shkworld.shktown.core.workbench;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 요리 조리대 화면의 칸 배치와 칸별 규칙 (COOK-REQ-011·012). 칸 번호는 4줄(36칸) 상자 화면 기준이다. 아이템 모양과 문구는
 * 화면(plugin)이 정하고, 여기서는 "어느 칸에 무엇을 놓을 수 있는가"만 정한다.
 *
 * <p>[임시] 배치는 바닐라 상자에 맞춘 임시 배치다. UI/UX가 확정 시안으로 바꿀 때는 {@link #plan}만 바꾸면 된다.
 * <pre>
 * 0줄  안내 · 재료/석탄/그릇 이름표 (각 칸 바로 위) · 전체 레시피(8)
 * 1줄  재료 칸(10~14) · 석탄(화로형) 또는 그릇(조립형) 칸(16)
 * 2줄  진행 막대(19~25)
 * 3줄  상태 표시(28) · 결과 이름표(33) · 결과 칸(34, 조립형은 34·35)
 * </pre>
 */
public final class BenchSlots {
    /** 화로형(오븐·프라이팬·냄비·믹서기, COOK-REQ-011)과 조립형(취사용 스토브, COOK-REQ-012). */
    public enum Kind { FURNACE, ASSEMBLY }

    /** 칸의 역할. {@code NONE}은 장식(아무것도 놓을 수 없다). */
    public enum Role { INGREDIENT, COAL, BOWL, RESULT, NONE }

    public static final int SIZE = 36;
    /** 재료 칸이 시작하는 번호와 최대 개수 (10~14). */
    public static final int FIRST_INGREDIENT = 10;
    public static final int MAX_INGREDIENTS = 5;
    /** 석탄(화로형) 또는 그릇(조립형) 칸. */
    public static final int FUEL = 16;
    public static final int HELP = 0;
    /** 전체 레시피 목록을 여는 단추. */
    public static final int LIST = 8;
    public static final int STATUS = 28;
    public static final int RESULT_LABEL = 33;
    public static final int FIRST_RESULT = 34;
    /** 진행 막대 칸 (왼쪽부터 채운다). */
    public static final List<Integer> PROGRESS = List.of(19, 20, 21, 22, 23, 24, 25);

    private final Kind kind;
    private final List<Integer> ingredients;
    private final boolean fuel;
    private final List<Integer> results;

    private BenchSlots(Kind kind, List<Integer> ingredients, boolean fuel, List<Integer> results) {
        this.kind = kind;
        this.ingredients = ingredients;
        this.fuel = fuel;
        this.results = results;
    }

    /**
     * @param ingredientCount 재료 칸 수 (이 조리대 레시피가 한 번에 쓰는 재료 종류의 최대). 1~{@value #MAX_INGREDIENTS}
     * @param coal            화로형이고 레시피가 석탄을 쓰는가 (믹서기는 석탄이 없다). 조립형은 항상 그릇 칸이 있다
     */
    public static BenchSlots plan(Kind kind, int ingredientCount, boolean coal) {
        if (ingredientCount < 1 || ingredientCount > MAX_INGREDIENTS) {
            throw new IllegalArgumentException("재료 칸은 1~" + MAX_INGREDIENTS + "개여야 합니다: " + ingredientCount);
        }
        var ingredients = new ArrayList<Integer>();
        for (int i = 0; i < ingredientCount; i++) {
            ingredients.add(FIRST_INGREDIENT + i);
        }
        boolean fuel = kind == Kind.ASSEMBLY || coal;
        var results = kind == Kind.ASSEMBLY ? List.of(FIRST_RESULT, FIRST_RESULT + 1) : List.of(FIRST_RESULT);
        return new BenchSlots(kind, List.copyOf(ingredients), fuel, results);
    }

    /**
     * 이 조리대 레시피에서 칸 배치와 놓을 수 있는 재료를 계산한다. 재료 칸 수는 한 레시피가 쓰는 재료 종류의 최대(석탄, 조립형은
     * 그릇도 빼고 센다)이고, 석탄 칸은 화로형 레시피가 석탄을 쓸 때만 둔다 (믹서기는 석탄이 없다).
     *
     * @throws IllegalArgumentException 레시피가 없거나 재료 종류가 {@value #MAX_INGREDIENTS}개를 넘을 때
     */
    public static Rules forRecipes(Kind kind, Collection<Recipe> recipes, String coalItem, String bowlItem) {
        if (recipes.isEmpty()) {
            throw new IllegalArgumentException("이 조리대에서 만들 레시피가 없습니다");
        }
        var ids = new LinkedHashSet<String>();
        int kinds = 1;
        boolean coal = false;
        for (var recipe : recipes) {
            ids.addAll(recipe.inputs().keySet());
            coal |= recipe.inputs().containsKey(coalItem);
            kinds = Math.max(kinds, (int) recipe.inputs().keySet().stream()
                    .filter(id -> !id.equals(coalItem) && !(kind == Kind.ASSEMBLY && id.equals(bowlItem))).count());
        }
        return plan(kind, kinds, coal && kind == Kind.FURNACE).rules(ids, coalItem, bowlItem);
    }

    public Kind kind() {
        return kind;
    }

    public List<Integer> ingredients() {
        return ingredients;
    }

    /** 석탄(화로형)·그릇(조립형) 칸이 있는가. */
    public boolean hasFuel() {
        return fuel;
    }

    /** 결과 칸. 조립형은 완성 세트와 돌려받는 그릇을 따로 담도록 두 칸이다. */
    public List<Integer> results() {
        return results;
    }

    public Role role(int slot) {
        if (ingredients.contains(slot)) {
            return Role.INGREDIENT;
        }
        if (fuel && slot == FUEL) {
            return kind == Kind.ASSEMBLY ? Role.BOWL : Role.COAL;
        }
        if (results.contains(slot)) {
            return Role.RESULT;
        }
        return Role.NONE;
    }

    /** 재료가 들어가는 칸 전부 (엔진이 재료를 꺼내는 칸): 재료 칸, 석탄·그릇 칸 순서. */
    public List<Integer> inputs() {
        var all = new ArrayList<>(ingredients);
        if (fuel) {
            all.add(FUEL);
        }
        return List.copyOf(all);
    }

    public int[] inputSlots() {
        return inputs().stream().mapToInt(Integer::intValue).toArray();
    }

    public int[] resultSlots() {
        return results.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * 칸별 놓을 수 있는 아이템 규칙.
     *
     * @param ingredientIds 이 조리대 레시피가 재료로 쓰는 아이템 ID 전체 (석탄·그릇 포함)
     * @param coalItem      석탄 아이템 ID
     * @param bowlItem      그릇 아이템 ID
     */
    public Rules rules(Set<String> ingredientIds, String coalItem, String bowlItem) {
        return new Rules(this, Set.copyOf(ingredientIds), coalItem, bowlItem);
    }

    /** 이 배치에서 칸마다 놓을 수 있는 아이템 ID. 석탄은 석탄 칸에만, 조립형의 그릇은 그릇 칸에만 놓는다. */
    public record Rules(BenchSlots slots, Set<String> ingredientIds, String coalItem, String bowlItem) {
        /** 이 칸에 이 아이템을 놓을 수 있는가. 결과 칸·장식 칸은 아무것도 놓을 수 없다. */
        public boolean accepts(int slot, String itemId) {
            if (itemId == null || itemId.isEmpty()) {
                return false;
            }
            return switch (slots.role(slot)) {
                case INGREDIENT -> ingredientIds.contains(itemId) && !itemId.equals(coalItem)
                        && !(slots.kind() == Kind.ASSEMBLY && itemId.equals(bowlItem));
                case COAL -> itemId.equals(coalItem);
                case BOWL -> itemId.equals(bowlItem);
                case RESULT, NONE -> false;
            };
        }

        /** 이 아이템을 Shift 클릭으로 보낼 수 있는 칸 (화면 순서). */
        public List<Integer> slotsAccepting(String itemId) {
            var found = new ArrayList<Integer>();
            for (int slot : slots.inputSlots()) {
                if (accepts(slot, itemId)) {
                    found.add(slot);
                }
            }
            return found;
        }
    }
}
