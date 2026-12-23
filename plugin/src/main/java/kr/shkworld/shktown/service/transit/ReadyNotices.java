package kr.shkworld.shktown.service.transit;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 재사용 대기가 끝나 다시 탈 수 있게 되면 알린다. 남은 시간을 1초마다 다시 읽으므로 설정을 바꾸거나 다시 접속해도 맞는다.
 * 접속하지 않은 동안 끝난 것은 알리지 않는다.
 */
public final class ReadyNotices implements Listener {
    private static final int CHECK_TICKS = 20;

    /**
     * @param secondsLeft 다시 탈 때까지 남은 초. 없으면 0
     * @param announce    끝났을 때 보낼 안내
     */
    public record Cooldown(ToIntFunction<Player> secondsLeft, Consumer<Player> announce) {
    }

    private final JavaPlugin plugin;
    private final List<Cooldown> cooldowns;
    private final Map<UUID, Set<Cooldown>> waiting = new HashMap<>();

    public ReadyNotices(JavaPlugin plugin, List<Cooldown> cooldowns) {
        this.plugin = plugin;
        this.cooldowns = List.copyOf(cooldowns);
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin,
                () -> plugin.getServer().getOnlinePlayers().forEach(this::check), CHECK_TICKS, CHECK_TICKS);
    }

    void check(Player player) {
        var pending = waiting.computeIfAbsent(player.getUniqueId(), id -> new HashSet<>());
        for (var cooldown : cooldowns) {
            if (cooldown.secondsLeft().applyAsInt(player) > 0) {
                pending.add(cooldown);
            } else if (pending.remove(cooldown)) {
                cooldown.announce().accept(player);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        waiting.remove(event.getPlayer().getUniqueId());
    }
}
