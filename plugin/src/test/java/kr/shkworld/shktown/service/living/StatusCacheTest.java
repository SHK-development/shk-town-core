package kr.shkworld.shktown.service.living;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 캐시가 DB를 요청 스레드에서 읽지 않고, 중복으로 읽지 않으며, 나간 플레이어의 값을 남기지 않는지 확인한다. */
class StatusCacheTest {
    private final UUID player = UUID.randomUUID();
    private final ArrayDeque<Runnable> queued = new ArrayDeque<>();
    private final AtomicLong now = new AtomicLong(10_000);
    private final AtomicInteger loads = new AtomicInteger();
    private final AtomicInteger errors = new AtomicInteger();
    private boolean fail;

    private final StatusCache cache = new StatusCache(id -> {
        if (fail) {
            throw new IllegalStateException("db down");
        }
        return Map.of("key", "v" + loads.incrementAndGet());
    }, queued::add, now::get, error -> errors.incrementAndGet());

    private void runQueued() {
        while (!queued.isEmpty()) {
            queued.poll().run();
        }
    }

    @Test
    void readsOffTheRequestAndOnlyOnceWhileInFlight() {
        cache.join(player);
        assertEquals("...", cache.text(player, "key"));
        assertEquals("...", cache.text(player, "key"));

        assertEquals(0, loads.get());
        assertEquals(1, queued.size());
        runQueued();
        assertEquals("v1", cache.text(player, "key"));
        assertEquals("-", cache.text(player, "missing"));
    }

    @Test
    void staleValueIsShownWhileReloading() {
        cache.join(player);
        runQueued();
        now.addAndGet(StatusCache.TTL_MILLIS);

        assertEquals("v1", cache.text(player, "key"));
        runQueued();
        assertEquals("v2", cache.text(player, "key"));
    }

    @Test
    void failureKeepsPreviousValueAndDoesNotRetryImmediately() {
        cache.join(player);
        runQueued();
        fail = true;
        now.addAndGet(StatusCache.TTL_MILLIS);
        cache.text(player, "key");
        runQueued();

        assertEquals("v1", cache.text(player, "key"));
        assertEquals(0, queued.size());
        assertEquals(1, errors.get());
    }

    @Test
    void quitDuringLoadLeavesNothingBehind() {
        cache.join(player);
        cache.quit(player);
        runQueued();

        assertEquals("...", cache.text(player, "key"));
        assertEquals(0, queued.size());
    }
}
