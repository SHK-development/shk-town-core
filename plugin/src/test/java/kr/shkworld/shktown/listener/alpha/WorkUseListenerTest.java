package kr.shkworld.shktown.listener.alpha;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.vitals.Work;
import kr.shkworld.shktown.listener.living.LifeExperienceGainedEvent;
import kr.shkworld.shktown.listener.living.LivingWorkEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 채집·낚시·도축의 이용 시간·완료·중도 이탈 기록 (POL-110 D). */
class WorkUseListenerTest {
    private final ListenerFixtures.Recorded events = new ListenerFixtures.Recorded();
    private final ListenerFixtures.Clock clock = new ListenerFixtures.Clock();
    private final WorkUseListener listener = new WorkUseListener(events, clock);
    private final UUID id = UUID.randomUUID();
    private final org.bukkit.entity.Player player = ListenerFixtures.player(id);

    private void start(Work work) {
        listener.onWork(new LivingWorkEvent(player, work, LivingWorkEvent.Stage.START, ""));
    }

    private void done(Work work) {
        listener.onWork(new LivingWorkEvent(player, work, LivingWorkEvent.Stage.DONE, ""));
    }

    @Test
    void doneCarriesElapsedMillisAndExperienceGivenInTheSameReward() {
        start(Work.MINING);
        clock.advance(8_000);
        listener.onExperience(new LifeExperienceGainedEvent(id, LicenseType.MINING, 5));
        done(Work.MINING);

        assertEquals(List.of("work_done|mining:8000:5"), events.rows);
    }

    @Test
    void experienceOfAnotherLicenseOrAnOldRewardIsNotCounted() {
        start(Work.FISHING);
        listener.onExperience(new LifeExperienceGainedEvent(id, LicenseType.MINING, 5));
        clock.advance(WorkUseListener.XP_WINDOW_MILLIS + 1);
        done(Work.FISHING);

        assertEquals(List.of("work_done|fishing:" + (WorkUseListener.XP_WINDOW_MILLIS + 1) + ":0"), events.rows);
    }

    @Test
    void startingAnotherWorkWithoutFinishingIsAnAbort() {
        start(Work.WOODCUTTING);
        clock.advance(3_000);
        start(Work.FISHING);
        clock.advance(2_000);
        done(Work.FISHING);

        assertEquals(List.of("work_abort|woodcutting", "work_done|fishing:2000:0"), events.rows);
    }

    @Test
    void repeatedCyclesAreEachMeasuredFromTheirOwnStart() {
        start(Work.MINING);
        clock.advance(4_000);
        done(Work.MINING);
        start(Work.MINING);
        clock.advance(5_000);
        done(Work.MINING);

        assertEquals(List.of("work_done|mining:4000:0", "work_done|mining:5000:0"), events.rows);
    }

    @Test
    void leavingWithAPendingStartRecordsTheAbortOnce() {
        start(Work.FISHING);
        listener.onQuit(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        listener.onQuit(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));

        assertEquals(List.of("work_abort|fishing"), events.rows);
    }

    @Test
    void doneWithoutASeenStartRecordsZeroTime() {
        done(Work.WOODCUTTING);

        assertEquals(List.of("work_done|woodcutting:0:0"), events.rows);
    }

    @Test
    void farmingIsLeftToTheFarmEvents() {
        start(Work.FARMING);
        done(Work.FARMING);

        assertEquals(List.of(), events.rows);
    }

    @Test
    void slaughterRecordsOnlyEachKillBecauseEveryAttackStarts() {
        start(Work.SLAUGHTER);
        start(Work.SLAUGHTER);
        done(Work.SLAUGHTER);

        assertEquals(List.of("work_done|slaughter:0:0"), events.rows);
    }
}
