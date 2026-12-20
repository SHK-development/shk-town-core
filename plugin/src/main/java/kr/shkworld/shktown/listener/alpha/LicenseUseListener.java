package kr.shkworld.shktown.listener.alpha;

import kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 라이센스 취득·승급 시각 (POL-110 D, alpha-data.md): {@code license} 이벤트, 세부 {@code <라이센스 ID>:up}(승급) 또는
 * {@code :new}(취득). 등급은 늘 1단계씩 오르므로 승급 횟수와 시작 등급으로 도달 등급을 알 수 있다. 운영자 명령으로 바뀐 등급도
 * 같은 이벤트로 오며 {@code :new}로 남을 수 있다 (구분은 admin_actions). 접속 중인 플레이어만 기록한다.
 */
public final class LicenseUseListener implements Listener {
    static final String KIND = "license";

    private final JavaPlugin plugin;
    private final PlayEvents events;

    public LicenseUseListener(JavaPlugin plugin, PlayEvents events) {
        this.plugin = plugin;
        this.events = events;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGradeChanged(LicenseGradeChangedEvent event) {
        var player = plugin.getServer().getPlayer(event.player());
        if (player != null && event.changed()) {
            events.record(player, KIND, event.license().getId() + (event.promoted() ? ":up" : ":new"));
        }
    }
}
