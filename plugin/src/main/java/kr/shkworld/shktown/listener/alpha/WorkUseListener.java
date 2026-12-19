package kr.shkworld.shktown.listener.alpha;

import kr.shkworld.shktown.core.vitals.Work;
import kr.shkworld.shktown.listener.living.LifeExperienceGainedEvent;
import kr.shkworld.shktown.listener.living.LivingWorkEvent;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * 채집·낚시·도축 한 번의 이용 시간·완료·중도 이탈 (POL-110 D, alpha-data.md). 작업 리스너를 고치지 않고 이미 있는 두 이벤트
 * ({@link LivingWorkEvent} 시작·완료, {@link LifeExperienceGainedEvent} 경험치)만 듣는다. 메인 스레드 전용.
 * <ul>
 *   <li>{@code work_done}: 완료 한 건. 세부 {@code <작업>:<시작부터 걸린 ms>:<경험치>}. 시작을 보지 못했으면 걸린 시간 0.</li>
 *   <li>{@code work_abort}: 완료 없이 끝난 시작 (다음 작업을 시작했거나 접속을 끝냄). 세부 {@code <작업>}. 걸린 시간은
 *       끝난 시각을 알 수 없어 남기지 않는다.</li>
 * </ul>
 * 농사는 심기·수확이 따로라 {@code farm_*}가 맡고, 도축은 공격마다 시작이 와서 완료(처치)만 남긴다 (세션은 {@code skin_end}).
 * 경험치는 보상 지급 직후 같은 틱에 오는 경우만 합친다 (도축은 비동기 저장 뒤라 합쳐지지 않는다).
 */
public final class WorkUseListener implements Listener {
    static final String DONE = "work_done";
    static final String ABORT = "work_abort";
    /** 경험치 이벤트와 완료 이벤트가 같은 보상 처리에서 온 것으로 보는 최대 간격. */
    static final long XP_WINDOW_MILLIS = 2_000;

    private record Started(Work work, long at) {}

    private record Gained(String license, int experience, long at) {}

    private final PlayEvents events;
    private final LongSupplier clock;
    private final Map<UUID, Started> started = new HashMap<>();
    private final Map<UUID, Gained> gained = new HashMap<>();

    public WorkUseListener(PlayEvents events, LongSupplier clock) {
        this.events = events;
        this.clock = clock;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWork(LivingWorkEvent event) {
        var player = event.player();
        var work = event.work();
        if (work == Work.FARMING) {
            return;
        }
        if (event.stage() == LivingWorkEvent.Stage.START) {
            if (work != Work.SLAUGHTER) {
                abort(player);
                started.put(player.getUniqueId(), new Started(work, clock.getAsLong()));
            }
            return;
        }
        long now = clock.getAsLong();
        var begun = started.remove(player.getUniqueId());
        long took = begun != null && begun.work() == work ? now - begun.at() : 0;
        var xp = gained.remove(player.getUniqueId());
        int experience = xp != null && xp.license().equals(work.key()) && now - xp.at() <= XP_WINDOW_MILLIS ? xp.experience() : 0;
        events.record(player, DONE, work.key() + ":" + took + ":" + experience);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onExperience(LifeExperienceGainedEvent event) {
        gained.put(event.player(), new Gained(event.license().getId(), event.experience(), clock.getAsLong()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        abort(event.getPlayer());
        gained.remove(event.getPlayer().getUniqueId());
    }

    /** 끝나지 않은 시작이 있으면 중도 이탈로 남긴다. */
    private void abort(Player player) {
        var pending = started.remove(player.getUniqueId());
        if (pending != null) {
            events.record(player, ABORT, pending.work().key());
        }
    }
}
