package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.workbench.Recipe;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** 외부 화면 placeholder 규약: 재료 번호·보유 수량·빈 칸 값. */
class WorkbenchMaterialsTest {
    private static WorkbenchMaterials materials() {
        var inputs = new LinkedHashMap<String, Integer>();
        inputs.put("log", 8);
        inputs.put("coal", 2);
        var recipe = new Recipe("r", "목재", "woodworking", Recipe.ANY_RANK, inputs, Map.of("lumber", 1), 5, 80, 0, 0,
                List.of(), 0, Optional.empty(), true);
        return WorkbenchMaterials.of(recipe, Map.of("log", 11), id -> new WorkbenchMaterials.Look("OAK_" + id, id));
    }

    @Test
    void numbersMaterialsFromOneInRecipeOrder() {
        var view = materials();
        assertEquals("OAK_log", view.value("input_1_material"));
        assertEquals("8", view.value("input_1_required"));
        assertEquals("11", view.value("input_1_owned"));
        assertEquals("coal", view.value("input_2_name"));
        assertEquals("0", view.value("input_2_owned"));
        assertEquals("OAK_lumber", view.value("output_material"));
        assertEquals("lumber", view.value("output_name"));
    }

    @Test
    void rewardTableRecipeHasNoFixedOutputButStillShowsOne() {
        // 재활용 보상표는 outputs가 비어 있다: 화면이 첫 결과물을 꺼내다 실패하지 않고 첫 보상과 최대 개수를 보인다
        var recipe = new Recipe("sapling", "묘목", "recycling", 5, Map.of("sapling", 1), Map.of(), 10, 100, 2, 2,
                List.of(), 100, Optional.empty(), true, List.of(new Recipe.Reward("fiber", 80, 8)));
        var view = WorkbenchMaterials.of(recipe, Map.of(), id -> new WorkbenchMaterials.Look("PAPER", id));
        assertEquals("fiber", view.value("output_name"));
        assertEquals("sapling", recipe.iconItem(), "아이콘은 분해 대상");
    }

    @Test
    void emptySlotsAreBlankSoTheScreenCanHideThem() {
        for (var view : List.of(materials(), WorkbenchMaterials.EMPTY)) {
            assertEquals("", view.value("input_9_required"));
            assertEquals("", view.value("input_9_name"));
            assertEquals("AIR", view.value("input_9_material"));
        }
        assertEquals("", WorkbenchMaterials.EMPTY.value("output_name"));
        assertNull(materials().value("input_11_name"));
        assertNull(materials().value("input_1_price"));
    }
}
