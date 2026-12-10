package kr.shkworld.shktown.service.living;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 비동기 요청(DeluxeMenus)에도 메인 스레드에서 계산한 값이 결국 보이는지 확인한다. */
class MainThreadTextTest {
    @Test
    void asyncRequestShowsValueAfterMainThreadRuns() {
        var tasks = new ArrayDeque<Runnable>();
        var clock = new AtomicLong();
        var texts = new MainThreadText(() -> false, tasks::add, clock::get);
        var player = UUID.randomUUID();

        assertEquals("...", texts.text(player, "promo", () -> "ready"));
        assertEquals("...", texts.text(player, "promo", () -> "ready"));
        assertEquals(1, tasks.size(), "계산이 끝나기 전에는 다시 맡기지 않는다");
        tasks.poll().run();
        assertEquals("ready", texts.text(player, "promo", () -> "changed"));

        clock.set(500);
        assertEquals("ready", texts.text(player, "promo", () -> "changed"));
        tasks.poll().run();
        assertEquals("changed", texts.text(player, "promo", () -> "changed"));
    }
}
