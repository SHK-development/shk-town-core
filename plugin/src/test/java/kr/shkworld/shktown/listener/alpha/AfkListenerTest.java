package kr.shkworld.shktown.listener.alpha;

import net.kyori.adventure.text.Component;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** AFK 구간 기록 (POL-110 D): 기준 시간 이상 입력이 없던 구간만, 구간이 끝날 때 한 건씩. */
class AfkListenerTest {
    private static final long FIVE_MINUTES = 5 * 60_000L;

    private final ListenerFixtures.Recorded events = new ListenerFixtures.Recorded();
    private final ListenerFixtures.Clock clock = new ListenerFixtures.Clock();
    private final AfkListener listener = new AfkListener(events, FIVE_MINUTES, clock);
    private final org.bukkit.entity.Player player = ListenerFixtures.player(UUID.randomUUID());

    private void swing() {
        listener.onSwing(new PlayerAnimationEvent(player));
    }

    @Test
    void shortPausesAreNotAfk() {
        listener.begin(player);

        clock.advance(FIVE_MINUTES - 1);
        swing();

        assertEquals(List.of(), events.rows);
    }

    @Test
    void longGapIsRecordedWhenInputReturnsWithIdleSeconds() {
        listener.begin(player);

        clock.advance(FIVE_MINUTES + 30_000);
        swing();

        assertEquals(List.of("afk|330"), events.rows);
    }

    @Test
    void gapIsRecordedOnceAndInputAfterwardsStartsFresh() {
        listener.begin(player);
        clock.advance(10 * 60_000);
        swing();
        clock.advance(1_000);
        swing();

        assertEquals(List.of("afk|600"), events.rows);
    }

    @Test
    void leavingWhileIdleRecordsTheOpenGap() {
        listener.begin(player);

        clock.advance(20 * 60_000);
        listener.onQuit(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));

        assertEquals(List.of("afk|1200"), events.rows);
    }

    @Test
    void leavingWhileActiveRecordsNothingAndForgetsThePlayer() {
        listener.begin(player);
        clock.advance(1_000);
        swing();
        listener.onQuit(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));

        clock.advance(60 * 60_000);
        swing();

        assertEquals(List.of(), events.rows, "접속을 끊은 뒤 첫 입력은 비교할 이전 입력이 없다");
    }
}
