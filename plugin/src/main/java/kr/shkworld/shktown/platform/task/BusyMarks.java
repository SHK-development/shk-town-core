package kr.shkworld.shktown.platform.task;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 플레이어별 진행 중 작업 수 (메인 스레드 전용). 같은 플레이어의 작업이 겹쳐도 마지막 작업이 끝나야 표시가 풀린다 (M5).
 */
final class BusyMarks {
    private final Map<UUID, Integer> counts = new HashMap<>();

    boolean busy(UUID id) {
        return counts.containsKey(id);
    }

    void mark(UUID id) {
        counts.merge(id, 1, Integer::sum);
    }

    /** 표시가 없는데 풀면 무시한다 (음수가 되지 않는다). */
    void unmark(UUID id) {
        counts.computeIfPresent(id, (key, count) -> count == 1 ? null : count - 1);
    }
}
