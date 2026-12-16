package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.workbench.Recipe;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 선택한 레시피의 재료·결과 표시값 (외부 화면용 읽기 전용 값). 메인 스레드에서 만들고, placeholder는 아무
 * 스레드에서나 읽는다 (DeluxeMenus는 비동기로 읽으므로 인벤토리를 직접 보면 안 된다).
 *
 * @param inputs 재료 (레시피 설정 순서). placeholder 번호는 1부터다
 * @param output 첫 번째 결과물. 선택한 레시피가 없으면 null
 */
public record WorkbenchMaterials(List<Entry> inputs, Entry output) {
    public static final WorkbenchMaterials EMPTY = new WorkbenchMaterials(List.of(), null);
    private static final Pattern INPUT = Pattern.compile("input_([1-9]|10)_(material|name|required|owned)");

    /** 아이템의 바닐라 재질 이름과 표시 이름. */
    public record Look(String material, String name) {}

    public record Entry(Look look, int required, int owned) {}

    public static WorkbenchMaterials of(Recipe recipe, Map<String, Integer> owned, Function<String, Look> looks) {
        var inputs = new ArrayList<Entry>();
        recipe.inputs().forEach((id, required) ->
                inputs.add(new Entry(looks.apply(id), required, owned.getOrDefault(id, 0))));
        // 보상표(재활용)는 고정 결과물이 없어 첫 보상과 최대 개수를 보인다
        var out = recipe.maxOutputs().entrySet().iterator().next();
        return new WorkbenchMaterials(List.copyOf(inputs),
                new Entry(looks.apply(out.getKey()), out.getValue(), owned.getOrDefault(out.getKey(), 0)));
    }

    /**
     * placeholder 키의 값. 없는 칸은 빈 문자열(재질만 AIR)이라 화면이 그 칸을 숨길 수 있다.
     *
     * @return 이 객체가 다루지 않는 키면 null
     */
    public String value(String key) {
        if (key.equals("output_material")) {
            return output == null ? "AIR" : output.look().material();
        }
        if (key.equals("output_name")) {
            return output == null ? "" : output.look().name();
        }
        var match = INPUT.matcher(key);
        if (!match.matches()) {
            return null;
        }
        int index = Integer.parseInt(match.group(1)) - 1;
        var entry = index < inputs.size() ? inputs.get(index) : null;
        return switch (match.group(2)) {
            case "material" -> entry == null ? "AIR" : entry.look().material();
            case "name" -> entry == null ? "" : entry.look().name();
            case "required" -> entry == null ? "" : String.valueOf(entry.required());
            default -> entry == null ? "" : String.valueOf(entry.owned());
        };
    }
}
