package kr.shkworld.shktown.service.alpha;

import kr.shkworld.shktown.core.alpha.EndReason;
import org.bukkit.event.player.PlayerQuitEvent.QuitReason;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 나간 사유 → 세션 종료 사유 (ADATA-REQ-001). */
class PlaySessionsTest {
    @Test
    void quitReasonsMapToEndReasons() {
        assertEquals(EndReason.QUIT, PlaySessions.reasonOf(QuitReason.DISCONNECTED, false));
        assertEquals(EndReason.QUIT, PlaySessions.reasonOf(QuitReason.TIMED_OUT, false));
        assertEquals(EndReason.KICK, PlaySessions.reasonOf(QuitReason.KICKED, false));
        assertEquals(EndReason.KICK, PlaySessions.reasonOf(QuitReason.ERRONEOUS_STATE, false));
    }

    @Test
    void whileTheServerStopsEveryExitIsShutdown() {
        for (var reason : QuitReason.values()) {
            assertEquals(EndReason.SHUTDOWN, PlaySessions.reasonOf(reason, true), reason.name());
        }
    }
}
