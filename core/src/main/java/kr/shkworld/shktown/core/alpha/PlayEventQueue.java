package kr.shkworld.shktown.core.alpha;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 아직 DB에 쓰지 않은 플레이 이벤트의 대기열. DB가 오래 막혀도 메모리가 늘지 않도록 용량이 차면 새 이벤트를 버린다
 * (보조 기록이므로 게임 흐름이 우선이다). 메인 스레드가 넣고 쓰기 스레드가 꺼내므로 동기화한다.
 */
public final class PlayEventQueue {
    public static final int DEFAULT_CAPACITY = 10_000;

    private final int capacity;
    private final ArrayDeque<PlayEvent> events = new ArrayDeque<>();

    public PlayEventQueue(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("용량은 1 이상이어야 합니다: " + capacity);
        }
        this.capacity = capacity;
    }

    /** 가득 차 있으면 넣지 않고 false. */
    public synchronized boolean offer(PlayEvent event) {
        if (events.size() >= capacity) {
            return false;
        }
        return events.add(event);
    }

    /** 오래된 순서로 최대 {@code max}건을 꺼낸다. 비어 있으면 빈 목록. */
    public synchronized List<PlayEvent> drain(int max) {
        var batch = new ArrayList<PlayEvent>(Math.min(max, events.size()));
        while (batch.size() < max && !events.isEmpty()) {
            batch.add(events.poll());
        }
        return batch;
    }

    public synchronized int size() {
        return events.size();
    }
}
