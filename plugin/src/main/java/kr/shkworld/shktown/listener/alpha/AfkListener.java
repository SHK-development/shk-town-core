package kr.shkworld.shktown.listener.alpha;

import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 실제 활동 시간의 근거 (POL-110 D, alpha-data.md): 접속 세션 길이에서 AFK 구간을 뺀다. 입력(이동·시선·클릭·휘두름·명령·메뉴 클릭)이
 * {@code afk-minutes} 이상 없었다가 다시 입력이 오거나 접속을 끝낼 때 {@code afk} 이벤트 한 건을 남긴다.
 * 세부는 입력이 없던 시간(초)이다: 구간이 끝난 시각 - 세부 = 마지막 입력 시각. 타이머 없이 입력 때만 계산하고
 * AFK 구간이 아닌 동안은 아무것도 쓰지 않는다. 비동기 채팅은 메인 스레드가 아니라 활동으로 세지 않는다.
 * 서버가 비정상 종료되면 그때 열려 있던 구간은 남지 않는다.
 */
public final class AfkListener implements Listener {
    static final String KIND = "afk";

    private final PlayEvents events;
    private final long afkMillis;
    private final LongSupplier clock;
    private final Map<UUID, Long> lastInput = new ConcurrentHashMap<>();

    public AfkListener(PlayEvents events, long afkMillis, LongSupplier clock) {
        this.events = events;
        this.afkMillis = afkMillis;
        this.clock = clock;
    }

    /** 이미 접속 중인 플레이어를 활동 중으로 시작한다 (/reload 등). */
    public void begin(Player player) {
        lastInput.put(player.getUniqueId(), clock.getAsLong());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        begin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        report(player, lastInput.remove(player.getUniqueId()), clock.getAsLong());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMove(PlayerMoveEvent event) {
        if (event.hasChangedPosition() || event.hasChangedOrientation()) {
            input(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent event) {
        input(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSwing(PlayerAnimationEvent event) {
        input(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            input(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        input(event.getPlayer());
    }

    private void input(Player player) {
        long now = clock.getAsLong();
        report(player, lastInput.put(player.getUniqueId(), now), now);
    }

    /** 마지막 입력({@code before}) 뒤로 AFK 기준 이상 지났으면 그 구간을 남긴다. */
    private void report(Player player, Long before, long now) {
        if (before != null && now - before >= afkMillis) {
            events.record(player, KIND, Long.toString((now - before) / 1000));
        }
    }
}
