package kr.shkworld.shktown.core.workbench;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 끝난 한 회차의 결과. 화면이 성공·실패와 얻은 것·잃은 것을 바로 알리는 데 쓴다.
 *
 * @param success 성공했다
 * @param gained  실제로 받은 아이템 (돌려받은 그릇 포함). 실패면 비어 있다
 * @param lost    실패해서 없어진 도면, 재료, 망치 순서. 성공이면 비어 있다 (정상 소모는 잃은 것이 아니다)
 * @param kept    실패했지만 남은 재료
 */
public record CycleResult(boolean success, Map<String, Integer> gained, Map<String, Integer> lost, Map<String, Integer> kept) {
    public CycleResult {
        gained = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(gained));
        lost = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(lost));
        kept = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(kept));
    }

    public static CycleResult succeeded(Map<String, Integer> gained) {
        return new CycleResult(true, gained, Map.of(), Map.of());
    }

    /** @param destroyed 이번 실패로 없어진 재료 */
    public static CycleResult failed(Map<String, Integer> inputs, Map<String, Integer> destroyed) {
        var kept = new LinkedHashMap<String, Integer>();
        inputs.forEach((id, count) -> {
            int left = count - destroyed.getOrDefault(id, 0);
            if (left > 0) {
                kept.put(id, left);
            }
        });
        return new CycleResult(false, Map.of(), destroyed, kept);
    }

    /** 실패할 때 재료와 별도로 없어진 것(망치)을 더한다. */
    public CycleResult alsoLost(String id, int count) {
        var all = new LinkedHashMap<>(lost);
        all.merge(id, count, Integer::sum);
        return new CycleResult(success, gained, all, kept);
    }

    /** 실패해서 파괴된 도면을 잃은 것 맨 앞에 더한다. */
    public CycleResult blueprintLost(String id) {
        var all = new LinkedHashMap<String, Integer>();
        all.put(id, 1);
        all.putAll(lost);
        return new CycleResult(success, gained, all, kept);
    }
}
