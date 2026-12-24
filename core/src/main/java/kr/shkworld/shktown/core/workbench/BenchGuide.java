package kr.shkworld.shktown.core.workbench;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 요리 조리대의 안내 줄 (COOK-REQ-011·012): 레시피가 정해졌을 때 어느 칸 위에 어떤 재료를 몇 개 보일지 정한다. 재료는 아무 칸에나
 * 올릴 수 있으므로 이미 올린 재료는 그 칸 위에, 아직 없는 재료는 빈칸 위에 차례로 보인다. 판단만 하고 아무것도 바꾸지 않는다.
 */
public final class BenchGuide {
    private BenchGuide() {
    }

    /** 칸에 놓인 것. */
    public record Held(String id, int count) {}

    /**
     * 칸 하나의 안내.
     *
     * @param required 한 번 만드는 데 드는 수
     * @param lacking  올린 수가 모자라다 (여러 칸에 나눠 올렸으면 합쳐서 센다)
     */
    public record Need(String id, int required, boolean lacking) {}

    /**
     * @param held 재료 칸 번호와 그 칸에 놓인 것 (빈칸은 넣지 않는다)
     * @return 재료 칸 번호와 그 칸의 안내 (칸 순서). 놓을 빈칸이 없는 재료는 빠진다
     */
    public static Map<Integer, Need> needs(BenchSlots.Rules rules, Recipe recipe, Map<Integer, Held> held) {
        var owned = new HashMap<String, Integer>();
        held.values().forEach(item -> owned.merge(item.id(), item.count(), Integer::sum));
        var needs = new TreeMap<Integer, Need>();
        var absent = new ArrayList<Map.Entry<String, Integer>>();
        for (var input : recipe.inputs().entrySet()) {
            var slot = rules.slots().inputs().stream()
                    .filter(at -> held.containsKey(at) && held.get(at).id().equals(input.getKey())).findFirst();
            if (slot.isPresent()) {
                needs.put(slot.get(), new Need(input.getKey(), input.getValue(), owned.get(input.getKey()) < input.getValue()));
            } else {
                absent.add(input);
            }
        }
        for (var input : absent) {
            rules.slotsAccepting(input.getKey()).stream().filter(at -> !held.containsKey(at) && !needs.containsKey(at)).findFirst()
                    .ifPresent(at -> needs.put(at, new Need(input.getKey(), input.getValue(), true)));
        }
        return Collections.unmodifiableMap(needs);
    }
}
