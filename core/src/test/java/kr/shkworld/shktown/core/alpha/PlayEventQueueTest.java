package kr.shkworld.shktown.core.alpha;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 쓰기 대기열: 순서 유지, 일괄 꺼내기, 용량 초과 시 버림 (게임 흐름 우선). */
class PlayEventQueueTest {
    private static PlayEvent event(long at) {
        return new PlayEvent(at, UUID.randomUUID(), "command", null, "world", 0, 0, 0);
    }

    @Test
    void drainsOldestFirstInBatches() {
        var queue = new PlayEventQueue(10);
        for (long i = 1; i <= 5; i++) {
            assertTrue(queue.offer(event(i)));
        }
        assertEquals(List.of(1L, 2L), queue.drain(2).stream().map(PlayEvent::at).toList());
        assertEquals(List.of(3L, 4L, 5L), queue.drain(10).stream().map(PlayEvent::at).toList());
        assertEquals(List.of(), queue.drain(10));
    }

    @Test
    void dropsNewEventsWhenFullAndAcceptsAgainAfterDrain() {
        var queue = new PlayEventQueue(2);
        assertTrue(queue.offer(event(1)));
        assertTrue(queue.offer(event(2)));
        assertFalse(queue.offer(event(3)), "가득 차면 새 이벤트를 버린다");
        assertEquals(2, queue.size());

        queue.drain(1);
        assertTrue(queue.offer(event(4)));
    }

    @Test
    void capacityMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> new PlayEventQueue(0));
    }
}
