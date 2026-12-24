package kr.shkworld.shktown.listener.npc;

import net.citizensnpcs.api.event.NPCRightClickEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * NPC를 연달아 우클릭하면 뒤의 클릭을 조용히 무시한다. Citizens는 같은 명령을 1초(global-cooldown) 안에 다시 부르면
 * "Please wait for 0 minutes and 1 seconds."라고 답하는데, 창이 이미 열리는 중이라 유저에게 필요 없는 말이다.
 *
 * <p>Citizens가 켜져 있을 때만 등록한다 (클래스 로딩 방지).
 */
public final class NpcClickPace implements Listener {
    /** Citizens가 초 단위로 비교하므로 1초를 다 채우면 안내가 나오지 않는다. */
    private static final long PACE_NANOS = 1_000_000_000L;

    private final Map<UUID, Long> passed = new HashMap<>();

    private NpcClickPace() {
    }

    public static void register(JavaPlugin plugin) {
        plugin.getServer().getPluginManager().registerEvents(new NpcClickPace(), plugin);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onClick(NPCRightClickEvent event) {
        long now = System.nanoTime();
        var id = event.getClicker().getUniqueId();
        var last = passed.get(id);
        if (last != null && now - last < PACE_NANOS) {
            event.setCancelled(true);
        } else {
            passed.put(id, now);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        passed.remove(event.getPlayer().getUniqueId());
    }
}
