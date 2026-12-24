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
    void tellsTheOpenScreenWhenValuesChange() {
        var redrawn = new AtomicInteger();
        var value = new java.util.concurrent.atomic.AtomicReference<>("미보유");
        var status = new StatusCache(id -> Map.of("license", value.get()), queued::add, now::get, error -> errors.incrementAndGet());
        status.onChange(id -> redrawn.incrementAndGet());
        status.join(player);
        runQueued();
        assertEquals(1, redrawn.get());

        now.addAndGet(StatusCache.TTL_MILLIS);
        status.text(player, "license");
        runQueued();
        assertEquals(1, redrawn.get(), "같은 값이면 다시 그리지 않는다");

        value.set("9급");
        status.invalidate(player);
        runQueued();
        assertEquals(2, redrawn.get());
        assertEquals("9급", status.text(player, "license"));

        status.begin(player);
        status.end(player);
        runQueued();
        assertEquals(3, redrawn.get(), "거래가 끝나면 값이 같아도 '처리 중'을 지운다");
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

    // ---------- 거래 직후 갱신 (2026-12-15 공동 검수 D2: 납품 완료 뒤에도 "가능"이 남음) ----------

    @Test
    void invalidateDuringALoadReadsAgainAfterIt() {
        // 잡는 버그: 거래 커밋 전에 시작된 읽기가 옛 값을 새 시각으로 저장해 TTL 동안 옛 상태가 남는 것
        cache.join(player);
        cache.invalidate(player); // 첫 읽기가 진행 중
        assertEquals(1, queued.size(), "동시에 두 번 읽지 않는다");
        runQueued();
        assertEquals(2, loads.get(), "끝난 뒤 한 번 더 읽는다");
        assertEquals("v2", cache.text(player, "key"));
    }

    @Test
    void duringATradeThePreviousValueStaysAndTheEndReadsAtOnce() {
        cache.join(player);
        runQueued();
        cache.begin(player);
        now.addAndGet(StatusCache.TTL_MILLIS);
        assertEquals("v1", cache.text(player, "key"), "거래 중에는 이전 값");
        assertEquals(0, queued.size(), "거래 중에는 읽지 않는다 (예약만 된 상태를 완료로 보이지 않게)");
        assertEquals(true, cache.busy(player));

        cache.end(player);
        assertEquals(false, cache.busy(player));
        runQueued();
        assertEquals("v2", cache.text(player, "key"), "TTL을 기다리지 않고 바로 새 값");
    }

    @Test
    void aLoadStartedBeforeTheTradeIsDiscarded() {
        cache.join(player);
        runQueued();
        now.addAndGet(StatusCache.TTL_MILLIS);
        cache.text(player, "key"); // 읽기 예약 (거래 전)
        cache.begin(player);
        runQueued(); // 거래 도중에 실행된 읽기
        assertEquals("v1", cache.text(player, "key"), "거래 도중 값은 버린다");

        cache.end(player);
        runQueued();
        assertEquals("v3", cache.text(player, "key"));
    }

    @Test
    void aForgottenEndExpires() {
        cache.join(player);
        runQueued();
        cache.begin(player);
        now.addAndGet(StatusCache.BUSY_MILLIS);
        assertEquals(false, cache.busy(player), "END가 빠져도 상태가 굳지 않는다");
        cache.text(player, "key");
        runQueued();
        assertEquals("v2", cache.text(player, "key"));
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
