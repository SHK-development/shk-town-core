package kr.shkworld.shktown.listener.equipment;

import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import kr.shkworld.shktown.service.equipment.LookService;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 보이는 모습을 언제 다시 보낼지 정한다. 착용이 바뀐 때는 {@link LookService}가 직접 안다. */
public final class LookListener implements Listener {
    /** 부활, 월드 이동, 인벤토리 새로 고침처럼 서버가 본인 갑옷 칸을 다시 보내는 때가 여럿이라 주기로 다시 보낸다. */
    private static final long SELF_TICKS = 20;

    private final JavaPlugin plugin;
    private final LookService looks;
    private final LookMenu menu;

    public LookListener(JavaPlugin plugin, LookService looks, LookMenu menu) {
        this.plugin = plugin;
        this.looks = looks;
        this.menu = menu;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin,
                () -> plugin.getServer().getOnlinePlayers().forEach(looks::resendSelf), SELF_TICKS, SELF_TICKS);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        menu.loadUnlock(event.getPlayer());
        looks.update(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        looks.quit(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTrack(PlayerTrackEntityEvent event) {
        if (event.getEntity() instanceof Player player) {
            looks.seen(player, event.getPlayer());
        }
    }

    /** 크리에이티브로 바뀌면 본인 화면의 갑옷 칸을 실제 장비로 돌려놓는다. 남겨 두면 그 모습이 진짜 아이템이 된다. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent event) {
        if (event.getNewGameMode() == GameMode.CREATIVE) {
            event.getPlayer().updateInventory();
        }
    }
}
