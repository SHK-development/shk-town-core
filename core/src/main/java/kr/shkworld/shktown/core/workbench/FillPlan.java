package kr.shkworld.shktown.core.workbench;

import java.util.LinkedHashMap;
import java.util.Map;

/** 고른 레시피의 재료를 가방에서 조리대로 한 번에 올릴 때 재료마다 옮길 개수. */
public final class FillPlan {
    private FillPlan() {
    }

    /**
     * 한 번 고를 때마다 한 회분을 더 올린다. 한 회분을 다 채울 수 없으면, 아직 한 회분도 없을 때만 있는 만큼 올린다
     * (무엇이 모자란지 보이게). 이미 한 회분이 있으면 쓰지 못할 재료를 더 올리지 않는다.
     *
     * @param required 한 회분 재료
     * @param placed   이미 올린 재료
     * @param bag      가방에 있는 아이템
     * @param all      만들 수 있는 만큼 모두 올린다
     * @return 재료 ID별 옮길 개수 (0은 넣지 않는다)
     */
    public static Map<String, Integer> plan(Map<String, Integer> required, Map<String, Integer> placed, Map<String, Integer> bag,
                                            boolean all) {
        int ready = Integer.MAX_VALUE;
        int possible = Integer.MAX_VALUE;
        for (var entry : required.entrySet()) {
            int here = placed.getOrDefault(entry.getKey(), 0);
            ready = Math.min(ready, here / entry.getValue());
            possible = Math.min(possible, (here + bag.getOrDefault(entry.getKey(), 0)) / entry.getValue());
        }
        int sets = all ? possible : Math.min(possible, ready + 1);
        if (possible == 0) {
            sets = 1;
        }
        var moves = new LinkedHashMap<String, Integer>();
        for (var entry : required.entrySet()) {
            int lack = sets * entry.getValue() - placed.getOrDefault(entry.getKey(), 0);
            int move = Math.min(lack, bag.getOrDefault(entry.getKey(), 0));
            if (move > 0) {
                moves.put(entry.getKey(), move);
            }
        }
        return moves;
    }
}
