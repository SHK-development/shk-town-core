package kr.shkworld.shktown.listener.alpha;

import kr.shkworld.shktown.service.alpha.PlayEvents;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;

/**
 * 이 플러그인이 등록한 명령을 쓰면 {@code command}로 기록한다 (alpha-data.md ADATA-REQ-005). 명령 이름(별칭은 본 이름으로)만 남기고
 * 인자는 남기지 않는다. 다른 플러그인·바닐라 명령은 기록하지 않는다.
 */
public final class CommandUseListener implements Listener {
    static final String KIND = "command";

    private final JavaPlugin plugin;
    private final PlayEvents events;

    public CommandUseListener(JavaPlugin plugin, PlayEvents events) {
        this.plugin = plugin;
        this.events = events;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        var label = label(event.getMessage());
        var command = label.isEmpty() ? null : plugin.getCommand(label);
        if (command != null) {
            events.record(event.getPlayer(), KIND, command.getName());
        }
    }

    /** "/라벨 인자..."에서 소문자 라벨만. 슬래시 뒤가 비어 있으면 빈 문자열. */
    static String label(String message) {
        var text = message.startsWith("/") ? message.substring(1) : message;
        int space = text.indexOf(' ');
        return (space < 0 ? text : text.substring(0, space)).toLowerCase(Locale.ROOT);
    }
}
