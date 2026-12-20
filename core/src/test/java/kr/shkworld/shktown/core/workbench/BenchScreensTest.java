package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 화면 닫힘이 투입물 반환을 한 번만 일으키는지 (COOK-REQ-013: 취소·닫기 때 세트와 그릇이 두 번 돌아가지 않는다). */
class BenchScreensTest {
    private static final UUID PLAYER = UUID.randomUUID();

    private static final class Screen {}

    @Test
    void playerCloseEndsTheSessionExactlyOnce() {
        var screens = new BenchScreens<Screen>();
        var screen = new Screen();
        screens.opened(PLAYER, screen);
        assertTrue(screens.closedByPlayer(PLAYER, screen));
        assertFalse(screens.closedByPlayer(PLAYER, screen), "같은 닫힘이 다시 와도 돌려주지 않는다");
        assertEquals(java.util.Optional.empty(), screens.current(PLAYER));
    }

    @Test
    void engineCloseSuppressesTheFollowingCloseEvent() {
        var screens = new BenchScreens<Screen>();
        var screen = new Screen();
        screens.opened(PLAYER, screen);
        assertEquals(java.util.Optional.of(screen), screens.closedByEngine(PLAYER));
        screens.willClose(screen);
        assertFalse(screens.closedByPlayer(PLAYER, screen), "엔진이 이미 반환했으므로 화면 닫힘은 반환하지 않는다");
        assertFalse(screens.closedByPlayer(PLAYER, screen));
    }

    @Test
    void closeOfAReplacedScreenDoesNotEndTheNewSession() {
        var screens = new BenchScreens<Screen>();
        var first = new Screen();
        var second = new Screen();
        screens.opened(PLAYER, first);
        screens.opened(PLAYER, second); // 다시 열면서 옛 화면의 닫힘 이벤트가 뒤늦게 온다
        assertFalse(screens.closedByPlayer(PLAYER, first), "새 화면의 투입물을 옛 화면의 닫힘이 돌려주면 안 된다");
        assertEquals(java.util.Optional.of(second), screens.current(PLAYER));
        assertTrue(screens.closedByPlayer(PLAYER, second));
    }

    @Test
    void engineCloseWithoutAnOpenScreenDoesNothing() {
        var screens = new BenchScreens<Screen>();
        assertEquals(java.util.Optional.empty(), screens.closedByEngine(PLAYER));
    }

    @Test
    void skippedCloseClearsTheSuppressionSoALaterPlayerCloseStillCounts() {
        var screens = new BenchScreens<Screen>();
        var screen = new Screen();
        screens.opened(PLAYER, screen);
        screens.willClose(screen);
        screens.closeSkipped(screen);
        assertTrue(screens.closedByPlayer(PLAYER, screen));
    }
}
