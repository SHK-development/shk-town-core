package kr.shkworld.shktown.service.health;

import kr.shkworld.shktown.core.common.Preference;
import kr.shkworld.shktown.core.common.Preferences;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 공통 능력치 HUD (POLICIES-POL-058·089, BetterHud 팝업 {@code shk_health}와 vitals.yml의 능력치·버프 팝업).
 * 도축 HUD와 별개로 도축 중에도 함께 뜬다. HUD 설정({@code ui.hud})을 끈 플레이어에게는 띄우지 않는다.
 * 팝업 지속 시간의 안전 상한이 1시간이라 접속 중에는 {@link #REFRESH_TICKS}마다 다시 띄운다.
 */
public final class VirtualHealthHud implements Listener {
    static final String POPUP = "shk_health";
    /** 접속 직후 개인 설정을 읽을 시간 (PlayerPreferences는 접속 뒤 비동기로 읽는다). */
    private static final long JOIN_DELAY_TICKS = 60L;
    /** 팝업 상한(1시간)보다 짧게 다시 띄운다. */
    static final long REFRESH_TICKS = 20L * 60 * 50;

    private final JavaPlugin plugin;
    private final VirtualHealth health;
    private final Preferences preferences;
    private final Set<UUID> shown = new HashSet<>();
    private final List<String> popups;

    /** @param extraPopups 체력 팝업과 함께 띄울 팝업 (능력치·버프, {@code VitalsService#popups()}) */
    public VirtualHealthHud(JavaPlugin plugin, VirtualHealth health, Preferences preferences, List<String> extraPopups) {
        this.plugin = plugin;
        this.health = health;
        this.preferences = preferences;
        var all = new java.util.ArrayList<String>();
        all.add(POPUP);
        extraPopups.stream().filter(popup -> !all.contains(popup)).forEach(all::add);
        this.popups = List.copyOf(all);
    }

    public void enable() {
        var server = plugin.getServer();
        server.getPluginManager().registerEvents(this, plugin);
        server.getOnlinePlayers().forEach(this::show);
        server.getScheduler().runTaskTimer(plugin, this::refresh, REFRESH_TICKS, REFRESH_TICKS);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var id = event.getPlayer().getUniqueId();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            var player = plugin.getServer().getPlayer(id);
            if (player != null) {
                show(player);
            }
        }, JOIN_DELAY_TICKS);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        shown.remove(id);
        health.forget(id);
    }

    /** HUD 설정이 켜져 있고 BetterHud가 있으면 띄운다. 이미 떠 있으면 그대로 둔다. */
    public void show(Player player) {
        if (shown.contains(player.getUniqueId()) || !available()
                || !preferences.enabled(player.getUniqueId(), Preference.HUD)) {
            return;
        }
        // 팝업마다 따로 띄운다: 아직 등록되지 않은 팝업(UI 작업 전)이 있어도 나머지는 뜬다
        boolean any = false;
        for (var popup : popups) {
            any |= dispatch("hud popup show " + player.getName() + " " + popup);
        }
        if (any) {
            shown.add(player.getUniqueId());
        }
    }

    public void hide(Player player) {
        if (shown.remove(player.getUniqueId()) && available()) {
            popups.forEach(popup -> dispatch("hud popup hide " + player.getName() + " " + popup));
        }
    }

    /** 만료 전에 다시 띄운다 (숨겼다가 띄워 지속 시간을 새로 시작한다). */
    private void refresh() {
        for (var player : plugin.getServer().getOnlinePlayers()) {
            if (shown.contains(player.getUniqueId())) {
                hide(player);
                show(player);
            }
        }
    }

    private boolean available() {
        return plugin.getServer().getPluginManager().isPluginEnabled("BetterHud");
    }

    private boolean dispatch(String command) {
        var server = plugin.getServer();
        try {
            return server.dispatchCommand(server.getConsoleSender(), command);
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "공통 체력 HUD 명령 실패: " + command, error);
            return false;
        }
    }
}
