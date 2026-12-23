package kr.shkworld.shktown.listener.profile;

import kr.shkworld.shktown.message.Messages;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.Set;
import java.util.logging.Level;

/**
 * AxTrade 거래 신청 (PROFILE-REQ-004, POL-128). 신청은 프로필 창의 단추로만 하고 {@code /trade <이름>}은 막는다. 수락과 거절처럼
 * 이름만 적는 신청이 아닌 명령은 그대로 둔다.
 */
public final class TradeRequests implements Listener {
    private static final String PLUGIN = "AxTrade";
    private static final String REQUEST_EVENT = "com.artillexstudios.axtrade.api.events.AxTradeRequestEvent";
    private static final Set<String> COMMANDS = Set.of("trade", "axtrade");
    private static final Set<String> SUBCOMMANDS = Set.of("accept", "deny", "toggle", "help", "reload", "force", "preview");

    private final JavaPlugin plugin;
    private final Messages messages;
    private boolean available;
    /** 신청 명령을 실행하는 동안 AxTrade가 신청을 받아들였는가. 메인 스레드에서만 쓴다. */
    private boolean accepted;

    public TradeRequests(JavaPlugin plugin, Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    public void enable() {
        var manager = plugin.getServer().getPluginManager();
        manager.registerEvents(this, plugin);
        var trade = manager.getPlugin(PLUGIN);
        if (trade == null || !trade.isEnabled()) {
            plugin.getLogger().info("AxTrade가 없어 프로필 창에서 거래를 신청할 수 없습니다.");
            return;
        }
        try {
            // AxTrade는 거절할 일이 없을 때만 이 이벤트를 낸다. 명령의 반환값으로는 신청됐는지 알 수 없다.
            var type = Class.forName(REQUEST_EVENT, true, trade.getClass().getClassLoader()).asSubclass(Event.class);
            manager.registerEvent(type, this, EventPriority.MONITOR, (listener, event) -> accepted = true, plugin, true);
            available = true;
        } catch (ReflectiveOperationException | ClassCastException e) {
            plugin.getLogger().log(Level.WARNING, "AxTrade의 신청 이벤트를 찾지 못해 프로필 창에서 거래를 신청할 수 없습니다.", e);
        }
    }

    /** @return AxTrade가 신청을 받아들였으면 true. 상대가 이미 신청해 둔 것을 받아 거래 창이 열렸을 때는 false다. */
    public boolean send(Player player, Player target) {
        if (!available) {
            return false;
        }
        accepted = false;
        player.performCommand("axtrade " + target.getName());
        return accepted;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (requestsByName(event.getMessage())) {
            event.setCancelled(true);
            messages.send(event.getPlayer(), "profile.trade-by-profile");
        }
    }

    /** {@code /trade <이름>}처럼 이름으로 신청하는 명령인가. */
    static boolean requestsByName(String message) {
        var words = message.substring(1).trim().toLowerCase(Locale.ROOT).split("\\s+");
        var command = words[0].substring(words[0].indexOf(':') + 1);
        return COMMANDS.contains(command) && words.length > 1 && !SUBCOMMANDS.contains(words[1]);
    }
}
