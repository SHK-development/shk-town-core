package kr.shkworld.shktown.listener.npc;

import net.citizensnpcs.Settings.Setting;
import net.citizensnpcs.api.event.NPCRightClickEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * NPC를 다시 눌러도 기다리게 하지 않는다. Citizens는 같은 명령을 1초(config.yml의 global-cooldown) 안에 다시 부르면 무시하고 영어
 * 안내를 보내므로, 실행 중인 설정 값만 0으로 둔다. 파일은 고치지 않는다.
 *
 * <p>한 번 누른 것이 두 번 실행되지 않게, 우클릭을 누르고 있을 때 반복되는 클릭(0.2초 간격)만 거른다.
 *
 * <p>Citizens가 켜져 있을 때만 등록한다 (클래스 로딩 방지).
 */
public final class NpcClickPace implements Listener {
    private static final long REPEAT_NANOS = 250_000_000L;

    private record Click(int npc, long at) {}

    private final Logger logger;
    private final Map<UUID, Click> last = new HashMap<>();
    /** Citizens 내부가 바뀌어 값을 바꿀 수 없으면 다시 시도하지 않는다. */
    private boolean unsupported;

    private NpcClickPace(Logger logger) {
        this.logger = logger;
    }

    public static void register(JavaPlugin plugin) {
        plugin.getServer().getPluginManager().registerEvents(new NpcClickPace(plugin.getLogger()), plugin);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onClick(NPCRightClickEvent event) {
        removeCooldown();
        var click = new Click(event.getNPC().getId(), System.nanoTime());
        var before = last.put(event.getClicker().getUniqueId(), click);
        if (before != null && before.npc() == click.npc() && click.at() - before.at() < REPEAT_NANOS) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        last.remove(event.getPlayer().getUniqueId());
    }

    /** Citizens가 설정을 다시 읽으면 값이 돌아오므로 누를 때마다 확인한다. 값을 바꾸는 공개 메서드가 없어 필드를 직접 쓴다. */
    private void removeCooldown() {
        if (unsupported) {
            return;
        }
        try {
            var cooldown = Setting.NPC_COMMAND_GLOBAL_COMMAND_COOLDOWN;
            if (cooldown.asSeconds() == 0) {
                return;
            }
            var value = Setting.class.getDeclaredField("value");
            var parsed = Setting.class.getDeclaredField("duration");
            value.setAccessible(true);
            parsed.setAccessible(true);
            value.set(cooldown, "0s");
            parsed.set(cooldown, null);
            if (cooldown.asSeconds() != 0) {
                throw new IllegalStateException("값을 바꿨지만 " + cooldown.asSeconds() + "초로 읽힙니다");
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            unsupported = true;
            logger.log(Level.WARNING, "NPC를 다시 누를 때의 대기를 없애지 못했습니다."
                    + " plugins/Citizens/config.yml의 global-cooldown을 0s로 바꾸고 /citizens reload를 실행하세요.", error);
        }
    }
}
